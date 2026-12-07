package pl.drpatroleum.protokolant.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Spotkania zapisane jako foldery w pamięci aplikacji (niedostępne dla innych aplikacji):
 * meta.json, audio.wav, segments.jsonl, transcript.txt, note.txt, parts/ (fragmenty notatki).
 */
class MeetingStore(context: Context) {

    private val root = File(context.filesDir, "meetings").apply { mkdirs() }
    private val lock = Any()
    private val _meetings = MutableStateFlow<List<Meeting>>(emptyList())
    val meetings: StateFlow<List<Meeting>> = _meetings.asStateFlow()

    init {
        reload()
    }

    fun reload() {
        val list = root.listFiles()?.mapNotNull { dir ->
            val f = File(dir, "meta.json")
            if (!f.exists()) null else runCatching { Meeting.fromJson(JSONObject(f.readText())) }.getOrNull()
        }.orEmpty().sortedByDescending { it.createdAt }
        _meetings.value = list
    }

    fun dir(id: String) = File(root, id)
    fun audioFile(id: String) = File(dir(id), "audio.wav")
    fun segmentsFile(id: String) = File(dir(id), "segments.jsonl")
    fun transcriptFile(id: String) = File(dir(id), "transcript.txt")
    fun noteFile(id: String) = File(dir(id), "note.txt")
    fun partsDir(id: String) = File(dir(id), "parts").apply { mkdirs() }

    fun get(id: String): Meeting? = synchronized(lock) {
        val f = File(dir(id), "meta.json")
        if (!f.exists()) null else runCatching { Meeting.fromJson(JSONObject(f.readText())) }.getOrNull()
    }

    fun create(): Meeting = synchronized(lock) {
        val now = System.currentTimeMillis()
        var id = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(now))
        var n = 1
        while (dir(id).exists()) id = "${id.substringBefore('_')}_${n++}"
        dir(id).mkdirs()
        val title = "Spotkanie " + SimpleDateFormat("d.MM.yyyy, HH:mm", Locale("pl")).format(Date(now))
        val m = Meeting(id = id, title = title, createdAt = now)
        writeMeta(m)
        m
    }

    fun save(m: Meeting) = synchronized(lock) { writeMeta(m) }

    /** Zmiana metadanych na aktualnej wersji z dysku (bezpieczne przy równoległych zmianach). */
    fun update(id: String, change: (Meeting) -> Meeting): Meeting? = synchronized(lock) {
        val cur = get(id) ?: return null
        val next = change(cur)
        writeMeta(next)
        next
    }

    private fun writeMeta(m: Meeting) {
        val d = dir(m.id).apply { mkdirs() }
        val tmp = File(d, "meta.json.tmp")
        tmp.writeText(m.toJson().toString(1))
        tmp.renameTo(File(d, "meta.json"))
        val list = _meetings.value.filter { it.id != m.id } + m
        _meetings.value = list.sortedByDescending { it.createdAt }
    }

    fun delete(id: String) = synchronized(lock) {
        dir(id).deleteRecursively()
        _meetings.value = _meetings.value.filter { it.id != id }
    }

    fun readSegments(id: String): List<Segment> {
        val f = segmentsFile(id)
        if (!f.exists()) return emptyList()
        return f.readLines().filter { it.isNotBlank() }.mapNotNull {
            runCatching { JSONObject(it).let { o -> Segment(o.getLong("s"), o.getLong("e"), o.getString("t")) } }.getOrNull()
        }
    }

    fun appendSegments(id: String, segments: List<Segment>) {
        if (segments.isEmpty()) return
        segmentsFile(id).appendText(segments.joinToString("") { JSONObject().put("s", it.startMs).put("e", it.endMs).put("t", it.text).toString() + "\n" })
    }

    fun readTranscript(id: String): String = transcriptFile(id).takeIf { it.exists() }?.readText().orEmpty()
    fun readNote(id: String): String = noteFile(id).takeIf { it.exists() }?.readText().orEmpty()
    fun writeTranscript(id: String, text: String) = atomicWrite(transcriptFile(id), text)
    fun writeNote(id: String, text: String) = atomicWrite(noteFile(id), text)

    fun deleteAudio(id: String) {
        audioFile(id).delete()
        update(id) { it.copy(audioDeleted = true) }
    }

    /** Usuwa wyniki przetwarzania, żeby zacząć od nowa (nagranie zostaje). */
    fun resetTranscription(id: String) {
        segmentsFile(id).delete()
        transcriptFile(id).delete()
        resetNote(id)
    }

    fun resetNote(id: String) {
        noteFile(id).delete()
        partsDir(id).deleteRecursively()
    }

    private fun atomicWrite(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(f)
    }
}
