import Foundation

/// Vcast sender protocol, version 1 (see docs/protocol.md in the repository).
///
/// Mirrors the Android sender (`com.vcast.sender.protocol.Protocol`). Pure Foundation code so
/// it can be unit-tested without a device. All integers are big-endian.
enum VcastProtocol {
    static let discoveryPort: UInt16 = 48689
    static let defaultStreamPort: UInt16 = 48690
    static let version = 1

    static let discoveryQuery = Data("VCAST?\n".utf8)
    static let discoveryReplyPrefix = "VCAST!\n"
    static let handshake = Data("VCAST/1\n".utf8)

    static let headerSize = 13
    static let maxPayload = 16 * 1024 * 1024

    static let typeHello: UInt8 = 0x01
    static let typeVideoConfig: UInt8 = 0x10
    static let typeVideoFrame: UInt8 = 0x11
    static let typeVideoKeyframe: UInt8 = 0x12
    static let typeAudioConfig: UInt8 = 0x20
    static let typeAudioFrame: UInt8 = 0x21
    static let typePing: UInt8 = 0x30
    static let typeBye: UInt8 = 0x31

    static let videoCodecH264: UInt8 = 1
    static let videoCodecH265: UInt8 = 2
    static let audioCodecAAC: UInt8 = 1

    // MARK: - Frames

    /// The 13-byte frame header: type u8, payload length u32, pts (µs) i64.
    static func header(type: UInt8, length: Int, ptsUs: Int64) -> Data {
        precondition(length >= 0 && length <= maxPayload, "bad payload length \(length)")
        var d = Data(capacity: headerSize)
        d.append(type)
        appendUInt32(&d, UInt32(length))
        appendUInt64(&d, UInt64(bitPattern: ptsUs))
        return d
    }

    /// A complete frame: header followed by the payload.
    static func encodeFrame(type: UInt8, payload: Data, ptsUs: Int64) -> Data {
        var d = header(type: type, length: payload.count, ptsUs: ptsUs)
        d.reserveCapacity(headerSize + payload.count)
        d.append(payload)
        return d
    }

    static func helloPayload(device: String, os: String, app: String) -> Data {
        let json = "{\"device\":" + jsonQuote(device) + ",\"os\":" + jsonQuote(os) +
            ",\"app\":" + jsonQuote(app) + "}"
        return Data(json.utf8)
    }

    /// VIDEO_CONFIG payload: codec byte followed by the Annex-B parameter sets.
    static func videoConfigPayload(codec: UInt8, parameterSets: Data) -> Data {
        var d = Data([codec])
        d.append(parameterSets)
        return d
    }

    /// AUDIO_CONFIG payload: codec u8, sample rate u32, channels u8, AudioSpecificConfig.
    static func audioConfigPayload(codec: UInt8, sampleRate: Int, channels: Int, asc: Data) -> Data {
        var d = Data([codec])
        appendUInt32(&d, UInt32(sampleRate))
        d.append(UInt8(truncatingIfNeeded: channels))
        d.append(asc)
        return d
    }

    /// Parsed header of a frame (used by tests and tooling).
    struct FrameHeader: Equatable {
        let type: UInt8
        let length: Int
        let ptsUs: Int64
    }

    static func parseHeader(_ d: Data) -> FrameHeader? {
        guard d.count >= headerSize else { return nil }
        let b = [UInt8](d.prefix(headerSize))
        let len = Int(readUInt32(b, 1))
        var pts: UInt64 = 0
        for i in 0..<8 { pts = (pts << 8) | UInt64(b[5 + i]) }
        guard len <= maxPayload else { return nil }
        return FrameHeader(type: b[0], length: len, ptsUs: Int64(bitPattern: pts))
    }

    static func appendUInt32(_ d: inout Data, _ v: UInt32) {
        d.append(UInt8(truncatingIfNeeded: v >> 24))
        d.append(UInt8(truncatingIfNeeded: v >> 16))
        d.append(UInt8(truncatingIfNeeded: v >> 8))
        d.append(UInt8(truncatingIfNeeded: v))
    }

    static func appendUInt64(_ d: inout Data, _ v: UInt64) {
        for i in 0..<8 { d.append(UInt8(truncatingIfNeeded: v >> (56 - 8 * UInt64(i)))) }
    }

