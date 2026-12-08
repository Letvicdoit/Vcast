import Foundation
import AVFoundation
import CoreMedia

/// Encodes microphone sample buffers from the capture session to AAC-LC 48 kHz mono
/// (AudioToolbox's AAC encoder through AVAudioConverter). Raw AAC access units, no ADTS;
/// the AudioSpecificConfig goes in AUDIO_CONFIG first.
final class AudioEncoder {
    static let sampleRate = 48000
    static let channels = 1
    static let bitrate = 96_000

    var onFrame: ((UInt8, Data) -> Void)?

    private var converter: AVAudioConverter?
    private var inputFormat: AVAudioFormat?
    private var inputASBD: AudioStreamBasicDescription?
    private let outputFormat: AVAudioFormat?
    private var baseUs: Int64 = -1
    private var inputFramesSinceBase: Int64 = 0
    private var outputPackets: Int64 = 0
    private var lastPts: Int64 = .min
    private var configSent = false

    init() {
        var asbd = AudioStreamBasicDescription(
            mSampleRate: Float64(AudioEncoder.sampleRate), mFormatID: kAudioFormatMPEG4AAC,
            mFormatFlags: 0, mBytesPerPacket: 0, mFramesPerPacket: UInt32(AAC.samplesPerFrame),
            mBytesPerFrame: 0, mChannelsPerFrame: UInt32(AudioEncoder.channels), mBitsPerChannel: 0, mReserved: 0)
        outputFormat = AVAudioFormat(streamDescription: &asbd)
    }

    private let lock = NSLock()
    private var resetRequested = false

    /// Call when (re)starting so the receiver gets AUDIO_CONFIG again. Thread-safe; takes
    /// effect at the next buffer.
    func reset() {
        lock.lock()
        resetRequested = true
        lock.unlock()
    }

    private func resetNow() {
        converter = nil
        inputFormat = nil
        inputASBD = nil
        baseUs = -1
        configSent = false
    }

    func encode(_ sampleBuffer: CMSampleBuffer) {
        lock.lock()
        let doReset = resetRequested
        resetRequested = false
        lock.unlock()
        if doReset { resetNow() }
        guard let outFormat = outputFormat,
              let fd = CMSampleBufferGetFormatDescription(sampleBuffer),
              let asbdPtr = CMAudioFormatDescriptionGetStreamBasicDescription(fd) else { return }
        var asbd = asbdPtr.pointee
        let frames = CMSampleBufferGetNumSamples(sampleBuffer)
        guard frames > 0, asbd.mSampleRate > 0 else { return }

        if converter == nil || inputASBD.map({ !AudioEncoder.same($0, asbd) }) ?? true {
            guard let inFmt = AVAudioFormat(streamDescription: &asbd),
                  let conv = AVAudioConverter(from: inFmt, to: outFormat) else { return }
            conv.bitRate = AudioEncoder.bitrate
            conv.downmix = true
            converter = conv
            inputFormat = inFmt
            inputASBD = asbd
            baseUs = -1
        }
        guard let conv = converter, let inFmt = inputFormat,
              let pcm = AVAudioPCMBuffer(pcmFormat: inFmt, frameCapacity: AVAudioFrameCount(frames)) else { return }
        pcm.frameLength = AVAudioFrameCount(frames)
        let st = CMSampleBufferCopyPCMDataIntoAudioBufferList(sampleBuffer, at: 0, frameCount: Int32(frames),
                                                              into: pcm.mutableAudioBufferList)
        guard st == noErr else { return }

        if !configSent, let asc = AAC.audioSpecificConfig(sampleRate: AudioEncoder.sampleRate, channels: AudioEncoder.channels) {
            let payload = VcastProtocol.audioConfigPayload(codec: VcastProtocol.audioCodecAAC, sampleRate: AudioEncoder.sampleRate,
                                                           channels: AudioEncoder.channels, asc: asc)
            onFrame?(VcastProtocol.typeAudioConfig,
                     VcastProtocol.encodeFrame(type: VcastProtocol.typeAudioConfig, payload: payload, ptsUs: Connection.nowUs()))
            configSent = true
        }

        // Timestamps follow the AAC frame count, re-anchored to the capture clock when they
        // drift by more than 200 ms (e.g. after an interruption).
        let inPts = Int64(CMTimeGetSeconds(CMSampleBufferGetPresentationTimeStamp(sampleBuffer)) * 1_000_000)
        let expected = baseUs + inputFramesSinceBase * 1_000_000 / Int64(asbd.mSampleRate)
        if baseUs < 0 || abs(expected - inPts) > 200_000 {
            baseUs = inPts
            inputFramesSinceBase = 0
            outputPackets = 0
        }
        inputFramesSinceBase += Int64(frames)

        var fed = false
        let maxPacket = max(conv.maximumOutputPacketSize, 1536)
        while true {
            let out = AVAudioCompressedBuffer(format: outFormat, packetCapacity: 8, maximumPacketSize: maxPacket)
            var error: NSError?
            let status = conv.convert(to: out, error: &error) { _, inStatus in
                if fed {
                    inStatus.pointee = .noDataNow
                    return nil
                }
                fed = true
                inStatus.pointee = .haveData
                return pcm
            }
            if status == .error { break }
            emit(out)
            if status != .haveData || out.packetCount == 0 { break }
        }
    }

    private func emit(_ out: AVAudioCompressedBuffer) {
        guard out.packetCount > 0, let descs = out.packetDescriptions else { return }
        let base = out.data.assumingMemoryBound(to: UInt8.self)
        for i in 0..<Int(out.packetCount) {
            let d = descs[i]
            let size = Int(d.mDataByteSize)
            guard size > 0 else { continue }
            let payload = Data(bytes: base + Int(d.mStartOffset), count: size)
            var pts = AAC.framePts(baseUs: baseUs, frameIndex: outputPackets, sampleRate: AudioEncoder.sampleRate)
            outputPackets += 1
            if pts <= lastPts { pts = lastPts + 1 }
            lastPts = pts
            onFrame?(VcastProtocol.typeAudioFrame, VcastProtocol.encodeFrame(type: VcastProtocol.typeAudioFrame, payload: payload, ptsUs: pts))
        }
    }

    private static func same(_ a: AudioStreamBasicDescription, _ b: AudioStreamBasicDescription) -> Bool {
        a.mSampleRate == b.mSampleRate && a.mFormatID == b.mFormatID && a.mFormatFlags == b.mFormatFlags &&
            a.mChannelsPerFrame == b.mChannelsPerFrame && a.mBitsPerChannel == b.mBitsPerChannel &&
            a.mBytesPerFrame == b.mBytesPerFrame
    }
}
