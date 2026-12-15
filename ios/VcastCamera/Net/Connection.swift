import Foundation
import Network

/// TCP stream to one Vcast receiver (mirrors the Android sender's Connection): handshake,
/// a single in-flight write fed by a bounded `SendQueue`, PINGs while idle, BYE on a clean
/// stop and disconnect detection.
final class Connection {
    struct Stats {
        let bitsPerSecond: Int
        let totalBytes: Int
        let droppedVideoFrames: Int
        let droppedAudioFrames: Int
        let queuedBytes: Int
    }

    let host: String
    let port: UInt16
    private(set) var receiverName = ""

    /// A video frame was dropped; the encoder should produce a keyframe soon.
    var onSyncFrameNeeded: (() -> Void)?
    /// Called once when the connection ends. nil error = local clean close.
    var onClosed: ((String?) -> Void)?
    /// About once per second.
    var onStats: ((Stats) -> Void)?

    private let queue = DispatchQueue(label: "vcast.connection")
    private let sendQueue = SendQueue()
    private var conn: NWConnection?
    private var timer: DispatchSourceTimer?
    private var inFlight = false
    private var inFlightSince: DispatchTime?
    private var lastWrite = DispatchTime.now()
    private var statBytes = 0
    private var totalBytes = 0
    private var statStart = DispatchTime.now()
    private var handshakeBuffer = Data()
    private var connectCompletion: ((Result<String, Error>) -> Void)?
    private var ready = false
    private var closing = false
    private var finished = false

    struct ConnectError: LocalizedError {
        let message: String
        var errorDescription: String? { message }
    }

    init(host: String, port: UInt16) {
        self.host = host
        self.port = port
    }

    /// Connects, performs the handshake and queues HELLO. `completion` runs on the main
    /// queue with the receiver's name or an error with a readable message.
    func connect(hello: Data, timeout: TimeInterval = 6, completion: @escaping (Result<String, Error>) -> Void) {
        guard let nwPort = NWEndpoint.Port(rawValue: port) else {
            DispatchQueue.main.async { completion(.failure(ConnectError(message: "Bad port"))) }
            return
        }
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        tcp.connectionTimeout = Int(timeout)
        tcp.enableKeepalive = true
        tcp.keepaliveIdle = 5
        let params = NWParameters(tls: nil, tcp: tcp)
        params.prohibitedInterfaceTypes = [.cellular]
        let c = NWConnection(host: NWEndpoint.Host(host), port: nwPort, using: params)
        conn = c
        connectCompletion = completion
        c.stateUpdateHandler = { [weak self] state in self?.stateChanged(state, hello: hello) }
        c.start(queue: queue)
        queue.asyncAfter(deadline: .now() + timeout) { [weak self] in
            guard let self = self, !self.ready, !self.finished else { return }
            self.failConnect("Could not reach \(self.host):\(self.port). Is Vswitch (or OBS with a Vcast Screen Receiver) open, on the same Wi-Fi?")
        }
    }

    private func stateChanged(_ state: NWConnection.State, hello: Data) {
        switch state {
        case .ready:
            guard let c = conn else { return }
            c.send(content: VcastProtocol.handshake, completion: .contentProcessed { [weak self] err in
                guard let self = self else { return }
                if let err = err {
                    self.failConnect("Handshake failed: \(err.localizedDescription)")
                    return
                }
                self.readHandshake(hello: hello)
            })
        case .waiting(let err):
            if !ready { failConnect(Connection.describe(err, host: host, port: port)) }
        case .failed(let err):
            if ready {
                finish("Connection lost (\(err.localizedDescription))")
            } else {
                failConnect(Connection.describe(err, host: host, port: port))
            }
        case .cancelled:
            if ready { finish(closing ? nil : "Connection closed") }
        default:
            break
        }
    }

    static func describe(_ err: NWError, host: String, port: UInt16) -> String {
        switch err {
        case .posix(let code) where code == .ECONNREFUSED:
            return "\(host):\(port) refused the connection. Check the receiver's port in Vswitch or OBS."
        case .posix(let code) where code == .ETIMEDOUT || code == .EHOSTUNREACH || code == .ENETUNREACH:
            return "Could not reach \(host):\(port). Same Wi-Fi? Local Network allowed in Settings?"
        case .dns:
            return "Unknown host \(host)"
        default:
            return "Could not connect to \(host):\(port) (\(err.localizedDescription))"
        }
    }

    private func readHandshake(hello: Data) {
        conn?.receive(minimumIncompleteLength: 1, maximumLength: 1024) { [weak self] data, _, isComplete, error in
            guard let self = self, !self.finished else { return }
            if let data = data { self.handshakeBuffer.append(data) }
            if let nl = self.handshakeBuffer.firstIndex(of: UInt8(ascii: "\n")) {
                let lineData = self.handshakeBuffer[self.handshakeBuffer.startIndex..<nl]
                let line = String(decoding: lineData, as: UTF8.self)
                switch VcastProtocol.parseHandshakeLine(line) {
                case .ok(let name):
                    self.handshakeDone(name: name, hello: hello)
                case .err(let reason):
                    self.failConnect("Receiver refused: \(reason)")
                }
                return
            }
            if self.handshakeBuffer.count > 1024 {
                self.failConnect("Handshake line too long")
            } else if error != nil || isComplete {
                self.failConnect("The receiver closed the connection during the handshake")
            } else {
                self.readHandshake(hello: hello)
            }
        }
    }

