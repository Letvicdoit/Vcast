import Foundation

/// One local IPv4 interface (Wi-Fi, Ethernet or the phone's own Personal Hotspot).
struct LocalInterface: Equatable {
    let name: String
    let address: UInt32
    let prefix: Int

    var isHotspot: Bool { name.hasPrefix("bridge") }

    func contains(_ host: UInt32) -> Bool {
        let p = min(max(prefix, 0), 32)
        let mask: UInt32 = p == 0 ? 0 : ~UInt32(0) << UInt32(32 - p)
        return (host & mask) == (address & mask)
    }
}

/// Pure logic for choosing interfaces and naming the network (unit-tested).
enum NetworkSelection {
    /// Raw getifaddrs entry.
    struct RawInterface {
        let name: String
        let address: UInt32
        let netmask: UInt32
        let isUp: Bool
        let isLoopback: Bool
    }

    /// Interfaces that can reach a PC on the local network: en* (Wi-Fi / Ethernet / USB) and
    /// bridge* (this iPhone's Personal Hotspot). Cellular (pdp_ip*), VPN (utun*, ipsec*),
    /// peer-to-peer (awdl*, llw*), loopback and link-local 169.254/16 addresses are skipped.
    /// Duplicates are removed; hotspot and Wi-Fi interfaces are all kept.
    static func usable(_ raw: [RawInterface]) -> [LocalInterface] {
        var out: [LocalInterface] = []
        for r in raw {
            guard r.isUp, !r.isLoopback else { continue }
            guard r.name.hasPrefix("en") || r.name.hasPrefix("bridge") else { continue }
            guard r.address != 0, r.address >> 16 != 0xA9FE, r.address >> 24 != 127 else { continue }
            let li = LocalInterface(name: r.name, address: r.address, prefix: Subnet.prefixLength(netmask: r.netmask))
            if !out.contains(li) { out.append(li) }
        }
        return out
    }

    /// Where to send discovery queries: the limited broadcast plus each interface's directed
    /// broadcast.
    static func broadcastTargets(_ ifs: [LocalInterface]) -> [UInt32] {
        var t: [UInt32] = [0xFFFF_FFFF]
        for i in ifs {
            if let b = Subnet.broadcast(address: i.address, prefix: i.prefix), !t.contains(b) { t.append(b) }
        }
        return t
    }

    /// Hosts for the unicast fallback sweep, over every interface (hotspot included).
    static func scanTargets(_ ifs: [LocalInterface]) -> [UInt32] {
        var seen = Set<UInt32>()
        var t: [UInt32] = []
        for i in ifs {
            for h in Subnet.scanHosts(address: i.address, prefix: i.prefix) where !seen.contains(h) {
                seen.insert(h)
                t.append(h)
            }
        }
        return t
    }

    enum Kind: Equatable {
        case wifi, wifiNoInternet, hotspot, unknown, none
        var label: String {
            switch self {
            case .wifi: return "Wi-Fi"
            case .wifiNoInternet: return "Wi-Fi (no internet)"
            case .hotspot: return "This iPhone's hotspot"
            case .unknown: return "Local network"
            case .none: return "No Wi-Fi"
            }
        }
    }

    /// Names the network used to reach `target` (an IPv4 string, if known).
    /// - `internetViaWifi`: the system's default path is satisfied over Wi-Fi.
    static func kind(interfaces ifs: [LocalInterface], target: String?, internetViaWifi: Bool) -> Kind {
        if ifs.isEmpty { return target == nil ? .none : .unknown }
        var iface: LocalInterface?
        if let t = target, let a = Subnet.parseIPv4(t) {
            iface = ifs.first { $0.contains(a) }
            if iface == nil { return .unknown }
        } else {
            iface = ifs.first { !$0.isHotspot } ?? ifs.first
        }
        guard let i = iface else { return .unknown }
        if i.isHotspot { return .hotspot }
        return internetViaWifi ? .wifi : .wifiNoInternet
    }
}
