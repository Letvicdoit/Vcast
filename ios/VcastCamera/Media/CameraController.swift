import Foundation
import AVFoundation
import UIKit

/// What the current camera can do, for the settings UI.
struct CameraCapabilities: Equatable {
    var maxZoom: Double = 1
    var hasTorch = false
    var supports60 = false
    var fps = 30
    var minISO: Float = 50
    var maxISO: Float = 1600
    var minShutter: Double = 1.0 / 8000
    var maxShutter: Double = 1.0 / 30
    var minBias: Float = -2
    var maxBias: Float = 2
    var customExposure = false
    var customWhiteBalance = false
    var focusPointSupported = false
    var stabilizationSupported = false
    var width = 1920
    var height = 1080
}

/// Owns the AVCaptureSession: camera + microphone inputs, the video and audio data outputs
/// that feed the encoders, and all camera controls. Everything runs on `sessionQueue`.
final class CameraController: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate, AVCaptureAudioDataOutputSampleBufferDelegate {
    let session = AVCaptureSession()
    let sessionQueue = DispatchQueue(label: "vcast.camera.session")
    private let videoQueue = DispatchQueue(label: "vcast.camera.video", qos: .userInteractive)
    private let audioQueue = DispatchQueue(label: "vcast.camera.audio", qos: .userInteractive)
    private let videoOutput = AVCaptureVideoDataOutput()
    private let audioOutput = AVCaptureAudioDataOutput()
    private var videoInput: AVCaptureDeviceInput?
    private var audioInput: AVCaptureDeviceInput?
    private var applied: CameraSettings?
    private var rotation: DeviceRotation = .portrait
    private var configured = false

    /// Called on the capture queues with every sample buffer.
    var videoSink: ((CMSampleBuffer) -> Void)?
    var audioSink: ((CMSampleBuffer) -> Void)?
    /// Main queue.
    var onCapabilities: ((CameraCapabilities) -> Void)?
    var onMessage: ((String) -> Void)?

    var device: AVCaptureDevice? { videoInput?.device }

    // MARK: - Permissions

    static func requestAccess(mic: Bool, completion: @escaping (_ camera: Bool, _ mic: Bool) -> Void) {
        AVCaptureDevice.requestAccess(for: .video) { cam in
            if !mic {
                DispatchQueue.main.async { completion(cam, false) }
                return
            }
            AVCaptureDevice.requestAccess(for: .audio) { m in
                DispatchQueue.main.async { completion(cam, m) }
            }
        }
    }

    // MARK: - Session

    func start(settings: CameraSettings, rotation: DeviceRotation) {
        sessionQueue.async {
            self.rotation = rotation
            if !self.configured { self.initialConfigure() }
            self.applyLocked(settings, force: true)
            if !self.session.isRunning { self.session.startRunning() }
        }
    }

    func stopRunning() {
        sessionQueue.async {
            if self.session.isRunning { self.session.stopRunning() }
        }
    }

    func resumeIfNeeded() {
        sessionQueue.async {
            if self.configured && !self.session.isRunning { self.session.startRunning() }
        }
    }

    private func initialConfigure() {
        configured = true
        session.automaticallyConfiguresApplicationAudioSession = false
        session.beginConfiguration()
        videoOutput.alwaysDiscardsLateVideoFrames = true
        videoOutput.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange]
        videoOutput.setSampleBufferDelegate(self, queue: videoQueue)
        if session.canAddOutput(videoOutput) { session.addOutput(videoOutput) }
        audioOutput.setSampleBufferDelegate(self, queue: audioQueue)
        if session.canAddOutput(audioOutput) { session.addOutput(audioOutput) }
        session.commitConfiguration()

