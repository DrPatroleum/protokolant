package pl.drpatroleum.protokolant.models

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import pl.drpatroleum.protokolant.data.Settings
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

enum class ModelKind { WHISPER, VAD, LLM }

data class ModelDef(
    val id: String,
    val kind: ModelKind,
    val title: String,
    val description: String,
    val fileName: String,
    val sizeLabel: String,
    val minBytes: Long,
    /** Bezpośredni adres pliku (Hugging Face). */
    val url: String? = null,
    /** Model z rejestru Ollama (namespace/nazwa:tag) – publiczny, bez logowania. */
    val ollama: String? = null,
    val sha1: String? = null,
)

object ModelCatalog {
    val WHISPER_TURBO = ModelDef(
        id = "whisper-turbo",
        kind = ModelKind.WHISPER,
        title = "Rozpoznawanie mowy: Whisper large-v3-turbo",
        description = "Zalecany. Bardzo dobra dokładność po polsku, kilka razy szybszy od pełnego large-v3.",
        fileName = "ggml-large-v3-turbo-q8_0.bin",
        sizeLabel = "834 MB",
        minBytes = 800L * 1024 * 1024,
        url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo-q8_0.bin",
        sha1 = "01bf15bedffe9f39d65c1b6ff9b687ea91f59e0e",
    )
    val WHISPER_LARGE = ModelDef(
        id = "whisper-large",
        kind = ModelKind.WHISPER,
        title = "Rozpoznawanie mowy: Whisper large-v3 (najdokładniejszy)",
        description = "Odrobinę dokładniejszy, ale transkrypcja trwa kilka razy dłużej. Godzina nagrania to kilka godzin pracy telefonu.",
        fileName = "ggml-large-v3-q5_0.bin",
        sizeLabel = "1,1 GB",
        minBytes = 1000L * 1024 * 1024,
        url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-q5_0.bin",
        sha1 = "e6e2ed78495d403bef4b7cff42ef4aaadcfea8de",
    )
    val VAD = ModelDef(
        id = "vad",
        kind = ModelKind.VAD,
        title = "Wykrywanie mowy (Silero VAD)",
        description = "Pomija ciszę, dzięki czemu Whisper nie „dopisuje” zdań, których nikt nie powiedział.",
        fileName = "ggml-silero-v6.2.0.bin",
        sizeLabel = "1 MB",
        minBytes = 200L * 1024,
        url = "https://huggingface.co/ggml-org/whisper-vad/resolve/main/ggml-silero-v6.2.0.bin",
    )
    val BIELIK = ModelDef(
        id = "bielik",
        kind = ModelKind.LLM,
        title = "Notatka: Bielik 4.5B v3.0 Instruct",
        description = "Polski model językowy od SpeakLeash. Porządkuje transkrypcję w notatkę. Wersja Q8_0, praktycznie bez utraty jakości.",
        fileName = "bielik-4.5b-v3.0-instruct-q8_0.gguf",
        sizeLabel = "5,1 GB",
        minBytes = 4000L * 1024 * 1024,
        ollama = "speakleash/bielik-4.5b-v3.0-instruct:Q8_0",
        url = "https://huggingface.co/speakleash/Bielik-4.5B-v3.0-Instruct-GGUF/resolve/main/Bielik-4.5B-v3.0-Instruct.Q8_0.gguf",
    )

    val all = listOf(WHISPER_TURBO, WHISPER_LARGE, VAD, BIELIK)
    fun byId(id: String) = all.first { it.id == id }
}

sealed class ModelState {
    data object Missing : ModelState()
    data class Downloading(val percent: Int, val bytes: Long, val total: Long) : ModelState()
    data object Verifying : ModelState()
    data object Ready : ModelState()
    data class Failed(val message: String) : ModelState()
}

class ModelManager(private val context: Context, private val settings: Settings) {

    private val dm = context.getSystemService(DownloadManager::class.java)
    private val scope = CoroutineScope(Dispatchers.IO)
    private val dir: File = (context.getExternalFilesDir("models") ?: File(context.filesDir, "models")).apply { mkdirs() }
    private val _states = MutableStateFlow<Map<String, ModelState>>(emptyMap())
    val states: StateFlow<Map<String, ModelState>> = _states.asStateFlow()
    private var poller: Job? = null

    init {
        refresh()
        if (ModelCatalog.all.any { settings.downloadId(it.id) >= 0 }) startPolling()
    }

    fun file(def: ModelDef) = File(dir, def.fileName)
    private fun okMarker(def: ModelDef) = File(dir, def.fileName + ".ok")
    private fun partFile(def: ModelDef) = File(dir, def.fileName + ".part")

