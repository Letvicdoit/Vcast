import Foundation
import Darwin

enum LocalNetwork {
    /// Usable IPv4 interfaces (see NetworkSelection.usable): Wi-Fi, Ethernet and this
    /// iPhone's Personal Hotspot (bridge*).
    static func interfaces() -> [LocalInterface] {
        var raw: [NetworkSelection.RawInterface] = []
        var ifap: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifap) == 0, let first = ifap else { return [] }
        defer { freeifaddrs(ifap) }
        var p: UnsafeMutablePointer<ifaddrs>? = first
        while let cur = p {
            defer { p = cur.pointee.ifa_next }
            guard let sa = cur.pointee.ifa_addr, sa.pointee.sa_family == UInt8(AF_INET),
                  let nm = cur.pointee.ifa_netmask else { continue }
            let flags = cur.pointee.ifa_flags
            let addr = sa.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) }
            let mask = nm.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) }
            raw.append(NetworkSelection.RawInterface(
                name: String(cString: cur.pointee.ifa_name), address: addr, netmask: mask,
                isUp: (flags & UInt32(IFF_UP)) != 0, isLoopback: (flags & UInt32(IFF_LOOPBACK)) != 0))
        }
        return NetworkSelection.usable(raw)
    }
}

/// Finds Vcast receivers like the Android sender: sends `VCAST?\n` to UDP 48689 every 2 s
/// and collects the `VCAST!\n{json}` answers.
///
/// iOS only lets an app send broadcasts with the multicast networking entitlement (granted
/// by Apple on request). Without it the broadcast fails, so discovery also asks every host of
/// the local /24 subnet directly (the receiver answers unicast queries too), plus the last
/// receiver used. Results are delivered on the main queue.
final class Discovery {
    static let interval: TimeInterval = 2
    static let expire: TimeInterval = 7

    private let onUpdate: ([ReceiverInfo]) -> Void
    private let lock = NSLock()
    private var running = false
    private var generation = 0
    private var extraTargets: [String] = []
    /// True once a broadcast send has failed (no multicast entitlement).
    private(set) var broadcastBlocked = false

    init(onUpdate: @escaping ([ReceiverInfo]) -> Void) {
        self.onUpdate = onUpdate
    }

    /// Hosts to ask directly every round (e.g. the last receiver used).
    func setExtraTargets(_ hosts: [String]) {
        lock.lock()
        extraTargets = hosts
        lock.unlock()
    }

    func start() {
        lock.lock()
        defer { lock.unlock() }
        guard !running else { return }
        running = true
        generation += 1
        let gen = generation
        let t = Thread { [weak self] in self?.run(gen) }
        t.name = "vcast-discovery"
        t.qualityOfService = .utility
        t.start()
    }

    func stop() {
        lock.lock()
        running = false
        lock.unlock()
    }

    private var isRunning: Bool {
        lock.lock()
        defer { lock.unlock() }
        return running
    }

    private func isCurrent(_ gen: Int) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return running && generation == gen
    }

    private func run(_ gen: Int) {
        let fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
        guard fd >= 0 else { return }
        defer { close(fd) }
        var one: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_BROADCAST, &one, socklen_t(MemoryLayout<Int32>.size))
        var found: [String: (ReceiverInfo, Date)] = [:]
        var lastPublished: [ReceiverInfo]? = nil
        var round = 0
        var buf = [UInt8](repeating: 0, count: 2048)

        while isCurrent(gen) {
            sendQueries(fd: fd, sweep: round % 2 == 0)
            round += 1
            let roundEnd = Date().addingTimeInterval(Discovery.interval)
            while isCurrent(gen) && Date() < roundEnd {
                var pfd = pollfd(fd: fd, events: Int16(POLLIN), revents: 0)
                if poll(&pfd, 1, 250) <= 0 { continue }
                var from = sockaddr_in()
                var fromLen = socklen_t(MemoryLayout<sockaddr_in>.size)
                let n = withUnsafeMutablePointer(to: &from) { ptr in
                    ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sp in
                        recvfrom(fd, &buf, buf.count, 0, sp, &fromLen)
                    }
                }
                guard n > 0 else { continue }
                guard let reply = VcastProtocol.parseDiscoveryReply(Data(buf[0..<n])) else { continue }
                let host = Subnet.format(UInt32(bigEndian: from.sin_addr.s_addr))
                let r = ReceiverInfo(name: reply.name, host: host, port: reply.port)
                found[r.id] = (r, Date())
                lastPublished = publish(found, lastPublished)
            }
            let cutoff = Date().addingTimeInterval(-Discovery.expire)
            found = found.filter { $0.value.1 >= cutoff }
            lastPublished = publish(found, lastPublished)
        }
    }

    private func publish(_ found: [String: (ReceiverInfo, Date)], _ last: [ReceiverInfo]?) -> [ReceiverInfo] {
        let list = found.values.map { $0.0 }.sorted { ($0.name.lowercased(), $0.id) < ($1.name.lowercased(), $1.id) }
        if list != last {
            DispatchQueue.main.async { [weak self] in
                guard let self = self, self.isRunning else { return }
                self.onUpdate(list)
            }
        }
        return list
    }

    private func sendQueries(fd: Int32, sweep: Bool) {
        let ifs = LocalNetwork.interfaces()
        let broadcasts = NetworkSelection.broadcastTargets(ifs)
        var anyBroadcastOK = false
        for b in broadcasts where send(fd: fd, to: b) { anyBroadcastOK = true }
        if !anyBroadcastOK { broadcastBlocked = true }

        lock.lock()
        let extras = extraTargets
        lock.unlock()
        for h in extras {
            if let a = Subnet.parseIPv4(h) { _ = send(fd: fd, to: a) }
        }

        // Unicast sweep of the /24: always when broadcasts fail, otherwise every other round
        // as well, because some networks drop broadcasts.
        if sweep || !anyBroadcastOK {
            for (k, h) in NetworkSelection.scanTargets(ifs).enumerated() {
                _ = send(fd: fd, to: h)
                if k % 32 == 31 { usleep(2000) } // pace the burst a little
            }
        }
    }

    @discardableResult
    private func send(fd: Int32, to address: UInt32) -> Bool {
        var sa = sockaddr_in()
        sa.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        sa.sin_family = sa_family_t(AF_INET)
        sa.sin_port = VcastProtocol.discoveryPort.bigEndian
        sa.sin_addr = in_addr(s_addr: address.bigEndian)
        let q = [UInt8](VcastProtocol.discoveryQuery)
        let r = withUnsafePointer(to: &sa) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sp in
                sendto(fd, q, q.count, 0, sp, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        return r == q.count
    }
}