        NotificationCenter.default.addObserver(self, selector: #selector(runtimeError(_:)),
                                               name: .AVCaptureSessionRuntimeError, object: session)
        NotificationCenter.default.addObserver(self, selector: #selector(interruptionEnded(_:)),
                                               name: .AVCaptureSessionInterruptionEnded, object: session)
    }

    @objc private func runtimeError(_ n: Notification) {
        sessionQueue.asyncAfter(deadline: .now() + 0.5) {
            if !self.session.isRunning { self.session.startRunning() }
        }
    }

    @objc private func interruptionEnded(_ n: Notification) {
        resumeIfNeeded()
    }

    /// Applies new settings; reconfigures the session only for what needs it.
    func apply(_ settings: CameraSettings) {
        sessionQueue.async { self.applyLocked(settings, force: false) }
    }

    /// Orientation of the sent video.
    func setRotation(_ r: DeviceRotation) {
        sessionQueue.async {
            guard r != self.rotation else { return }
            self.rotation = r
            self.applyConnection()
        }
    }

    private func applyLocked(_ s: CameraSettings, force: Bool) {
        let old = applied
        applied = s
        let needCamera = force || old == nil || old!.frontCamera != s.frontCamera
        let needFormat = needCamera || old!.resolution != s.resolution || old!.fps != s.fps
        let needMic = force || old == nil || old!.mic != s.mic

        if needCamera || needFormat || needMic {
            session.beginConfiguration()
            if needCamera { switchCamera(front: s.frontCamera) }
            if needMic { configureMic(s.mic) }
            session.commitConfiguration()
            if needFormat { selectFormat(s) }
        }
        applyConnection()
        applyControls(s, cameraChanged: needFormat)
        publishCapabilities()
    }

    private func switchCamera(front: Bool) {
        let position: AVCaptureDevice.Position = front ? .front : .back
        guard let dev = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: position)
            ?? AVCaptureDevice.default(for: .video) else {
            message("No camera available")
            return
        }
        if let cur = videoInput { session.removeInput(cur) }
        do {
            let input = try AVCaptureDeviceInput(device: dev)
            if session.canAddInput(input) {
                session.addInput(input)
                videoInput = input
            } else if let cur = videoInput, session.canAddInput(cur) {
                session.addInput(cur)
            }
        } catch {
            message("Camera unavailable: \(error.localizedDescription)")
            if let cur = videoInput, session.canAddInput(cur) { session.addInput(cur) }
        }
    }

    private func configureMic(_ on: Bool) {
        if !on {
            if let a = audioInput {
                session.removeInput(a)
                audioInput = nil
            }
            return
        }
        guard audioInput == nil else { return }
        guard AVCaptureDevice.authorizationStatus(for: .audio) == .authorized else {
            message("Microphone not allowed. Enable it in Settings > Vcast Camera.")
            return
        }
        let av = AVAudioSession.sharedInstance()
        do {
            try av.setCategory(.playAndRecord, mode: .videoRecording, options: [.defaultToSpeaker, .allowBluetooth, .mixWithOthers])
            try? av.setPreferredSampleRate(Double(AudioEncoder.sampleRate))
            try av.setActive(true)
        } catch {
            message("Audio session: \(error.localizedDescription)")
        }
        guard let mic = AVCaptureDevice.default(for: .audio), let input = try? AVCaptureDeviceInput(device: mic),
              session.canAddInput(input) else {
            message("Microphone unavailable")
            return
        }
        session.addInput(input)
        audioInput = input
    }

    /// Picks a camera format with the wanted size and frame rate (falls back to 30 fps).
    private func selectFormat(_ s: CameraSettings) {
        guard let dev = device else { return }
        let want = s.resolution.landscapeSize
        func matches(_ f: AVCaptureDevice.Format, fps: Int) -> Bool {
            let d = CMVideoFormatDescriptionGetDimensions(f.formatDescription)
            guard Int(d.width) == want.width && Int(d.height) == want.height else { return false }
            let sub = CMFormatDescriptionGetMediaSubType(f.formatDescription)
            guard sub == kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange || sub == kCVPixelFormatType_420YpCbCr8BiPlanarFullRange else {
                return false
            }
            return f.videoSupportedFrameRateRanges.contains { $0.maxFrameRate >= Double(fps) - 0.01 && $0.minFrameRate <= Double(fps) + 0.01 }
        }
        var fps = s.fps
        var candidates = dev.formats.filter { matches($0, fps: fps) }
        if candidates.isEmpty && fps > 30 {
            fps = 30
            candidates = dev.formats.filter { matches($0, fps: fps) }
            message("\(s.resolution.label) at \(s.fps) fps is not supported by this camera; using 30 fps")
        }
        // Prefer formats that support stabilization, then video range.
        let format = candidates.first {
            $0.isVideoStabilizationModeSupported(.standard) &&
                CMFormatDescriptionGetMediaSubType($0.formatDescription) == kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
        } ?? candidates.first
        do {
            try dev.lockForConfiguration()
            defer { dev.unlockForConfiguration() }
            if let f = format {
                dev.activeFormat = f
            } else {
                session.sessionPreset = s.resolution == .p720 ? .hd1280x720 : .hd1920x1080
                message("\(s.resolution.label) is not available exactly; using the camera's default format")
                fps = 30
            }
            let duration = CMTime(value: 1, timescale: CMTimeScale(fps))
            dev.activeVideoMinFrameDuration = duration
            dev.activeVideoMaxFrameDuration = duration
            currentFps = fps
        } catch {
            message("Could not configure the camera: \(error.localizedDescription)")
        }
    }

    private var currentFps = 30

    private func applyConnection() {
        guard let c = videoOutput.connection(with: .video) else { return }
        if c.isVideoOrientationSupported,
           let o = AVCaptureVideoOrientation(rawValue: OrientationMath.captureVideoOrientationRaw(rotation)) {
            c.videoOrientation = o
        }
        if c.isVideoMirroringSupported {
            c.automaticallyAdjustsVideoMirroring = false
            c.isVideoMirrored = false // the sent video is never mirrored
        }
        if c.isVideoStabilizationSupported {
            c.preferredVideoStabilizationMode = (applied?.stabilization ?? true) ? .standard : .off
        }
    }

    // MARK: - Controls

    private func applyControls(_ s: CameraSettings, cameraChanged: Bool) {
        guard let dev = device else { return }
        do {
            try dev.lockForConfiguration()
        } catch {
            return
        }
        defer { dev.unlockForConfiguration() }

        let maxZoom = min(Double(dev.activeFormat.videoMaxZoomFactor), 10)
        dev.videoZoomFactor = CGFloat(ExposureMath.clampZoom(s.zoom, maxZoom: maxZoom))

        if dev.hasTorch && dev.isTorchAvailable {
            let mode: AVCaptureDevice.TorchMode = s.torch ? .on : .off
            if dev.isTorchModeSupported(mode) && dev.torchMode != mode { dev.torchMode = mode }
        }

        if s.focusLocked {
            if dev.isFocusModeSupported(.locked) { dev.focusMode = .locked }
        } else if dev.isFocusModeSupported(.continuousAutoFocus) && (cameraChanged || dev.focusMode == .locked) {
            dev.focusMode = .continuousAutoFocus
        }

        if s.manualExposure && dev.isExposureModeSupported(.custom) {
            let f = dev.activeFormat
            let iso = ExposureMath.clampISO(s.iso, min: f.minISO, max: f.maxISO)
            let range = ExposureMath.shutterRange(minSeconds: CMTimeGetSeconds(f.minExposureDuration),
                                                  maxSeconds: CMTimeGetSeconds(f.maxExposureDuration), fps: currentFps)
            let secs = ExposureMath.clampShutter(s.shutterSeconds, range: range)
            dev.setExposureModeCustom(duration: CMTime(seconds: secs, preferredTimescale: 1_000_000), iso: iso, completionHandler: nil)
        } else {
            if dev.exposureMode != .continuousAutoExposure && dev.isExposureModeSupported(.continuousAutoExposure) {
                dev.exposureMode = .continuousAutoExposure
            }
            let bias = min(max(s.exposureBias, dev.minExposureTargetBias), dev.maxExposureTargetBias)
            dev.setExposureTargetBias(bias, completionHandler: nil)
        }

        if let k = ExposureMath.temperature(for: s.whiteBalance, manual: s.temperature),
           dev.isLockingWhiteBalanceWithCustomDeviceGainsSupported {
            let tt = AVCaptureDevice.WhiteBalanceTemperatureAndTintValues(temperature: Float(k), tint: 0)
            let g = dev.deviceWhiteBalanceGains(for: tt)
            let c = ExposureMath.clampGains(red: g.redGain, green: g.greenGain, blue: g.blueGain, maxGain: dev.maxWhiteBalanceGain)
            dev.setWhiteBalanceModeLocked(with: AVCaptureDevice.WhiteBalanceGains(redGain: c.red, greenGain: c.green, blueGain: c.blue),
                                          completionHandler: nil)
        } else if dev.isWhiteBalanceModeSupported(.continuousAutoWhiteBalance) {
            dev.whiteBalanceMode = .continuousAutoWhiteBalance
        }
    }

    /// Tap to focus / expose at a point in device coordinates (0...1).
    func focus(at point: CGPoint) {
        sessionQueue.async {
            guard let dev = self.device, let s = self.applied else { return }
            do {
                try dev.lockForConfiguration()
            } catch {
                return
            }
            defer { dev.unlockForConfiguration() }
            if dev.isFocusPointOfInterestSupported {
                dev.focusPointOfInterest = point
                let mode: AVCaptureDevice.FocusMode = s.focusLocked ? .autoFocus : .continuousAutoFocus
                if dev.isFocusModeSupported(mode) { dev.focusMode = mode }
            }
            if dev.isExposurePointOfInterestSupported && !s.manualExposure {
                dev.exposurePointOfInterest = point
                if dev.isExposureModeSupported(.continuousAutoExposure) { dev.exposureMode = .continuousAutoExposure }
            }
        }
    }

    private func publishCapabilities() {
        guard let dev = device else { return }
        let f = dev.activeFormat
        let d = CMVideoFormatDescriptionGetDimensions(f.formatDescription)
        let want = applied?.resolution.landscapeSize ?? (width: 1920, height: 1080)
        let supports60 = dev.formats.contains { fmt in
            let dd = CMVideoFormatDescriptionGetDimensions(fmt.formatDescription)
            return Int(dd.width) == want.width && Int(dd.height) == want.height &&
                fmt.videoSupportedFrameRateRanges.contains { $0.maxFrameRate >= 59.9 }
        }
        let range = ExposureMath.shutterRange(minSeconds: CMTimeGetSeconds(f.minExposureDuration),
                                              maxSeconds: CMTimeGetSeconds(f.maxExposureDuration), fps: currentFps)
        let caps = CameraCapabilities(
            maxZoom: min(Double(f.videoMaxZoomFactor), 10), hasTorch: dev.hasTorch, supports60: supports60, fps: currentFps,
            minISO: f.minISO, maxISO: f.maxISO, minShutter: range.lowerBound, maxShutter: range.upperBound,
            minBias: dev.minExposureTargetBias, maxBias: dev.maxExposureTargetBias,
            customExposure: dev.isExposureModeSupported(.custom),
            customWhiteBalance: dev.isLockingWhiteBalanceWithCustomDeviceGainsSupported,
            focusPointSupported: dev.isFocusPointOfInterestSupported,
            stabilizationSupported: f.isVideoStabilizationModeSupported(.standard),
            width: Int(d.width), height: Int(d.height))
        DispatchQueue.main.async { self.onCapabilities?(caps) }
    }

    private func message(_ m: String) {
        DispatchQueue.main.async { self.onMessage?(m) }
    }

    // MARK: - Sample buffers

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        if output === videoOutput {
            videoSink?(sampleBuffer)
        } else if output === audioOutput {
            audioSink?(sampleBuffer)
        }
    }
}
