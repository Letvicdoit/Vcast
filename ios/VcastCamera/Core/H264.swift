import Foundation

/// H.264 bitstream helpers. VideoToolbox produces AVCC (length-prefixed NAL units) with the
/// parameter sets in the format description; the Vcast receiver expects Annex-B (start codes)
/// with SPS+PPS sent in VIDEO_CONFIG.
enum H264 {
    static let startCode: [UInt8] = [0, 0, 0, 1]

    /// Converts length-prefixed NAL units to Annex-B. Returns nil if the data is malformed.
    static func avccToAnnexB(_ avcc: Data, nalLengthSize: Int = 4) -> Data? {
        guard (1...4).contains(nalLengthSize) else { return nil }
        let b = [UInt8](avcc)
        var out = Data(capacity: b.count + 16)
        var i = 0
        let n = b.count
        while i < n {
            guard i + nalLengthSize <= n else { return nil }
            var len = 0
            for k in 0..<nalLengthSize { len = (len << 8) | Int(b[i + k]) }
            i += nalLengthSize
            guard len > 0, i + len <= n else { return nil }
            out.append(contentsOf: startCode)
            out.append(contentsOf: b[i..<(i + len)])
            i += len
        }
        return out
    }

    /// Joins raw parameter sets (SPS, PPS, ...) into one Annex-B blob.
    static func annexB(parameterSets: [Data]) -> Data {
        var out = Data()
        for ps in parameterSets where !ps.isEmpty {
            out.append(contentsOf: startCode)
            out.append(ps)
        }
        return out
    }

    /// NAL unit types found in an Annex-B stream (for tests and diagnostics).
    static func nalTypes(annexB d: Data) -> [UInt8] {
        let b = [UInt8](d)
        var types: [UInt8] = []
        var i = 0
        while i + 3 < b.count {
            if b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1 {
                types.append(b[i + 3] & 0x1f)
                i += 3
            } else {
                i += 1
            }
        }
        return types
    }
}

/// AAC helpers.
enum AAC {
    static let sampleRates = [96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350]
    static let objectTypeLC = 2
    static let samplesPerFrame = 1024

    /// The 2-byte MPEG-4 AudioSpecificConfig (what Android calls csd-0).
    static func audioSpecificConfig(objectType: Int = objectTypeLC, sampleRate: Int, channels: Int) -> Data? {
        guard let idx = sampleRates.firstIndex(of: sampleRate), (1...7).contains(channels),
              (1...30).contains(objectType) else { return nil }
        let bits = (objectType << 11) | (idx << 7) | (channels << 3)
        return Data([UInt8(bits >> 8), UInt8(bits & 0xff)])
    }

    /// Presentation time of the `frameIndex`-th AAC frame after `baseUs`.
    static func framePts(baseUs: Int64, frameIndex: Int64, sampleRate: Int) -> Int64 {
        baseUs + frameIndex * Int64(samplesPerFrame) * 1_000_000 / Int64(sampleRate)
    }
}
