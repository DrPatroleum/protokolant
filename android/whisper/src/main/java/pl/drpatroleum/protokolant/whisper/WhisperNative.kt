package pl.drpatroleum.protokolant.whisper

/** Odbiorca postępu transkrypcji (0–100 dla bieżącego kawałka nagrania). */
fun interface WhisperProgress {
    fun onProgress(percent: Int)
}

/** Niskopoziomowy most do whisper.cpp. Używaj przez [WhisperEngine]. */
object WhisperNative {
    init {
        System.loadLibrary("protokolant_whisper")
    }

    external fun init(modelPath: String): Long
    external fun free(handle: Long)
    external fun abort(handle: Long)
    external fun transcribe(
        handle: Long,
        samples: FloatArray,
        language: String,
        threads: Int,
        beamSize: Int,
        vadModelPath: String?,
        initialPrompt: ByteArray?,
        listener: WhisperProgress?,
    ): Int
    external fun segmentT0(handle: Long, index: Int): Long
    external fun segmentT1(handle: Long, index: Int): Long
    external fun segmentNoSpeech(handle: Long, index: Int): Float
    external fun segmentText(handle: Long, index: Int): ByteArray
    external fun systemInfo(): String
}

data class WhisperSegment(val startMs: Long, val endMs: Long, val text: String, val noSpeech: Float)

/** Wygodna nakładka: jeden wczytany model, transkrypcja kolejnych kawałków nagrania. */
class WhisperEngine private constructor(private var handle: Long) : AutoCloseable {

    @Volatile private var closed = false

    fun transcribe(
        samples: FloatArray,
        language: String,
        threads: Int,
        beamSize: Int,
        vadModelPath: String?,
        initialPrompt: String?,
        onProgress: (Int) -> Unit,
    ): List<WhisperSegment> {
        check(!closed) { "Model whisper został zamknięty" }
        val n = WhisperNative.transcribe(
            handle, samples, language, threads, beamSize, vadModelPath,
            initialPrompt?.toByteArray(Charsets.UTF_8),
            WhisperProgress { p -> onProgress(p.coerceIn(0, 100)) },
        )
        if (n == -2) throw InterruptedException("Przerwano transkrypcję")
        if (n < 0) throw IllegalStateException("Błąd transkrypcji (kod $n)")
        return (0 until n).map { i ->
            WhisperSegment(
                startMs = WhisperNative.segmentT0(handle, i),
                endMs = WhisperNative.segmentT1(handle, i),
                text = String(WhisperNative.segmentText(handle, i), Charsets.UTF_8).trim(),
                noSpeech = WhisperNative.segmentNoSpeech(handle, i),
            )
        }
    }

    fun abort() {
        if (!closed) WhisperNative.abort(handle)
    }

    override fun close() {
        if (closed) return
        closed = true
        WhisperNative.free(handle)
        handle = 0
    }

    companion object {
        fun load(modelPath: String): WhisperEngine {
            val h = WhisperNative.init(modelPath)
            require(h != 0L) { "Nie udało się wczytać modelu rozpoznawania mowy" }
            return WhisperEngine(h)
        }
    }
}
