package za.co.cjasos.security.guard

import java.io.ByteArrayOutputStream
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Fixed-capacity PCM ring buffer. Audio stays in memory until an SOS flush. */
class AudioRingBuffer(private val capacityBytes: Int) {
    private val lock = ReentrantLock()
    private val data = ByteArray(capacityBytes.coerceAtLeast(1))
    private var writePosition = 0
    private var filled = 0

    fun append(bytes: ByteArray, length: Int) = lock.withLock {
        val count = length.coerceIn(0, bytes.size)
        if (count == 0) return
        if (count >= data.size) {
            System.arraycopy(bytes, count - data.size, data, 0, data.size)
            writePosition = 0
            filled = data.size
            return
        }
        var source = 0
        var remaining = count
        while (remaining > 0) {
            val step = minOf(remaining, data.size - writePosition)
            System.arraycopy(bytes, source, data, writePosition, step)
            writePosition = (writePosition + step) % data.size
            source += step
            remaining -= step
            filled = minOf(data.size, filled + step)
        }
    }

    fun snapshot(): ByteArray = lock.withLock {
        if (filled == 0) return ByteArray(0)
        val output = ByteArrayOutputStream(filled)
        if (filled < data.size) output.write(data, 0, filled)
        else {
            output.write(data, writePosition, data.size - writePosition)
            output.write(data, 0, writePosition)
        }
        output.toByteArray()
    }
}
