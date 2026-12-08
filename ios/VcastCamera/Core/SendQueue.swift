import Foundation

/// Bounded queue between the encoders and the network writer (same policy as the Android
/// sender's SendQueue).
///
/// Frames are queued whole (header + payload). When the network cannot keep up:
///  - non-key video frames are dropped once more than `softLimitBytes` are queued, and from
///    then on every non-key video frame is dropped until the next keyframe;
///  - a keyframe evicts the stale video frames still waiting in the queue;
///  - audio frames are only dropped above `hardLimitBytes`;
///  - configuration / control frames are never dropped.
/// Every video drop returns `.droppedNeedSync` so the caller can ask the encoder for a keyframe.
final class SendQueue {
    enum Result: Equatable { case queued, dropped, droppedNeedSync, closed }

    private struct Item {
        let type: UInt8
        let data: Data
    }

    private let softLimitBytes: Int
    private let hardLimitBytes: Int
    private let lock = NSLock()
    private var items: [Item] = []
    private var head = 0
    private var queuedBytes = 0
    private var droppingVideo = false
    private var closedFlag = false
    private(set) var droppedVideoFrames = 0
    private(set) var droppedAudioFrames = 0

    init(softLimitBytes: Int = 1 << 20, hardLimitBytes: Int = 8 << 20) {
        self.softLimitBytes = softLimitBytes
        self.hardLimitBytes = hardLimitBytes
    }

    var isClosed: Bool { lock.lock(); defer { lock.unlock() }; return closedFlag }
    var count: Int { lock.lock(); defer { lock.unlock() }; return items.count - head }
    var bytes: Int { lock.lock(); defer { lock.unlock() }; return queuedBytes }

    func offer(type: UInt8, frame: Data) -> Result {
        lock.lock()
        defer { lock.unlock() }
        if closedFlag { return .closed }
        let n = frame.count
        switch type {
        case VcastProtocol.typeVideoFrame:
            if droppingVideo || queuedBytes + n > softLimitBytes {
                droppingVideo = true
                droppedVideoFrames += 1
                return .droppedNeedSync
            }
        case VcastProtocol.typeVideoKeyframe:
            if queuedBytes + n > softLimitBytes { evictVideoLocked() }
            if queuedBytes + n > hardLimitBytes {
                droppingVideo = true
                droppedVideoFrames += 1
                return .droppedNeedSync
            }
            droppingVideo = false
        case VcastProtocol.typeAudioFrame:
            if queuedBytes + n > hardLimitBytes {
                droppedAudioFrames += 1
                return .dropped
            }
        default:
            break
        }
        items.append(Item(type: type, data: frame))
        queuedBytes += n
        return .queued
    }

    private func evictVideoLocked() {
        var kept: [Item] = []
        kept.reserveCapacity(items.count - head)
        for item in items[head...] {
            if item.type == VcastProtocol.typeVideoFrame || item.type == VcastProtocol.typeVideoKeyframe {
                queuedBytes -= item.data.count
                droppedVideoFrames += 1
            } else {
                kept.append(item)
            }
        }
        items = kept
        head = 0
    }

    /// Next frame to send, or nil when empty.
    func poll() -> Data? {
        lock.lock()
        defer { lock.unlock() }
        guard head < items.count else { return nil }
        let item = items[head]
        head += 1
        queuedBytes -= item.data.count
        if head == items.count {
            items.removeAll(keepingCapacity: true)
            head = 0
        } else if head > 64 && head * 2 > items.count {
            items.removeFirst(head)
            head = 0
        }
        return item.data
    }

    /// Drops everything queued (used before sending BYE).
    func clear() {
        lock.lock()
        items.removeAll()
        head = 0
        queuedBytes = 0
        lock.unlock()
    }

    /// Queues `frame` even when closed for producers, then closes (for BYE).
    func offerFinal(_ frame: Data) {
        lock.lock()
        items.append(Item(type: VcastProtocol.typeBye, data: frame))
        queuedBytes += frame.count
        closedFlag = true
        lock.unlock()
    }

    func close() {
        lock.lock()
        closedFlag = true
        lock.unlock()
    }
}
