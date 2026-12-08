import Foundation

/// How the phone is held. Raw values match UIDeviceOrientation.
enum DeviceRotation: Int, Equatable {
    case portrait = 1
    case portraitUpsideDown = 2
    case landscapeLeft = 3   // home button / bottom edge on the right
    case landscapeRight = 4  // home button / bottom edge on the left

    var isLandscape: Bool { self == .landscapeLeft || self == .landscapeRight }
}

/// The Orientation setting.
enum OrientationMode: String, Codable, CaseIterable, Identifiable {
    case auto, portrait, landscape
    var id: String { rawValue }
    var label: String {
        switch self {
        case .auto: return "Auto"
        case .portrait: return "Portrait"
        case .landscape: return "Landscape"
        }
    }

    var next: OrientationMode {
        switch self {
        case .auto: return .portrait
        case .portrait: return .landscape
        case .landscape: return .auto
        }
    }
}

enum Resolution: String, Codable, CaseIterable, Identifiable {
    case p720, p1080
    var id: String { rawValue }
    var label: String { self == .p720 ? "720p" : "1080p" }
    /// Landscape dimensions of the camera format.
    var landscapeSize: (width: Int, height: Int) { self == .p720 ? (1280, 720) : (1920, 1080) }
}

enum OrientationMath {
    /// The rotation the sent video uses.
    /// - Auto follows the phone; when it is flat or unknown (`device == nil`) the previous
    ///   choice stays.
    /// - Portrait is always upright portrait.
    /// - Landscape uses the way the phone is held when it is held sideways, otherwise the
    ///   last landscape direction (or landscape-left, the usual way to hold a phone).
    static func sendRotation(mode: OrientationMode, device: DeviceRotation?, previous: DeviceRotation,
                             lastLandscape: DeviceRotation = .landscapeLeft) -> DeviceRotation {
        switch mode {
        case .auto:
            return device ?? previous
        case .portrait:
            return .portrait
        case .landscape:
            if let d = device, d.isLandscape { return d }
            if previous.isLandscape { return previous }
            return lastLandscape.isLandscape ? lastLandscape : .landscapeLeft
        }
    }

    /// AVCaptureVideoOrientation raw value for a device rotation (portrait 1, upside down 2,
    /// landscapeRight 3, landscapeLeft 4). The device's landscape-left is the video's
    /// landscape-right and vice versa.
    static func captureVideoOrientationRaw(_ r: DeviceRotation) -> Int {
        switch r {
        case .portrait: return 1
        case .portraitUpsideDown: return 2
        case .landscapeLeft: return 3
        case .landscapeRight: return 4
        }
    }

    /// AVCaptureVideoOrientation raw value matching a UIInterfaceOrientation raw value
    /// (they share the same numbering).
    static func captureVideoOrientationRaw(interfaceOrientationRaw raw: Int) -> Int {
        (1...4).contains(raw) ? raw : 1
    }

    /// Size of the sent picture.
    static func encodedSize(resolution: Resolution, rotation: DeviceRotation) -> (width: Int, height: Int) {
        let s = resolution.landscapeSize
        return rotation.isLandscape ? (s.width, s.height) : (s.height, s.width)
    }

    static func encodedSize(resolution: Resolution, mode: OrientationMode, device: DeviceRotation?,
                            previous: DeviceRotation) -> (width: Int, height: Int) {
        encodedSize(resolution: resolution, rotation: sendRotation(mode: mode, device: device, previous: previous))
    }

    /// UIInterfaceOrientationMask raw value allowed by the mode
    /// (portrait 1<<1, upside down 1<<2, landscapeLeft 1<<4, landscapeRight 1<<3).
    static func interfaceMaskRaw(mode: OrientationMode, isPad: Bool) -> UInt {
        let portrait: UInt = 1 << 1
        let upsideDown: UInt = 1 << 2
        let landscape: UInt = (1 << 3) | (1 << 4)
        switch mode {
        case .auto: return isPad ? (portrait | upsideDown | landscape) : (portrait | landscape)
        case .portrait: return portrait
        case .landscape: return landscape
        }
    }
}

enum BitrateChoice: String, Codable, CaseIterable, Identifiable {
    case auto, m4, m8, m12
    var id: String { rawValue }
    var label: String {
        switch self {
        case .auto: return "Auto"
        case .m4: return "4 Mbps"
        case .m8: return "8 Mbps"
        case .m12: return "12 Mbps"
        }
    }

    func bitsPerSecond(width: Int, height: Int, fps: Int) -> Int {
        switch self {
        case .auto: return BitrateChoice.autoBitrate(width: width, height: height, fps: fps)
        case .m4: return 4_000_000
        case .m8: return 8_000_000
        case .m12: return 12_000_000
        }
    }

    /// About 0.13 bits per pixel at 30 fps, 1.5x that at 60 fps; 2–16 Mbps.
    /// 720p30 ≈ 4, 1080p30 ≈ 8, 1080p60 ≈ 12 Mbps.
    static func autoBitrate(width: Int, height: Int, fps: Int) -> Int {
        let pixels = Double(width * height)
        let fpsFactor = fps > 30 ? 1.5 : 1.0
        let bps = pixels * 30 * 0.13 * fpsFactor
        let mbps = (bps / 1_000_000).rounded()
        return Int(min(max(mbps, 2), 16)) * 1_000_000
    }
}