    private func handshakeDone(name: String, hello: Data) {
        ready = true
        receiverName = name
        _ = sendQueue.offer(type: VcastProtocol.typeHello,
                            frame: VcastProtocol.encodeFrame(type: VcastProtocol.typeHello, payload: hello, ptsUs: Connection.nowUs()))
        startReader()
        startTimer()
        pump()
        let cb = connectCompletion
        connectCompletion = nil
        DispatchQueue.main.async { cb?(.success(name)) }
    }

    private func failConnect(_ message: String) {
        guard !finished else { return }
        finished = true
        sendQueue.close()
        conn?.cancel()
        let cb = connectCompletion
        connectCompletion = nil
        DispatchQueue.main.async { cb?(.failure(ConnectError(message: message))) }
    }

    var isOpen: Bool { queue.sync { ready && !closing && !finished } }

    /// Queues a complete frame. Never blocks on the network; returns false if dropped.
    @discardableResult
    func send(type: UInt8, frame: Data) -> Bool {
        let r = sendQueue.offer(type: type, frame: frame)
        switch r {
        case .queued:
            queue.async { [weak self] in self?.pump() }
            return true
        case .droppedNeedSync:
            onSyncFrameNeeded?()
            return false
        default:
            return false
        }
    }

    /// Sends BYE (dropping anything queued) and closes.
    func close() {
        queue.async { [weak self] in
            guard let self = self, !self.closing, !self.finished else { return }
            self.closing = true
            if !self.ready {
                self.failConnect("Cancelled")
                return
            }
            self.sendQueue.clear()
            self.sendQueue.offerFinal(VcastProtocol.encodeFrame(type: VcastProtocol.typeBye, payload: Data(), ptsUs: Connection.nowUs()))
            self.pump()
            // Give the BYE a moment, then hang up regardless.
            self.queue.asyncAfter(deadline: .now() + 1.5) { [weak self] in self?.finish(nil) }
        }
    }

    private func pump() {
        guard !finished, ready, !inFlight, let c = conn else { return }
        guard let frame = sendQueue.poll() else {
            if sendQueue.isClosed && closing { finish(nil) }
            return
        }
        inFlight = true
        inFlightSince = .now()
        c.send(content: frame, completion: .contentProcessed { [weak self] err in
            guard let self = self else { return }
            self.inFlight = false
            self.inFlightSince = nil
            if let err = err {
                self.finish(self.closing ? nil : "Connection lost (\(err.localizedDescription))")
                return
            }
            self.lastWrite = .now()
            self.statBytes += frame.count
            self.totalBytes += frame.count
            self.pump()
        })
    }

    private func startReader() {
        // The receiver sends nothing after the handshake; reading detects when it hangs up.
        conn?.receive(minimumIncompleteLength: 1, maximumLength: 256) { [weak self] _, _, isComplete, error in
            guard let self = self, !self.finished else { return }
            if isComplete || error != nil {
                self.finish(self.closing ? nil : "The receiver closed the connection")
            } else {
                self.startReader()
            }
        }
    }

    private func startTimer() {
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now() + 0.25, repeating: 0.25)
        t.setEventHandler { [weak self] in self?.tick() }
        t.resume()
        timer = t
    }

    private func tick() {
        guard !finished else { return }
        let now = DispatchTime.now()
        if let since = inFlightSince, now.uptimeNanoseconds - since.uptimeNanoseconds > 10_000_000_000 {
            finish("Network stalled")
            return
        }
        // PING when nothing was sent for a second (the receiver times out after 10 s).
        if !inFlight && !closing && now.uptimeNanoseconds - lastWrite.uptimeNanoseconds > 1_000_000_000 {
            _ = sendQueue.offer(type: VcastProtocol.typePing,
                                frame: VcastProtocol.encodeFrame(type: VcastProtocol.typePing, payload: Data(), ptsUs: Connection.nowUs()))
            pump()
        }
        let elapsed = now.uptimeNanoseconds - statStart.uptimeNanoseconds
        if elapsed >= 1_000_000_000 {
            let bps = Int(Double(statBytes) * 8 * 1e9 / Double(elapsed))
            let stats = Stats(bitsPerSecond: bps, totalBytes: totalBytes,
                              droppedVideoFrames: sendQueue.droppedVideoFrames,
                              droppedAudioFrames: sendQueue.droppedAudioFrames,
                              queuedBytes: sendQueue.bytes)
            statBytes = 0
            statStart = now
            onStats?(stats)
        }
    }

    private func finish(_ error: String?) {
        guard !finished else { return }
        finished = true
        sendQueue.close()
        timer?.cancel()
        timer = nil
        conn?.cancel()
        let cb = onClosed
        DispatchQueue.main.async { cb?(error) }
    }

    /// Microseconds on the host clock (the clock capture sample buffers use).
    static func nowUs() -> Int64 {
        Int64(DispatchTime.now().uptimeNanoseconds / 1000)
    }
}