    fun isReady(def: ModelDef) = file(def).exists() && okMarker(def).exists()

    fun whisperDef(): ModelDef = if (settings.whisperChoice == "large") ModelCatalog.WHISPER_LARGE else ModelCatalog.WHISPER_TURBO

    /** Wszystkie modele potrzebne do przetworzenia nagrania przy obecnych ustawieniach. */
    fun requiredModels() = listOf(whisperDef(), ModelCatalog.VAD, ModelCatalog.BIELIK)

    fun allRequiredReady() = requiredModels().all { isReady(it) }

    fun refresh() {
        val map = _states.value.toMutableMap()
        for (def in ModelCatalog.all) {
            val cur = map[def.id]
            if (cur is ModelState.Downloading || cur is ModelState.Verifying) continue
            if (cur is ModelState.Failed && !isReady(def)) continue
            map[def.id] = if (isReady(def)) ModelState.Ready else ModelState.Missing
        }
        _states.value = map
    }

    private fun setState(id: String, s: ModelState) {
        _states.value = _states.value.toMutableMap().apply { put(id, s) }
    }

    fun download(def: ModelDef) {
        if (isReady(def)) return
        setState(def.id, ModelState.Downloading(0, 0, 0))
        scope.launch {
            try {
                val (url, auth) = resolveUrl(def)
                partFile(def).delete()
                val req = DownloadManager.Request(Uri.parse(url))
                    .setTitle("Protokolant: ${def.title.substringAfter(": ")}")
                    .setDescription("Model do pracy bez internetu (${def.sizeLabel})")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                    .setAllowedOverMetered(true)
                    .setAllowedOverRoaming(true)
                    .setDestinationUri(Uri.fromFile(partFile(def)))
                if (auth != null) req.addRequestHeader("Authorization", auth)
                val id = dm.enqueue(req)
                settings.setDownloadId(def.id, id)
                startPolling()
            } catch (e: Exception) {
                setState(def.id, ModelState.Failed(e.message ?: "Nie udało się rozpocząć pobierania"))
            }
        }
    }

    fun cancel(def: ModelDef) {
        val id = settings.downloadId(def.id)
        if (id >= 0) dm.remove(id)
        settings.setDownloadId(def.id, -1)
        partFile(def).delete()
        setState(def.id, ModelState.Missing)
    }

    fun delete(def: ModelDef) {
        cancel(def)
        file(def).delete()
        okMarker(def).delete()
        setState(def.id, ModelState.Missing)
    }

    /** Import pliku modelu wskazanego przez użytkownika (np. pobranego wcześniej na komputerze). */
    fun importFrom(def: ModelDef, input: () -> InputStream?) {
        setState(def.id, ModelState.Verifying)
        scope.launch {
            try {
                val tmp = partFile(def)
                input()?.use { ins -> tmp.outputStream().use { ins.copyTo(it, 1 shl 20) } }
                    ?: throw IllegalStateException("Nie można otworzyć pliku")
                checkFile(def, tmp, checkHash = false)
                finish(def, tmp)
            } catch (e: Exception) {
                partFile(def).delete()
                setState(def.id, ModelState.Failed(e.message ?: "Nie udało się zaimportować pliku"))
            }
        }
    }

    private fun resolveUrl(def: ModelDef): Pair<String, String?> {
        val token = settings.hfToken.takeIf { it.isNotBlank() }?.let { "Bearer $it" }
        if (def.ollama != null) {
            runCatching { return ollamaBlobUrl(def) to null }
        }
        return (def.url ?: error("Brak adresu modelu")) to token
    }