    static func readUInt32(_ b: [UInt8], _ o: Int) -> UInt32 {
        (UInt32(b[o]) << 24) | (UInt32(b[o + 1]) << 16) | (UInt32(b[o + 2]) << 8) | UInt32(b[o + 3])
    }

    // MARK: - JSON

    static func jsonQuote(_ s: String) -> String {
        var out = "\""
        for u in s.unicodeScalars {
            switch u {
            case "\"": out += "\\\""
            case "\\": out += "\\\\"
            case "\n": out += "\\n"
            case "\r": out += "\\r"
            case "\t": out += "\\t"
            default:
                if u.value < 0x20 {
                    out += String(format: "\\u%04x", u.value)
                } else {
                    out.unicodeScalars.append(u)
                }
            }
        }
        out += "\""
        return out
    }

    // MARK: - Discovery

    struct DiscoveryReply: Equatable {
        let name: String
        let port: UInt16
        let version: Int
    }

    /// Parses a `VCAST!\n{json}` datagram; returns nil if it is not a valid reply.
    static func parseDiscoveryReply(_ data: Data) -> DiscoveryReply? {
        guard let text = String(data: data, encoding: .utf8), text.hasPrefix(discoveryReplyPrefix) else {
            return nil
        }
        let body = text.dropFirst(discoveryReplyPrefix.count)
            .trimmingCharacters(in: CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: "\u{0}")))
        guard let json = body.data(using: .utf8),
              let obj = (try? JSONSerialization.jsonObject(with: json)) as? [String: Any] else {
            return nil
        }
        var port = Int(defaultStreamPort)
        if let p = obj["port"] as? NSNumber { port = p.intValue }
        guard port >= 1 && port <= 65535 else { return nil }
        let ver = (obj["version"] as? NSNumber)?.intValue ?? version
        var name = (obj["name"] as? String) ?? ""
        if name.trimmingCharacters(in: .whitespaces).isEmpty { name = "OBS" }
        return DiscoveryReply(name: name, port: UInt16(port), version: ver)
    }

    // MARK: - Handshake

    enum HandshakeResult: Equatable {
        case ok(receiverName: String)
        case err(reason: String)
    }

    /// Parses the receiver's handshake line (with or without the trailing newline).
    static func parseHandshakeLine(_ line: String) -> HandshakeResult {
        var l = line
        // "\r\n" is a single Character in Swift.
        while let c = l.last, c == "\n" || c == "\r" || c == "\r\n" { l.removeLast() }
        if l == "VCAST/1 OK" { return .ok(receiverName: "") }
        if l.hasPrefix("VCAST/1 OK ") { return .ok(receiverName: String(l.dropFirst(11))) }
        if l == "VCAST/1 ERR" { return .err(reason: "refused") }
        if l.hasPrefix("VCAST/1 ERR ") { return .err(reason: String(l.dropFirst(12))) }
        return .err(reason: "unexpected reply: " + String(l.prefix(80)))
    }

    // MARK: - host[:port]

    struct HostPort: Equatable {
        let host: String
        let port: UInt16
    }

    /// Parses "ip", "ip:port", "host", "host:port", "[v6]" or "[v6]:port".
    static func parseHostPort(_ input: String) -> HostPort? {
        let s = input.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.isEmpty || s.contains(where: { $0.isWhitespace }) { return nil }
        var host: String
        var portText: String?
        let colons = s.filter { $0 == ":" }.count
        if s.hasPrefix("[") {
            guard let end = s.firstIndex(of: "]") else { return nil }
            host = String(s[s.index(after: s.startIndex)..<end])
            let rest = s[s.index(after: end)...]
            if !rest.isEmpty {
                guard rest.hasPrefix(":") else { return nil }
                portText = String(rest.dropFirst())
            }
        } else if colons == 1 {
            let parts = s.split(separator: ":", omittingEmptySubsequences: false)
            host = String(parts[0])
            portText = String(parts[1])
        } else {
            host = s // plain host or bare IPv6 address
        }
        if host.isEmpty { return nil }
        var port = defaultStreamPort
        if let t = portText {
            guard let p = Int(t), p >= 1, p <= 65535 else { return nil }
            port = UInt16(p)
        }
        return HostPort(host: host, port: port)
    }
}
