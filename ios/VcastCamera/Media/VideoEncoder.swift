import Foundation
import VideoToolbox
import CoreMedia

/// H.264 encoder (VideoToolbox, realtime, no B-frames, keyframe about every second).
///
/// The session is created for the size of the incoming pixel buffers and recreated when the
/// size changes (rotation, resolution) or a setting changes; the first frame of every
/// session is a keyframe preceded by a VIDEO_CONFIG with the new SPS/PPS in Annex-B.
final class VideoEncoder {
    struct Config: Equatable {
        var fps: Int
        var bitrate: BitrateChoice
    }

    /// (frame type, complete frame) — ready for Connection.send.
    var onFrame: ((UInt8, Data) -> Void)?
    var onError: ((String) -> Void)?

    private let lock = NSLock()
    private var session: VTCompressionSession?
    private var width = 0
    private var height = 0
    private var config: Config
    private var configDirty = false
    private var forceKeyframe = true
    private var lastParameterSets: Data?
    private var lastPtsUs: Int64 = .min
    private var failures = 0

    init(config: Config) {
        self.config = config
    }

    func update(config: Config) {
        lock.lock()
        if config != self.config {
            self.config = config
            configDirty = true
        }
        lock.unlock()
    }

    func requestKeyframe() {
        lock.lock()
        forceKeyframe = true
        lock.unlock()
    }

    /// Forgets the parameter sets so the next keyframe is preceded by VIDEO_CONFIG.
    func resendConfig() {
        lock.lock()
        lastParameterSets = nil
        forceKeyframe = true
        lock.unlock()
    }

    func encode(_ sampleBuffer: CMSampleBuffer) {
        guard let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let pts = CMSampleBufferGetPresentationTimeStamp(sampleBuffer)
        let w = CVPixelBufferGetWidth(pixelBuffer)
        let h = CVPixelBufferGetHeight(pixelBuffer)

        lock.lock()
        if session == nil || w != width || h != height || configDirty {
            invalidateLocked()
            createLocked(width: w, height: h)
        }
        guard let s = session else {
            lock.unlock()
            return
        }
        var props: CFDictionary?
        if forceKeyframe {
            props = [kVTEncodeFrameOptionKey_ForceKeyFrame as String: true] as CFDictionary
            forceKeyframe = false
        }
        lock.unlock()

        let status = VTCompressionSessionEncodeFrame(
            s, imageBuffer: pixelBuffer, presentationTimeStamp: pts, duration: .invalid,
            frameProperties: props, infoFlagsOut: nil
        ) { [weak self] status, _, sample in
            guard let self = self else { return }
            if status != noErr {
                self.requestKeyframe()
                return
            }
            if let sample = sample { self.handleOutput(sample) }
        }
        if status != noErr {
            // e.g. kVTInvalidSessionErr after the app was in the background: start over.
            lock.lock()
            invalidateLocked()
            failures += 1
            let tooMany = failures == 30
            lock.unlock()
            if tooMany { onError?("Video encoder error \(status)") }
        } else {
            lock.lock()
            failures = 0
            lock.unlock()
        }
    }

    func stop() {
        lock.lock()
        invalidateLocked()
        lastParameterSets = nil
        lock.unlock()
    }

