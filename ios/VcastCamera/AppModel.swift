import Foundation
import AVFoundation
import UIKit
import Combine
import Network

/// Thread-safe holder for the running stream, read by the capture queues. The connection
/// is replaced when the stream reconnects; the encoders stay.
final class Pipeline {
    let target: ReceiverInfo
    let video: VideoEncoder
    let audio = AudioEncoder()
    private let lock = NSLock()
    private var conn: Connection?
    private var paused = false
    private var micOn: Bool

    init(target: ReceiverInfo, video: VideoEncoder, micOn: Bool) {
        self.target = target
        self.video = video
        self.micOn = micOn
    }

    var connection: Connection? {
        get { lock.lock(); defer { lock.unlock() }; return conn }
        set { lock.lock(); conn = newValue; lock.unlock() }
    }

    var isPaused: Bool {
        get { lock.lock(); defer { lock.unlock() }; return paused }
        set { lock.lock(); paused = newValue; lock.unlock() }
    }

    var mic: Bool {
        get { lock.lock(); defer { lock.unlock() }; return micOn }
        set { lock.lock(); micOn = newValue; lock.unlock() }
    }

    func send(type: UInt8, frame: Data) {
        connection?.send(type: type, frame: frame)
    }
}

final class AppModel: ObservableObject {
    enum StreamState: Equatable { case idle, connecting, sending, reconnecting }

    @Published var settings: CameraSettings {
        didSet { settingsChanged(from: oldValue) }
    }
    @Published private(set) var receivers: [ReceiverInfo] = []
    @Published var selected: ReceiverInfo?
    @Published private(set) var state: StreamState = .idle
    @Published private(set) var status = "Pick a receiver, then press Start"
    @Published private(set) var statusIsError = false
    @Published private(set) var bitrateText = ""
    @Published private(set) var caps = CameraCapabilities()
    @Published private(set) var cameraAllowed = true
    @Published private(set) var sendSize = ""
    @Published private(set) var broadcastBlocked = false
    @Published private(set) var networkLabel = ""
    private let pathMonitor = NWPathMonitor()
    private var internetViaWifi = false

    let camera = CameraController()
    private let defaults = UserDefaults.standard
    private var discovery: Discovery?
    private var pipelineLock = NSLock()
    private var _pipeline: Pipeline?
    private var pipeline: Pipeline? {
        get { pipelineLock.lock(); defer { pipelineLock.unlock() }; return _pipeline }
        set { pipelineLock.lock(); _pipeline = newValue; pipelineLock.unlock() }
    }
    private var rotation: DeviceRotation = .portrait
    private var lastLandscape: DeviceRotation = .landscapeLeft
    private var backgroundTask: UIBackgroundTaskIdentifier = .invalid
    private var backgroundStopWork: DispatchWorkItem?
    private var observers: [NSObjectProtocol] = []
    private var started = false

    static let appVersion = (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String) ?? "1.5.0"

    init() {
        settings = CameraSettings.load(from: UserDefaults.standard)
        if let data = defaults.data(forKey: "lastReceiver"),
           let r = try? JSONDecoder().decode(ReceiverInfo.self, from: data) {
            selected = r
        }
    }

    var lastReceiver: ReceiverInfo? {
        guard let data = defaults.data(forKey: "lastReceiver") else { return nil }
        return try? JSONDecoder().decode(ReceiverInfo.self, from: data)
    }

    // MARK: - Lifecycle

    func onAppear() {
        guard !started else { return }
        started = true
        UIDevice.current.beginGeneratingDeviceOrientationNotifications()
        rotation = currentDeviceRotation() ?? .portrait
        updateRotation()
        OrientationLock.apply(settings.orientation)

        camera.onCapabilities = { [weak self] c in self?.caps = c }
        camera.onMessage = { [weak self] m in self?.setStatus(m, error: true) }
        camera.videoSink = { [weak self] sb in
            guard let p = self?.pipeline, !p.isPaused else { return }
            p.video.encode(sb)
        }
        camera.audioSink = { [weak self] sb in
            guard let p = self?.pipeline, !p.isPaused, p.mic else { return }
            p.audio.encode(sb)
        }

        let nc = NotificationCenter.default
        observers.append(nc.addObserver(forName: UIDevice.orientationDidChangeNotification, object: nil, queue: .main) { [weak self] _ in
            self?.deviceRotated()
        })
        observers.append(nc.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            self?.enteredBackground()
        })
        observers.append(nc.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { [weak self] _ in
            self?.enteringForeground()
        })