enum WhiteBalanceMode: String, Codable, CaseIterable, Identifiable {
    case auto, daylight, cloudy, indoor, fluorescent, manual
    var id: String { rawValue }
    var label: String {
        switch self {
        case .auto: return "Auto"
        case .daylight: return "Daylight"
        case .cloudy: return "Cloudy"
        case .indoor: return "Indoor"
        case .fluorescent: return "Fluorescent"
        case .manual: return "Manual"
        }
    }

    /// Colour temperature of a preset (nil for auto; manual uses the slider).
    var presetTemperature: Double? {
        switch self {
        case .auto, .manual: return nil
        case .daylight: return 5500
        case .cloudy: return 6500
        case .indoor: return 3200
        case .fluorescent: return 4000
        }
    }
}

enum ExposureMath {
    static let temperatureRange: ClosedRange<Double> = 2500...8000

    static func clampTemperature(_ k: Double) -> Double {
        guard k.isFinite else { return 5600 }
        return min(max(k, temperatureRange.lowerBound), temperatureRange.upperBound)
    }

    /// The temperature to apply for a white balance mode (nil = continuous auto).
    static func temperature(for mode: WhiteBalanceMode, manual: Double) -> Double? {
        switch mode {
        case .auto: return nil
        case .manual: return clampTemperature(manual)
        default: return mode.presetTemperature
        }
    }

    /// Device white balance gains must be within 1...maxGain.
    static func clampGains(red: Float, green: Float, blue: Float, maxGain: Float) -> (red: Float, green: Float, blue: Float) {
        let m = max(maxGain, 1)
        func c(_ v: Float) -> Float { v.isFinite ? min(max(v, 1), m) : 1 }
        return (c(red), c(green), c(blue))
    }

    static func clampISO(_ iso: Float, min lo: Float, max hi: Float) -> Float {
        guard hi >= lo else { return lo }
        return min(max(iso, lo), hi)
    }

    /// Shutter range in seconds: the format's range, never longer than one frame.
    static func shutterRange(minSeconds: Double, maxSeconds: Double, fps: Int) -> ClosedRange<Double> {
        let lo = max(minSeconds, 1e-6)
        let frame = 1.0 / Double(max(fps, 1))
        let hi = max(min(maxSeconds, frame), lo)
        return lo...hi
    }

    static func clampShutter(_ s: Double, range: ClosedRange<Double>) -> Double {
        guard s.isFinite else { return range.upperBound }
        return min(max(s, range.lowerBound), range.upperBound)
    }

    /// Slider position 0...1 to a shutter time, on a logarithmic scale.
    static func shutter(fromSlider t: Double, range: ClosedRange<Double>) -> Double {
        let lo = log(range.lowerBound), hi = log(range.upperBound)
        let tt = min(max(t, 0), 1)
        return clampShutter(exp(lo + (hi - lo) * tt), range: range)
    }

    static func slider(fromShutter s: Double, range: ClosedRange<Double>) -> Double {
        let lo = log(range.lowerBound), hi = log(range.upperBound)
        guard hi > lo else { return 1 }
        return min(max((log(clampShutter(s, range: range)) - lo) / (hi - lo), 0), 1)
    }

    static func formatShutter(_ s: Double) -> String {
        if s >= 1 { return String(format: "%.1f s", s) }
        return "1/\(Int((1 / s).rounded())) s"
    }

    static func formatISO(_ iso: Float) -> String { "ISO \(Int(iso.rounded()))" }

    static func formatTemperature(_ k: Double) -> String { "\(Int(k.rounded())) K" }

    static func clampZoom(_ z: Double, maxZoom: Double) -> Double {
        guard z.isFinite else { return 1 }
        return min(max(z, 1), max(maxZoom, 1))
    }
}

/// IPv4 helpers for discovery.
enum Subnet {
    static func parseIPv4(_ s: String) -> UInt32? {
        let parts = s.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4 else { return nil }
        var v: UInt32 = 0
        for p in parts {
            guard !p.isEmpty, p.allSatisfy({ $0.isASCII && $0.isNumber }), let n = UInt32(p), n <= 255 else {
                return nil
            }
            v = (v << 8) | n
        }
        return v
    }

    static func format(_ v: UInt32) -> String {
        "\(v >> 24).\((v >> 16) & 0xff).\((v >> 8) & 0xff).\(v & 0xff)"
    }

    static func prefixLength(netmask: UInt32) -> Int { netmask.nonzeroBitCount }

    /// Directed broadcast address, or nil for /31, /32 and /0.
    static func broadcast(address: UInt32, prefix: Int) -> UInt32? {
        guard (1...30).contains(prefix) else { return nil }
        let mask: UInt32 = ~UInt32(0) << UInt32(32 - prefix)
        return (address & mask) | ~mask
    }

    /// Hosts to ask one by one when broadcast is not allowed: the subnet when it is a /24 or
    /// smaller, otherwise the /24 around our own address. Excludes our own address, the
    /// network and broadcast addresses.
    static func scanHosts(address: UInt32, prefix: Int) -> [UInt32] {
        let p = min(max(prefix, 24), 30)
        let mask: UInt32 = ~UInt32(0) << UInt32(32 - p)
        let network = address & mask
        let bcast = network | ~mask
        var hosts: [UInt32] = []
        var h = network + 1
        while h < bcast {
            if h != address { hosts.append(h) }
            h += 1
        }
        return hosts
    }
}
