package pl.drpatroleum.protokolant.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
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
import pl.drpatroleum.protokolant.data.Meeting
import pl.drpatroleum.protokolant.data.MeetingStatus
import pl.drpatroleum.protokolant.data.Segment
import pl.drpatroleum.protokolant.llama.LlamaEngine
import pl.drpatroleum.protokolant.models.ModelCatalog
import pl.drpatroleum.protokolant.processing.Cpu
import pl.drpatroleum.protokolant.processing.NoteBuilder
import pl.drpatroleum.protokolant.processing.TextTools
import pl.drpatroleum.protokolant.ui.MainActivity
import pl.drpatroleum.protokolant.whisper.WhisperEngine
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingDeque

/**
 * Przetwarzanie nagrań w tle, jedno po drugim: transkrypcja Whisperem (w kawałkach po ~10 min,
 * z zapisem postępu, więc po przerwie wznawia od miejsca, w którym skończyła), potem notatka
 * Bielikiem (fragment po fragmencie, też z wznawianiem). Postęp widać w powiadomieniu.
 */
class ProcessingService : Service() {

    private val queue = LinkedBlockingDeque<String>()
    private var worker: Thread? = null
    @Volatile private var currentId: String? = null
    @Volatile private var cancelRequested = false
    @Volatile private var whisper: WhisperEngine? = null
    @Volatile private var llama: LlamaEngine? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotify = 0L

    private val app get() = ProtokolantApp.instance
    private val store get() = app.store

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(
            this, NOTIF_ID, progressNotification("Przygotowanie…", "", -1),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        val id = intent?.getStringExtra(EXTRA_ID)
        when (intent?.action) {
            ACTION_ENQUEUE -> if (id != null) add(id)
            ACTION_CANCEL -> if (id != null) cancel(id)
            else -> resumePending()
        }
        ensureWorker()
        return START_STICKY
    }

    private fun add(id: String) {
        if (id == currentId || queue.contains(id)) return
        store.update(id) {
            it.copy(status = MeetingStatus.QUEUED, error = null, progressText = "Czeka na przetworzenie")
        }
        queue.add(id)
    }

    private fun resumePending() {
        store.reload()
        store.meetings.value
            .filter { it.isProcessing }
            .sortedBy { it.createdAt }
            .forEach { add(it.id) }
    }

    private fun cancel(id: String) {
        if (id == currentId) {
            cancelRequested = true
            whisper?.abort()
            llama?.abort()
        } else {
            queue.remove(id)
            store.update(id) { if (it.isProcessing) it.copy(status = MeetingStatus.CANCELLED, progressText = "Wstrzymane – możesz wznowić") else it }
        }
    }

    @Synchronized
    private fun ensureWorker() {
        if (worker?.isAlive == true) return
        if (queue.isEmpty()) {
            finishService()
            return
        }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Protokolant:przetwarzanie")
            .apply { acquire(24 * 60 * 60 * 1000L) }
        worker = Thread({
            try {
                while (true) {
                    val id = queue.poll() ?: break
                    currentId = id
                    cancelRequested = false
                    process(id)
                    currentId = null
                }
            } finally {
                closeEngines()
                currentId = null
                _busy.value = null
                mainHandler.post { if (queue.isEmpty()) finishService() else ensureWorker() }
            }
        }, "przetwarzanie").apply { priority = Thread.NORM_PRIORITY }
        worker!!.start()
    }

    private val mainHandler by lazy { android.os.Handler(mainLooper) }

    private fun finishService() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        cancelRequested = true
        whisper?.abort()
        llama?.abort()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ przetwarzanie

