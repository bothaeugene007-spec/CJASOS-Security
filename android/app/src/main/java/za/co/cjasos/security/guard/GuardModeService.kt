package za.co.cjasos.security.guard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Armed-only microphone capture. The rolling buffer is RAM-only; it is flushed
 * to a WAV file only after an explicit SOS action is integrated.
 */
class GuardModeService : Service() {
    companion object {
        private const val CHANNEL_ID = "cjasos_guard"
        private const val NOTIFICATION_ID = 4101
        const val ACTION_SOS = "za.co.cjasos.security.ACTION_SOS"
        private const val RATE = 16_000
        private const val BYTES_PER_SAMPLE = 2
        private const val BUFFER_SECONDS = 12
    }

    private val running = AtomicBoolean(false)
    private val ring = AudioRingBuffer(RATE * BYTES_PER_SAMPLE * BUFFER_SECONDS)
    private var recorder: AudioRecord? = null
    private var captureThread: Thread? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SOS) {
            flushPreTriggerAudio()
            return START_NOT_STICKY
        }
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else startForeground(NOTIFICATION_ID, notification)
        startAudioBuffer()
        return START_STICKY
    }

    private fun startAudioBuffer() {
        if (!running.compareAndSet(false, true)) return
        val minSize = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minSize <= 0) { running.set(false); stopSelf(); return }
        val audio = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minSize, RATE))
        if (audio.state != AudioRecord.STATE_INITIALIZED) {
            audio.release(); running.set(false); stopSelf(); return
        }
        recorder = audio
        audio.startRecording()
        captureThread = thread(name = "cjasos-guard-audio") {
            val chunk = ByteArray(maxOf(minSize, RATE))
            while (running.get()) {
                val read = audio.read(chunk, 0, chunk.size)
                if (read > 0) ring.append(chunk, read)
            }
        }
    }

    private fun stopAudioBuffer() {
        running.set(false)
        try { recorder?.stop() } catch (_: Exception) {}
        recorder?.release()
        recorder = null
        captureThread?.join(500)
        captureThread = null
    }

    private fun flushPreTriggerAudio() {
        val pcm = ring.snapshot()
        if (pcm.isEmpty()) return
        val directory = File(filesDir, "sos_evidence").apply { mkdirs() }
        val file = File(directory, "pre_trigger_${System.currentTimeMillis()}.wav")
        FileOutputStream(file).use { out ->
            val dataSize = pcm.size
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray()); header.putInt(36 + dataSize); header.put("WAVE".toByteArray())
            header.put("fmt ".toByteArray()); header.putInt(16); header.putShort(1); header.putShort(1)
            header.putInt(RATE); header.putInt(RATE * BYTES_PER_SAMPLE); header.putShort(2); header.putShort(16)
            header.put("data".toByteArray()); header.putInt(dataSize)
            out.write(header.array()); out.write(pcm)
        }
        // TODO: create incident, hash and upload evidence using the authenticated API.
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("CJASOS Guard Mode is armed")
            .setContentText("Tap CJASOS to disarm. Microphone monitoring is active.")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Guard Mode", NotificationManager.IMPORTANCE_LOW))
        }
    }

    override fun onDestroy() {
        running.set(false)
        try { recorder?.stop() } catch (_: Exception) {}
        recorder?.release()
        recorder = null
        captureThread?.join(500)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
