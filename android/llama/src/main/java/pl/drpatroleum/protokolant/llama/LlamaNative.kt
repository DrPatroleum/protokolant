package pl.drpatroleum.protokolant.llama

/**
 * Odbiorca postępu generowania. Liczba ujemna = tyle tokenów polecenia już przeczytano,
 * dodatnia = tyle tokenów odpowiedzi już wygenerowano. Zwróć false, żeby przerwać.
 */
fun interface LlamaProgress {
    fun onToken(count: Int): Boolean
}

/** Niskopoziomowy most do llama.cpp. Używaj przez [LlamaEngine]. */
object LlamaNative {
    init {
        System.loadLibrary("protokolant_llama")
    }

    external fun load(modelPath: String, contextSize: Int, threads: Int): Long
    external fun free(handle: Long)
    external fun abort(handle: Long)
    external fun contextSize(handle: Long): Int
    external fun countTokens(handle: Long, text: ByteArray): Int
    external fun generate(
        handle: Long,
        system: ByteArray,
        user: ByteArray,
        maxTokens: Int,
        temperature: Float,
        repeatPenalty: Float,
        listener: LlamaProgress?,
    ): ByteArray?
}

class LlamaEngine private constructor(private var handle: Long) : AutoCloseable {

    @Volatile private var closed = false

    val contextSize: Int get() = LlamaNative.contextSize(handle)

    fun countTokens(text: String): Int = LlamaNative.countTokens(handle, text.toByteArray(Charsets.UTF_8))

    fun generate(
        system: String,
        user: String,
        maxTokens: Int,
        temperature: Float = 0.2f,
        repeatPenalty: Float = 1.08f,
        onProgress: (Int) -> Boolean = { true },
    ): String {
        check(!closed) { "Model językowy został zamknięty" }
        val out = LlamaNative.generate(
            handle,
            system.toByteArray(Charsets.UTF_8),
            user.toByteArray(Charsets.UTF_8),
            maxTokens, temperature, repeatPenalty,
            LlamaProgress { n -> onProgress(n) },
        ) ?: throw IllegalStateException("Model językowy nie zwrócił odpowiedzi")
        return String(out, Charsets.UTF_8)
    }

    fun abort() {
        if (!closed) LlamaNative.abort(handle)
    }

    override fun close() {
        if (closed) return
        closed = true
        LlamaNative.free(handle)
        handle = 0
    }

    companion object {
        fun load(modelPath: String, contextSize: Int, threads: Int): LlamaEngine {
            val h = LlamaNative.load(modelPath, contextSize, threads)
            require(h != 0L) { "Nie udało się wczytać modelu językowego" }
            return LlamaEngine(h)
        }
    }
}