    private fun process(id: String) {
        val m = store.get(id) ?: return
        _busy.value = id
        val models = app.models
        if (!models.allRequiredReady()) {
            fail(id, "Brak modeli. Otwórz Modele i pobierz brakujące pliki, potem wznów przetwarzanie.")
            return
        }
        if (m.processingStartedAt == 0L) store.update(id) { it.copy(processingStartedAt = System.currentTimeMillis()) }
        try {
            if (!store.transcriptFile(id).exists()) transcribe(id)
            if (cancelRequested) return markCancelled(id)
            if (!store.noteFile(id).exists()) writeNote(id)
            if (cancelRequested) return markCancelled(id)
            val done = store.update(id) {
                it.copy(
                    status = MeetingStatus.DONE, progress = 100, progressText = "Gotowe", error = null,
                    processingFinishedAt = System.currentTimeMillis(),
                )
            }
            if (done != null) notifyDone(done)
        } catch (e: InterruptedException) {
            markCancelled(id)
        } catch (e: OutOfMemoryError) {
            closeEngines()
            fail(id, "Zabrakło pamięci. Zamknij inne aplikacje i wznów przetwarzanie.")
        } catch (e: Exception) {
            if (cancelRequested) markCancelled(id) else fail(id, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun transcribe(id: String) {
        val t0 = SystemClock.elapsedRealtime()
        try {
            transcribeWork(id)
        } finally {
            val d = SystemClock.elapsedRealtime() - t0
            store.update(id) { it.copy(transcribeWorkMs = it.transcribeWorkMs + d) }
        }
    }

    private fun transcribeWork(id: String) {
        val file = store.audioFile(id)
        if (!file.exists()) throw IllegalStateException("Nie ma już nagrania dźwiękowego, więc nie da się zrobić transkrypcji.")
        Wav.fixHeader(file)
        val total = Wav.sampleCount(file)
        if (total < Wav.SAMPLE_RATE) throw IllegalStateException("Nagranie jest za krótkie.")
        val models = app.models
        val whisperDef = models.whisperDef()
        store.update(id) {
            it.copy(status = MeetingStatus.TRANSCRIBING, progressText = "Wczytuję model rozpoznawania mowy…", whisperModel = whisperDef.id)
        }
        progress(id, "Transkrypcja", "Wczytuję model…", -1)
        val engine = whisper ?: WhisperEngine.load(models.file(whisperDef).absolutePath).also { whisper = it }
        llama?.close()
        llama = null
        val vad = models.file(ModelCatalog.VAD).takeIf { models.isReady(ModelCatalog.VAD) }?.absolutePath
        val threads = Cpu.recommendedThreads()

        var start = (store.get(id)?.transcribedMs ?: 0L) * Wav.SAMPLE_RATE / 1000
        var prompt = store.readSegments(id).takeLast(6).joinToString(" ") { it.text }.takeLast(220)
            .ifBlank { "Nagranie spotkania, rozmowa po polsku." }

        while (start < total) {
            if (cancelRequested) throw InterruptedException()
            val target = start + CHUNK_SAMPLES
            val end = if (target >= total - 90L * Wav.SAMPLE_RATE) total
            else Wav.quietestPoint(file, target, 30L * Wav.SAMPLE_RATE, total)
            val samples = Wav.readFloats(file, start, end)
            val startMs = start * 1000 / Wav.SAMPLE_RATE
            val segs = engine.transcribe(samples, "pl", threads, 5, vad, prompt) { p ->
                val done = start + (end - start) * p / 100
                val pct = (done * 100 / total).toInt()
                updateProgress(id, pct, "Transkrypcja: $pct%")
            }
            if (cancelRequested) throw InterruptedException()
            val mapped = segs.map { Segment(it.startMs + startMs, it.endMs + startMs, it.text) }
            val cleaned = TextTools.cleanSegments(mapped)
            store.appendSegments(id, cleaned)
            val endMs = end * 1000 / Wav.SAMPLE_RATE
            val pct = (end * 100 / total).toInt()
            store.update(id) { it.copy(transcribedMs = endMs, progress = pct, progressText = "Transkrypcja: $pct%") }
            cleaned.joinToString(" ") { it.text }.takeLast(220).takeIf { it.isNotBlank() }?.let { prompt = it }
            start = end
        }
        val transcript = TextTools.buildTranscript(TextTools.cleanSegments(store.readSegments(id)))
        store.writeTranscript(id, transcript)
    }

    private fun writeNote(id: String) {
        val t0 = SystemClock.elapsedRealtime()
        try {
            writeNoteWork(id)
        } finally {
            val d = SystemClock.elapsedRealtime() - t0
            store.update(id) { it.copy(noteWorkMs = it.noteWorkMs + d) }
        }
    }

    private fun writeNoteWork(id: String) {
        val models = app.models
        store.update(id) { it.copy(status = MeetingStatus.WRITING, progress = 0, progressText = "Wczytuję model językowy…") }
        progress(id, "Notatka", "Wczytuję model językowy…", -1)
        whisper?.close()
        whisper = null
        val threads = Cpu.recommendedThreads()
        val engine = llama ?: LlamaEngine.load(models.file(ModelCatalog.BIELIK).absolutePath, CONTEXT, threads).also { llama = it }

        val transcript = store.readTranscript(id)
        val meeting = store.get(id) ?: return
        if (transcript.isBlank()) {
            store.writeNote(id, "# ${meeting.title}\n\n${dateLine(meeting)}\n\nW nagraniu nie rozpoznano mowy.\n")
            return
        }

        val ctx = engine.contextSize
        val overhead = engine.countTokens(NoteBuilder.SYSTEM + NoteBuilder.chunkPrompt("", 0, 2, "x".repeat(40))) + 40
        // Odpowiedź bywa dłuższa niż fragment (pełne zdania), więc fragment to ok. 40% wolnego kontekstu.
        val chunkTokens = ((ctx - overhead) * 0.4).toInt().coerceIn(600, 2200)
        val chunks = TextTools.chunk(TextTools.paragraphs(transcript), chunkTokens) { engine.countTokens(it) }
        val partsDir = store.partsDir(id)
        store.update(id) { it.copy(noteTotal = chunks.size) }

        var previousTopic: String? = null
        for (i in chunks.indices) {
            if (cancelRequested) throw InterruptedException()
            val partFile = File(partsDir, "part_%03d.txt".format(i))
            if (partFile.exists()) {
                previousTopic = NoteBuilder.headings(NoteBuilder.parsePart(partFile.readText()).body).lastOrNull() ?: previousTopic
                continue
            }
            val chunk = chunks[i]
            val chunkTok = engine.countTokens(chunk)
            val prompt = NoteBuilder.chunkPrompt(chunk, i, chunks.size, previousTopic)
            val inTok = engine.countTokens(NoteBuilder.SYSTEM + prompt) + 32
            val maxOut = minOf(ctx - inTok - 16, (chunkTok * 1.8).toInt() + 600).coerceAtLeast(256)
            val expected = (chunkTok * 1.2).coerceAtLeast(200.0)
            val label = if (chunks.size > 1) "Notatka: fragment ${i + 1} z ${chunks.size}" else "Notatka"
            val out = engine.generate(NoteBuilder.SYSTEM, prompt, maxOut, temperature = 0.2f, repeatPenalty = 1.08f) { n ->
                val frac = if (n < 0) 0.1 * (-n) / inTok else 0.1 + 0.9 * minOf(1.0, n / expected)
                val pct = (((i + frac) / chunks.size) * 100).toInt()
                updateProgress(id, pct, "$label ($pct%)")
                !cancelRequested
            }
            if (cancelRequested) throw InterruptedException()
            partFile.writeText(out)
            previousTopic = NoteBuilder.headings(NoteBuilder.parsePart(out).body).lastOrNull() ?: previousTopic
            store.update(id) { it.copy(noteParts = i + 1) }
        }

        val parts = chunks.indices.map { i ->
            val raw = File(partsDir, "part_%03d.txt".format(i)).takeIf { it.exists() }?.readText().orEmpty()
            val part = NoteBuilder.parsePart(raw)
            // Zbyt krótka odpowiedź = model coś pominął; wtedy zostawiamy surowy fragment.
            if (part.body.length < chunks[i].length * 0.15) null else part
        }

        var title = meeting.title
        if (!meeting.titleFromUser) {
            updateProgress(id, 99, "Nadaję tytuł…")
            val headings = parts.filterNotNull().flatMap { NoteBuilder.titleHeadings(it.body) }
            if (headings.isNotEmpty()) {
                runCatching {
                    val first = parts.firstNotNullOfOrNull { it }?.body.orEmpty().take(600)
                    NoteBuilder.cleanTitle(engine.generate(NoteBuilder.SYSTEM, NoteBuilder.titlePrompt(headings, first), 40))
                }.getOrNull()?.takeIf { it.length in 3..90 }?.let { title = it }
            }
        }
        val info = "Notatkę przygotował na tym telefonie, bez internetu, model Bielik 4.5B (SpeakLeash) " +
            "na podstawie transkrypcji Whisper. Przed wysłaniem sprawdź ważne szczegóły w transkrypcji."
        val note = NoteBuilder.assemble(title, dateLine(meeting), parts, chunks, info)
        store.writeNote(id, note)
        store.update(id) { it.copy(title = title) }
    }

    private fun dateLine(m: Meeting): String {
        val date = SimpleDateFormat("d MMMM yyyy, HH:mm", Locale("pl")).format(Date(m.createdAt))
        return "Data: $date · Czas nagrania: ${TextTools.formatDuration(m.durationMs)}"
    }

    private fun closeEngines() {
        whisper?.close()
        whisper = null
        llama?.close()
        llama = null
    }

    private fun markCancelled(id: String) {
        store.update(id) { it.copy(status = MeetingStatus.CANCELLED, progressText = "Wstrzymane – możesz wznowić") }
    }

    private fun fail(id: String, message: String) {
        store.update(id) { it.copy(status = MeetingStatus.ERROR, error = message, progressText = "Błąd") }
        val nm = getSystemService(NotificationManager::class.java)
        runCatching {
            nm.notify(
                id.hashCode(),
                NotificationCompat.Builder(this, ProtokolantApp.CH_DONE)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("Nie udało się przetworzyć nagrania")
                    .setContentText(message)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                    .setContentIntent(openMeeting(id))
                    .setAutoCancel(true)
                    .build(),
            )
        }
    }

    // ------------------------------------------------------------------ powiadomienia

    private fun updateProgress(id: String, pct: Int, text: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotify < 1500) return
        lastNotify = now
        store.update(id) { it.copy(progress = pct.coerceIn(0, 100), progressText = text) }
        val m = store.get(id)
        progress(id, m?.title ?: "Przetwarzanie", text, pct)
    }

    private fun progress(id: String, title: String, text: String, pct: Int) {
        val nm = getSystemService(NotificationManager::class.java)
        runCatching { nm.notify(NOTIF_ID, progressNotification(title, text, pct, id)) }
    }

    private fun progressNotification(title: String, text: String, pct: Int, id: String? = null): Notification {
        val b = NotificationCompat.Builder(this, ProtokolantApp.CH_PROCESSING)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setProgress(100, pct.coerceAtLeast(0), pct < 0)
        if (id != null) {
            b.setContentIntent(openMeeting(id))
            val cancel = PendingIntent.getService(
                this, 3, Intent(this, ProcessingService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_ID, id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(0, "Wstrzymaj", cancel)
        }
        return b.build()
    }

    private fun notifyDone(m: Meeting) {
        val nm = getSystemService(NotificationManager::class.java)
        runCatching {
            nm.notify(
                m.id.hashCode(),
                NotificationCompat.Builder(this, ProtokolantApp.CH_DONE)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("Notatka gotowa")
                    .setContentText("${m.title}. Sprawdź i wyeksportuj.")
                    .setContentIntent(openMeeting(m.id))
                    .setAutoCancel(true)
                    .build(),
            )
        }
    }

    private fun openMeeting(id: String): PendingIntent = PendingIntent.getActivity(
        this, id.hashCode(),
        Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_MEETING, id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        private const val ACTION_ENQUEUE = "enqueue"
        private const val ACTION_CANCEL = "cancel"
        private const val ACTION_RESUME = "resume"
        private const val EXTRA_ID = "id"
        private const val NOTIF_ID = 20
        private const val CHUNK_SAMPLES = 10L * 60 * Wav.SAMPLE_RATE
        private const val CONTEXT = 8192

        private val _busy = MutableStateFlow<String?>(null)
        /** Id nagrania przetwarzanego w tej chwili (albo null). */
        val busy: StateFlow<String?> = _busy.asStateFlow()

        fun enqueue(context: Context, id: String) {
            context.startForegroundService(Intent(context, ProcessingService::class.java).setAction(ACTION_ENQUEUE).putExtra(EXTRA_ID, id))
        }

        fun cancel(context: Context, id: String) {
            context.startService(Intent(context, ProcessingService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_ID, id))
        }

        fun resumePending(context: Context) {
            context.startForegroundService(Intent(context, ProcessingService::class.java).setAction(ACTION_RESUME))
        }
    }
}
