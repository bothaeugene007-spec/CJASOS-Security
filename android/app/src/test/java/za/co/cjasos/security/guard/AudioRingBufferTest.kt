package za.co.cjasos.security.guard

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioRingBufferTest {
    @Test fun emptySnapshotIsEmpty() {
        assertEquals(0, AudioRingBuffer(8).snapshot().size)
    }

    @Test fun preservesAppendedBytesInOrderBeforeCapacity() {
        val ring = AudioRingBuffer(8)
        ring.append(byteArrayOf(1, 2, 3), 3)
        ring.append(byteArrayOf(4, 5), 2)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), ring.snapshot())
    }

    @Test fun overwritesOldestBytesWhenCapacityIsExceeded() {
        val ring = AudioRingBuffer(5)
        ring.append(byteArrayOf(1, 2, 3, 4), 4)
        ring.append(byteArrayOf(5, 6, 7), 3)
        assertArrayEquals(byteArrayOf(3, 4, 5, 6, 7), ring.snapshot())
    }

    @Test fun largeAppendKeepsOnlyLastCapacityBytes() {
        val ring = AudioRingBuffer(4)
        ring.append(byteArrayOf(1, 2, 3, 4, 5, 6), 6)
        assertArrayEquals(byteArrayOf(3, 4, 5, 6), ring.snapshot())
    }

    @Test fun zeroOrNegativeLengthDoesNotChangeBuffer() {
        val ring = AudioRingBuffer(4)
        ring.append(byteArrayOf(1, 2), 2)
        ring.append(byteArrayOf(9, 9), 0)
        ring.append(byteArrayOf(8, 8), -1)
        assertArrayEquals(byteArrayOf(1, 2), ring.snapshot())
    }

    @Test fun lengthIsClampedToInputArraySize() {
        val ring = AudioRingBuffer(8)
        ring.append(byteArrayOf(7, 8, 9), 99)
        assertArrayEquals(byteArrayOf(7, 8, 9), ring.snapshot())
    }
}
