import XCTest
@testable import CJASOSCore

final class SwiftAudioRingBufferTests: XCTestCase {
    func testSnapshotReturnsWrittenBytesInOrder() {
        let ring = SwiftAudioRingBuffer(capacityBytes: 8)
        ring.append(Data([1, 2, 3, 4]))
        XCTAssertEqual(Array(ring.snapshot()), [1, 2, 3, 4])
    }

    func testSnapshotKeepsNewestBytesAfterWrap() {
        let ring = SwiftAudioRingBuffer(capacityBytes: 5)
        ring.append(Data([1, 2, 3, 4]))
        ring.append(Data([5, 6, 7]))
        XCTAssertEqual(Array(ring.snapshot()), [3, 4, 5, 6, 7])
    }

    func testClearEmptiesBuffer() {
        let ring = SwiftAudioRingBuffer(capacityBytes: 4)
        ring.append(Data([1, 2]))
        ring.clear()
        XCTAssertTrue(ring.snapshot().isEmpty)
    }
}
