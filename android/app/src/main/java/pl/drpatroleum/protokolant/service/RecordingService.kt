package pl.drpatroleum.protokolant.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import pl.drpatroleum.protokolant.ProtokolantApp
import pl.drpatroleum.protokolant.R
import pl.drpatroleum.protokolant.audio.Wav
import pl.drpatroleum.protokolant.data.MeetingStatus
import pl.drpatroleum.protokolant.processing.TextTools
import pl.drpatroleum.protokolant.ui.MainActivity
import java.io.FileOutputStream
import kotlin.math.sqrt

data class RecordingState(
    val active: Boolean = false,
    val meetingId: String? = null,
    val elapsedMs: Long = 0,
    val level: Float = 0f,
    val paused: Boolean = false,
    val error: String? = null,
)

/** Nagrywanie w tle (także przy zgaszonym ekranie) do pliku WAV 16 kHz mono. */
class RecordingService : Service() {

    private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var paused = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start()
            ACTION_PAUSE -> setPaused(true)
            ACTION_RESUME -> setPaused(false)
            ACTION_STOP -> stop(process = true)
            ACTION_DISCARD -> stop(process = false)
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun start() {
        if (running) return
        val app = ProtokolantApp.instance
        val meeting = app.store.create()
        val file = app.store.audioFile(meeting.id)

        ServiceCompat.startForeground(
            this, NOTIF_ID, notification(meeting.id, 0, false),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Protokolant:nagrywanie").apply { acquire(12 * 60 * 60 * 1000L) }

        val minBuf = AudioRecord.getMinBufferSize(Wav.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufSize = maxOf(minBuf * 4, Wav.SAMPLE_RATE / 5 * 2)
        val recorder = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, Wav.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize)
        } catch (e: Exception) {
            null
        }
        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            _state.value = RecordingState(error = "Nie udało się uruchomić mikrofonu.")
            app.store.delete(meeting.id)
            stopSelfCleanly()
            return
        }

        running = true
        paused = false
        _state.value = RecordingState(active = true, meetingId = meeting.id)

        thread = Thread({
            val out = FileOutputStream(file)
            out.write(Wav.header(0))
            val buf = ShortArray(Wav.SAMPLE_RATE / 10)
            val bytes = ByteArray(buf.size * 2)
            var samplesWritten = 0L
            var lastNotif = 0L
            var lastMeta = 0L
            try {
                recorder.startRecording()
                while (running) {
                    val n = recorder.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    var sum = 0.0
                    for (i in 0 until n) sum += buf[i] * buf[i].toDouble()
                    val rms = sqrt(sum / n) / 32768.0
                    if (paused) {
                        _state.value = _state.value.copy(level = 0f, paused = true)
                        continue
                    }
                    for (i in 0 until n) {
                        bytes[2 * i] = (buf[i].toInt() and 0xFF).toByte()
                        bytes[2 * i + 1] = (buf[i].toInt() shr 8).toByte()
                    }
                    out.write(bytes, 0, n * 2)
                    samplesWritten += n
                    val elapsed = samplesWritten * 1000 / Wav.SAMPLE_RATE
                    _state.value = _state.value.copy(elapsedMs = elapsed, level = (rms * 4).toFloat().coerceIn(0f, 1f), paused = false)
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastNotif > 1000) {
                        lastNotif = now
                        updateNotification(meeting.id, elapsed, false)
                    }
                    if (now - lastMeta > 15_000) {
                        lastMeta = now
                        out.flush()
                        app.store.update(meeting.id) { it.copy(durationMs = elapsed) }
                    }
                }
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = "Błąd nagrywania: ${e.message}")
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
                out.flush()
                out.fd.sync()
                out.close()
                Wav.fixHeader(file)
            }
        }, "nagrywanie").apply { start() }
    }

    private fun setPaused(p: Boolean) {
        if (!running) return
        paused = p
        _state.value = _state.value.copy(paused = p)
        _state.value.meetingId?.let { updateNotification(it, _state.value.elapsedMs, p) }
    }

    private fun stop(process: Boolean) {
        val id = _state.value.meetingId
        running = false
        thread?.join(5000)
        thread = null
        val app = ProtokolantApp.instance
        if (id != null) {
            val file = app.store.audioFile(id)
            val duration = Wav.durationMs(file)
            if (!process || duration < 1500) {
                app.store.delete(id)
            } else {
                app.store.update(id) { it.copy(durationMs = duration, status = MeetingStatus.QUEUED, progress = 0, progressText = "Czeka na przetworzenie") }
                ProcessingService.enqueue(this, id)
            }
        }
        _state.value = RecordingState()
        stopSelfCleanly()
    }

    private fun stopSelfCleanly() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (running) {
            running = false
            thread?.join(3000)
        }
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun notification(id: String, elapsed: Long, isPaused: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, "recording"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val toggle = PendingIntent.getService(
            this, 2, Intent(this, RecordingService::class.java).setAction(if (isPaused) ACTION_RESUME else ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, ProtokolantApp.CH_RECORDING)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(if (isPaused) "Nagrywanie wstrzymane" else "Nagrywanie spotkania")
            .setContentText(TextTools.formatClock(elapsed))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, if (isPaused) "Wznów" else "Pauza", toggle)
            .addAction(0, "Zakończ", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun updateNotification(id: String, elapsed: Long, isPaused: Boolean) {
        val nm = getSystemService(android.app.NotificationManager::class.java)
        runCatching { nm.notify(NOTIF_ID, notification(id, elapsed, isPaused)) }
    }

    companion object {
        const val ACTION_START = "start"
        const val ACTION_PAUSE = "pause"
        const val ACTION_RESUME = "resume"
        const val ACTION_STOP = "stop"
        const val ACTION_DISCARD = "discard"
        private const val NOTIF_ID = 10

        private val _state = MutableStateFlow(RecordingState())
        val state: StateFlow<RecordingState> = _state.asStateFlow()

        fun send(context: Context, action: String) {
            val i = Intent(context, RecordingService::class.java).setAction(action)
            if (action == ACTION_START) context.startForegroundService(i) else context.startService(i)
        }
    }
}
