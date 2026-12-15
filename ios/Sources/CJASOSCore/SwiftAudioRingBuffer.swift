import Foundation

/// Fixed-capacity PCM ring buffer. Contents remain in memory until the caller
/// explicitly snapshots them after an SOS event.
public final class SwiftAudioRingBuffer {
    private let capacity: Int
    private let lock = NSLock()
    private var bytes: [UInt8]
    private var writePosition = 0
    private var filled = 0

    public init(capacityBytes: Int) {
        capacity = max(1, capacityBytes)
        bytes = [UInt8](repeating: 0, count: max(1, capacityBytes))
    }

    public func append(_ data: Data) {
        guard !data.isEmpty else { return }
        lock.lock()
        defer { lock.unlock() }

        if data.count >= capacity {
            let tail = data.suffix(capacity)
            bytes.replaceSubrange(0..<capacity, with: tail)
            writePosition = 0
            filled = capacity
            return
        }

        var sourceOffset = 0
        var remaining = data.count
        while remaining > 0 {
            let step = min(remaining, capacity - writePosition)
            let sourceRange = sourceOffset..<(sourceOffset + step)
            let targetRange = writePosition..<(writePosition + step)
            bytes.replaceSubrange(targetRange, with: data[sourceRange])
            writePosition = (writePosition + step) % capacity
            sourceOffset += step
            remaining -= step
            filled = min(capacity, filled + step)
        }
    }

    public func snapshot() -> Data {
        lock.lock()
        defer { lock.unlock() }
        guard filled > 0 else { return Data() }
        if filled < capacity { return Data(bytes[0..<filled]) }
        return Data(bytes[writePosition..<capacity] + bytes[0..<writePosition])
    }

    public func clear() {
        lock.lock()
        defer { lock.unlock() }
        bytes = [UInt8](repeating: 0, count: capacity)
        writePosition = 0
        filled = 0
    }
}