    private func createLocked(width w: Int, height h: Int) {
        configDirty = false
        width = w
        height = h
        var s: VTCompressionSession?
        let spec: CFDictionary? = nil
        let status = VTCompressionSessionCreate(
            allocator: kCFAllocatorDefault, width: Int32(w), height: Int32(h),
            codecType: kCMVideoCodecType_H264, encoderSpecification: spec,
            imageBufferAttributes: nil, compressedDataAllocator: nil,
            outputCallback: nil, refcon: nil, compressionSessionOut: &s
        )
        guard status == noErr, let session = s else {
            onError?("Could not start the H.264 encoder (\(status))")
            return
        }
        let fps = config.fps
        let bps = config.bitrate.bitsPerSecond(width: max(w, h), height: min(w, h), fps: fps)
        func set(_ key: CFString, _ value: CFTypeRef) {
            VTSessionSetProperty(session, key: key, value: value)
        }
        set(kVTCompressionPropertyKey_RealTime, kCFBooleanTrue)
        set(kVTCompressionPropertyKey_ProfileLevel, kVTProfileLevel_H264_High_AutoLevel)
        set(kVTCompressionPropertyKey_AllowFrameReordering, kCFBooleanFalse)
        set(kVTCompressionPropertyKey_AverageBitRate, NSNumber(value: bps))
        // Hard cap: 1.5x the average over one second (bytes per second).
        set(kVTCompressionPropertyKey_DataRateLimits, [NSNumber(value: bps * 3 / 2 / 8), NSNumber(value: 1)] as CFArray)
        set(kVTCompressionPropertyKey_ExpectedFrameRate, NSNumber(value: fps))
        set(kVTCompressionPropertyKey_MaxKeyFrameInterval, NSNumber(value: fps))
        set(kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, NSNumber(value: 1.0))
        VTCompressionSessionPrepareToEncodeFrames(session)
        self.session = session
        forceKeyframe = true
    }

    private func invalidateLocked() {
        if let s = session {
            VTCompressionSessionCompleteFrames(s, untilPresentationTimeStamp: .invalid)
            VTCompressionSessionInvalidate(s)
        }
        session = nil
    }

    private func handleOutput(_ sample: CMSampleBuffer) {
        guard let block = CMSampleBufferGetDataBuffer(sample),
              let format = CMSampleBufferGetFormatDescription(sample) else { return }
        var isKey = true
        if let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[CFString: Any]],
           let first = attachments.first {
            if let notSync = first[kCMSampleAttachmentKey_NotSync] as? Bool, notSync { isKey = false }
        }

        // Parameter sets and NAL length size from the format description.
        var count = 0
        var nalLen: Int32 = 4
        CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format, parameterSetIndex: 0, parameterSetPointerOut: nil,
                                                           parameterSetSizeOut: nil, parameterSetCountOut: &count,
                                                           nalUnitHeaderLengthOut: &nalLen)

        let length = CMBlockBufferGetDataLength(block)
        var avcc = Data(count: length)
        let copyStatus = avcc.withUnsafeMutableBytes { raw -> OSStatus in
            guard let base = raw.baseAddress else { return -1 }
            return CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: length, destination: base)
        }
        guard copyStatus == noErr, let annexB = H264.avccToAnnexB(avcc, nalLengthSize: Int(nalLen)) else {
            requestKeyframe()
            return
        }

        var pts = Int64(CMTimeGetSeconds(CMSampleBufferGetPresentationTimeStamp(sample)) * 1_000_000)
        lock.lock()
        if pts <= lastPtsUs { pts = lastPtsUs + 1 }
        lastPtsUs = pts
        var sendConfig: Data?
        if isKey {
            var sets: [Data] = []
            for i in 0..<count {
                var ptr: UnsafePointer<UInt8>?
                var size = 0
                if CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format, parameterSetIndex: i, parameterSetPointerOut: &ptr,
                                                                      parameterSetSizeOut: &size, parameterSetCountOut: nil,
                                                                      nalUnitHeaderLengthOut: nil) == noErr, let p = ptr {
                    sets.append(Data(bytes: p, count: size))
                }
            }
            let ps = H264.annexB(parameterSets: sets)
            if !ps.isEmpty && ps != lastParameterSets {
                lastParameterSets = ps
                sendConfig = ps
            }
        }
        let haveConfig = lastParameterSets != nil
        lock.unlock()

        guard haveConfig else {
            requestKeyframe()
            return
        }
        if let ps = sendConfig {
            let payload = VcastProtocol.videoConfigPayload(codec: VcastProtocol.videoCodecH264, parameterSets: ps)
            onFrame?(VcastProtocol.typeVideoConfig, VcastProtocol.encodeFrame(type: VcastProtocol.typeVideoConfig, payload: payload, ptsUs: pts))
        }
        let type = isKey ? VcastProtocol.typeVideoKeyframe : VcastProtocol.typeVideoFrame
        onFrame?(type, VcastProtocol.encodeFrame(type: type, payload: annexB, ptsUs: pts))
    }
}