    /** Adres pliku GGUF w rejestrze Ollama i jego suma SHA-256 (zapamiętana do weryfikacji). */
    private fun ollamaBlobUrl(def: ModelDef): String {
        val spec = def.ollama!!
        val name = spec.substringBefore(':')
        val tag = spec.substringAfter(':', "latest")
        val candidates = listOf(name, name.replaceFirst("speakleash/", "SpeakLeash/"))
        var lastError: Exception? = null
        for (n in candidates.distinct()) {
            try {
                val conn = URL("https://registry.ollama.ai/v2/$n/manifests/$tag").openConnection() as HttpURLConnection
                conn.setRequestProperty("Accept", "application/vnd.docker.distribution.manifest.v2+json")
                conn.connectTimeout = 20_000
                conn.readTimeout = 30_000
                if (conn.responseCode != 200) throw IllegalStateException("Rejestr Ollama: HTTP ${conn.responseCode}")
                val manifest = JSONObject(conn.inputStream.bufferedReader().readText())
                val layers = manifest.getJSONArray("layers")
                for (i in 0 until layers.length()) {
                    val l = layers.getJSONObject(i)
                    if (l.optString("mediaType") == "application/vnd.ollama.image.model") {
                        val digest = l.getString("digest")
                        File(dir, def.fileName + ".sha256").writeText(digest.removePrefix("sha256:"))
                        return "https://registry.ollama.ai/v2/$n/blobs/$digest"
                    }
                }
                throw IllegalStateException("W manifeście nie ma pliku modelu")
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Rejestr Ollama niedostępny")
    }

    private fun startPolling() {
        if (poller?.isActive == true) return
        poller = scope.launch {
            while (isActive) {
                var anyActive = false
                for (def in ModelCatalog.all) {
                    val id = settings.downloadId(def.id)
                    if (id < 0) continue
                    anyActive = true
                    poll(def, id)
                }
                if (!anyActive) break
                delay(1000)
            }
        }
    }

    private fun poll(def: ModelDef, id: Long) {
        val c = dm.query(DownloadManager.Query().setFilterById(id))
        c.use { cur ->
            if (cur == null || !cur.moveToFirst()) {
                settings.setDownloadId(def.id, -1)
                if (!isReady(def)) setState(def.id, ModelState.Failed("Pobieranie zostało anulowane"))
                return
            }
            val status = cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    settings.setDownloadId(def.id, -1)
                    setState(def.id, ModelState.Verifying)
                    scope.launch {
                        try {
                            checkFile(def, partFile(def), checkHash = true)
                            finish(def, partFile(def))
                        } catch (e: Exception) {
                            partFile(def).delete()
                            setState(def.id, ModelState.Failed(e.message ?: "Plik jest uszkodzony"))
                        }
                    }
                }
                DownloadManager.STATUS_FAILED -> {
                    val reason = cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                    settings.setDownloadId(def.id, -1)
                    dm.remove(id)
                    setState(def.id, ModelState.Failed(describeFailure(reason)))
                }
                else -> {
                    val pct = if (total > 0) (done * 100 / total).toInt() else 0
                    setState(def.id, ModelState.Downloading(pct, done, total))
                }
            }
        }
    }

    private fun describeFailure(reason: Int): String = when (reason) {
        401, 403 -> "Serwer wymaga zalogowania (HTTP $reason). Ustaw token Hugging Face w Ustawieniach albo wskaż plik z telefonu."
        404 -> "Nie znaleziono pliku na serwerze (HTTP 404)."
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Za mało miejsca w telefonie."
        DownloadManager.ERROR_CANNOT_RESUME -> "Nie można wznowić pobierania. Spróbuj ponownie."
        DownloadManager.ERROR_HTTP_DATA_ERROR, DownloadManager.ERROR_TOO_MANY_REDIRECTS -> "Błąd połączenia. Spróbuj ponownie."
        else -> "Pobieranie nieudane (kod $reason). Spróbuj ponownie."
    }

    private fun checkFile(def: ModelDef, f: File, checkHash: Boolean) {
        if (!f.exists() || f.length() < def.minBytes) {
            throw IllegalStateException("Plik jest za mały (${f.length() / 1024 / 1024} MB), to nie jest właściwy model.")
        }
        if (def.kind == ModelKind.LLM) {
            val magic = ByteArray(4)
            f.inputStream().use { it.read(magic) }
            if (String(magic, Charsets.US_ASCII) != "GGUF") throw IllegalStateException("To nie jest plik GGUF.")
        }
        if (!checkHash) return
        val sha1 = def.sha1
        if (sha1 != null) {
            setState(def.id, ModelState.Verifying)
            if (hash(f, "SHA-1") != sha1) throw IllegalStateException("Suma kontrolna się nie zgadza, plik jest uszkodzony. Pobierz ponownie.")
        }
        val shaFile = File(dir, def.fileName + ".sha256")
        if (def.kind == ModelKind.LLM && shaFile.exists()) {
            val expected = shaFile.readText().trim()
            if (expected.isNotEmpty() && hash(f, "SHA-256") != expected) {
                throw IllegalStateException("Suma kontrolna się nie zgadza, plik jest uszkodzony. Pobierz ponownie.")
            }
        }
    }

    private fun finish(def: ModelDef, tmp: File) {
        val target = file(def)
        target.delete()
        if (!tmp.renameTo(target)) throw IllegalStateException("Nie udało się zapisać modelu")
        okMarker(def).writeText("ok")
        setState(def.id, ModelState.Ready)
    }

    private fun hash(f: File, algorithm: String): String {
        val md = MessageDigest.getInstance(algorithm)
        f.inputStream().use { ins ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun freeSpaceBytes(): Long = dir.usableSpace
}