        CameraController.requestAccess(mic: settings.mic) { [weak self] cam, mic in
            guard let self = self else { return }
            self.cameraAllowed = cam
            if !cam {
                self.setStatus("Camera not allowed. Enable it in Settings > Vcast Camera.", error: true)
            }
            if self.settings.mic && !mic {
                self.setStatus("Microphone not allowed; sending video only. Enable it in Settings > Vcast Camera.", error: true)
            }
            self.camera.start(settings: self.settings, rotation: self.rotation)
        }
        // Only used to name the network; it never blocks connecting (Wi-Fi without internet
        // and this iPhone's hotspot are both fine for a local stream).
        pathMonitor.pathUpdateHandler = { [weak self] path in
            let v = path.status == .satisfied && path.usesInterfaceType(.wifi)
            DispatchQueue.main.async {
                self?.internetViaWifi = v
                self?.updateNetworkLabel()
            }
        }
        pathMonitor.start(queue: DispatchQueue.global(qos: .utility))
        updateNetworkLabel()
        startDiscovery()
    }

    func updateNetworkLabel() {
        let ifs = LocalNetwork.interfaces()
        let target = pipeline?.target.host ?? selected?.host
        networkLabel = NetworkSelection.kind(interfaces: ifs, target: target, internetViaWifi: internetViaWifi).label
    }

    // MARK: - Discovery

    func startDiscovery() {
        guard state == .idle else { return }
        if discovery == nil {
            discovery = Discovery { [weak self] list in
                guard let self = self else { return }
                self.receivers = list
                self.broadcastBlocked = self.discovery?.broadcastBlocked ?? false
                // Same receiver name, new address (the PC got a new IP): follow it.
                if let sel = self.selected, !list.contains(sel),
                   let moved = list.first(where: { $0.name == sel.name && $0.port == sel.port }) {
                    self.selected = moved
                }
                if self.selected == nil, list.count == 1 { self.selected = list[0] }
                self.updateNetworkLabel()
            }
        }
        if let last = lastReceiver { discovery?.setExtraTargets([last.host]) }
        discovery?.start()
    }

    func stopDiscovery() {
        discovery?.stop()
    }

    /// "Connect by address": returns false if the text is not ip[:port].
    func useAddress(_ text: String) -> Bool {
        guard let hp = VcastProtocol.parseHostPort(text) else { return false }
        let known = receivers.first { $0.host == hp.host && $0.port == hp.port }
        selected = known ?? ReceiverInfo(name: hp.host, host: hp.host, port: hp.port)
        return true
    }

    // MARK: - Start / stop

    func toggle() {
        if state == .idle { start() } else { stop(reason: nil) }
    }

    func start() {
        guard state == .idle else { return }
        guard cameraAllowed else {
            setStatus("Camera not allowed. Enable it in Settings > Vcast Camera.", error: true)
            return
        }
        guard let target = selected else {
            setStatus("Pick a receiver first (or enter its address)", error: true)
            return
        }
        stopDiscovery()
        state = .connecting
        bitrateText = ""
        setStatus("Connecting to \(target.name)…", error: false)

        let video = VideoEncoder(config: encoderConfig())
        let p = Pipeline(target: target, video: video, micOn: settings.mic)
        video.onFrame = { [weak p] type, frame in p?.send(type: type, frame: frame) }
        video.onError = { [weak self] m in DispatchQueue.main.async { self?.setStatus(m, error: true) } }
        p.audio.onFrame = { [weak p] type, frame in p?.send(type: type, frame: frame) }
        p.isPaused = true // until connected
        pipeline = p
        updateNetworkLabel()
        connect(p, attempt: 0)
    }

    static let reconnectWindow: TimeInterval = 60

    /// Opens a connection for the pipeline. attempt 0 is the first connect; later attempts
    /// are reconnects after the network dropped.
    private func connect(_ p: Pipeline, attempt: Int) {
        let target = p.target
        let conn = Connection(host: target.host, port: target.port)
        conn.onSyncFrameNeeded = { [weak p] in p?.video.requestKeyframe() }
        conn.onStats = { [weak self] s in
            DispatchQueue.main.async {
                guard let self = self, self.state == .sending else { return }
                self.bitrateText = String(format: "%.1f Mbps", Double(s.bitsPerSecond) / 1_000_000)
            }
        }
        conn.onClosed = { [weak self, weak p, weak conn] err in
            guard let self = self, let p = p, self.pipeline === p, p.connection === conn else { return }
            p.connection = nil
            p.isPaused = true
            guard let err = err else {
                self.teardown(message: "Stopped", error: false)
                return
            }
            self.beginReconnect(p, reason: err)
        }
        let hello = VcastProtocol.helloPayload(device: AppModel.deviceName(), os: "iOS " + UIDevice.current.systemVersion,
                                               app: AppModel.appVersion)
        conn.connect(hello: hello) { [weak self, weak p] result in
            guard let self = self, let p = p, self.pipeline === p else {
                conn.close()
                return
            }
            switch result {
            case .success(let name):
                var remembered = target
                if !name.isEmpty { remembered.name = name }
                self.remember(remembered)
                p.connection = conn
                // A fresh session on the receiver: new VIDEO_CONFIG + keyframe, AUDIO_CONFIG.
                p.video.resendConfig()
                p.audio.reset()
                p.isPaused = UIApplication.shared.applicationState == .background
                self.reconnectDeadline = nil
                self.state = .sending
                UIApplication.shared.isIdleTimerDisabled = true
                self.updateNetworkLabel()
                self.setStatus("Sending to \(remembered.name)", error: false)
            case .failure(let err):
                if let deadline = self.reconnectDeadline {
                    if Date() < deadline {
                        self.setStatus("Reconnecting to \(target.name)… (\(err.localizedDescription))", error: true)
                        DispatchQueue.main.asyncAfter(deadline: .now() + 2) { [weak self, weak p] in
                            guard let self = self, let p = p, self.pipeline === p else { return }
                            self.connect(p, attempt: attempt + 1)
                        }
                    } else {
                        self.teardown(message: "Stopped: could not reconnect to \(target.name) (\(err.localizedDescription))", error: true)
                    }
                } else {
                    self.teardown(message: err.localizedDescription, error: true)
                }
            }
        }
    }

    private var reconnectDeadline: Date?

    private func beginReconnect(_ p: Pipeline, reason: String) {
        state = .reconnecting
        bitrateText = ""
        reconnectDeadline = Date().addingTimeInterval(AppModel.reconnectWindow)
        setStatus("Reconnecting… (\(reason))", error: true)
        DispatchQueue.main.asyncAfter(deadline: .now() + 1) { [weak self, weak p] in
            guard let self = self, let p = p, self.pipeline === p else { return }
            self.connect(p, attempt: 1)
        }
    }

    func stop(reason: String?) {
        guard pipeline != nil else { return }
        teardown(message: reason ?? "Stopped", error: false)
    }

    private func teardown(message: String, error: Bool) {
        if let p = pipeline {
            pipeline = nil
            p.connection?.close()
            p.connection = nil
            camera.sessionQueue.async { p.video.stop() }
        }
        reconnectDeadline = nil
        state = .idle
        bitrateText = ""
        UIApplication.shared.isIdleTimerDisabled = false
        endBackgroundTask()
        setStatus(message, error: error)
        if UIApplication.shared.applicationState != .background { startDiscovery() }
    }

    private func remember(_ r: ReceiverInfo) {
        selected = r
        if let data = try? JSONEncoder().encode(r) { defaults.set(data, forKey: "lastReceiver") }
    }

    private func setStatus(_ s: String, error: Bool) {
        status = s
        statusIsError = error
    }

    // MARK: - Settings

    private func encoderConfig() -> VideoEncoder.Config {
        VideoEncoder.Config(fps: caps.fps == 60 && settings.fps == 60 ? 60 : settings.fps, bitrate: settings.bitrate)
    }

    private func settingsChanged(from old: CameraSettings) {
        guard settings != old else { return }
        settings.save(to: defaults)
        camera.apply(settings)
        pipeline?.video.update(config: encoderConfig())
        pipeline?.mic = settings.mic
        if settings.mic && !old.mic { pipeline?.audio.reset() }
        if settings.orientation != old.orientation {
            OrientationLock.apply(settings.orientation)
            updateRotation()
        }
        if settings.resolution != old.resolution { updateRotation() }
        if settings.mic && !old.mic && AVCaptureDevice.authorizationStatus(for: .audio) == .notDetermined {
            AVCaptureDevice.requestAccess(for: .audio) { [weak self] ok in
                DispatchQueue.main.async {
                    guard let self = self, ok else { return }
                    var s = self.settings
                    s.mic = false
                    self.camera.apply(s)
                    self.camera.apply(self.settings)
                }
            }
        }
    }

    func cycleOrientation() {
        settings.orientation = settings.orientation.next
    }

    // MARK: - Orientation

    private func currentDeviceRotation() -> DeviceRotation? {
        DeviceRotation(rawValue: UIDevice.current.orientation.rawValue)
    }

    private func deviceRotated() {
        updateRotation()
    }

    private func updateRotation() {
        let dev = currentDeviceRotation()
        if let d = dev, d.isLandscape { lastLandscape = d }
        let r = OrientationMath.sendRotation(mode: settings.orientation, device: dev, previous: rotation, lastLandscape: lastLandscape)
        let size = OrientationMath.encodedSize(resolution: settings.resolution, rotation: r)
        sendSize = "\(size.width)×\(size.height)"
        let changed = r != rotation
        rotation = r
        // The encoder notices the new buffer size and sends VIDEO_CONFIG + keyframe.
        camera.setRotation(r)
        if changed { pipeline?.video.requestKeyframe() }
    }

    // MARK: - Background

    private func enteredBackground() {
        stopDiscovery()
        guard let p = pipeline else { return }
        // iOS stops the camera in the background. Keep the connection alive with PINGs for a
        // short while so the stream resumes if the user comes straight back.
        p.isPaused = true
        setStatus("Paused: the camera stops while the app is in the background", error: true)
        backgroundTask = UIApplication.shared.beginBackgroundTask(withName: "vcast-stream") { [weak self] in
            self?.stop(reason: "Stopped: iOS does not allow the camera in the background")
        }
        let work = DispatchWorkItem { [weak self] in
            self?.stop(reason: "Stopped: the app was in the background for too long")
        }
        backgroundStopWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 25, execute: work)
    }

    private func enteringForeground() {
        backgroundStopWork?.cancel()
        backgroundStopWork = nil
        camera.resumeIfNeeded()
        updateRotation()
        if let p = pipeline {
            p.video.resendConfig()
            p.audio.reset()
            p.isPaused = p.connection == nil
            if state == .sending { setStatus("Sending to \(selected?.name ?? p.target.name)", error: false) }
        } else {
            startDiscovery()
        }
        endBackgroundTask()
    }

    private func endBackgroundTask() {
        backgroundStopWork?.cancel()
        backgroundStopWork = nil
        if backgroundTask != .invalid {
            UIApplication.shared.endBackgroundTask(backgroundTask)
            backgroundTask = .invalid
        }
    }

    // MARK: - Helpers

    static func deviceName() -> String {
        var info = utsname()
        uname(&info)
        let machine = withUnsafeBytes(of: &info.machine) { raw -> String in
            let bytes = raw.prefix { $0 != 0 }
            return String(decoding: bytes, as: UTF8.self)
        }
        let model = UIDevice.current.model // "iPhone" / "iPad"
        return machine.isEmpty ? model : "\(model) (\(machine))"
    }
}

/// Locks the interface orientations to match the Orientation setting.
enum OrientationLock {
    static var mask: UIInterfaceOrientationMask = .allButUpsideDown

    static func apply(_ mode: OrientationMode) {
        let isPad = UIDevice.current.userInterfaceIdiom == .pad
        mask = UIInterfaceOrientationMask(rawValue: OrientationMath.interfaceMaskRaw(mode: mode, isPad: isPad))
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        if #available(iOS 16.0, *) {
            for scene in scenes {
                scene.windows.first?.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
                scene.requestGeometryUpdate(.iOS(interfaceOrientations: mask)) { _ in }
            }
        } else {
            let target: UIInterfaceOrientation?
            switch mode {
            case .portrait: target = .portrait
            case .landscape: target = .landscapeRight
            case .auto: target = nil
            }
            if let t = target {
                UIDevice.current.setValue(t.rawValue, forKey: "orientation")
            }
            UIViewController.attemptRotationToDeviceOrientation()
        }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, supportedInterfaceOrientationsFor window: UIWindow?) -> UIInterfaceOrientationMask {
        OrientationLock.mask
    }
}
