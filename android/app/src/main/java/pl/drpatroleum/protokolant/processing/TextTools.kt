package pl.drpatroleum.protokolant.processing

import pl.drpatroleum.protokolant.data.Segment

/** Czyste funkcje tekstowe (bez Androida), testowane jednostkowo. */
object TextTools {

    /** Znane „halucynacje” Whispera po polsku, pojawiające się w ciszy lub szumie. */
    private val junk = listOf(
        Regex("""(?i)napisy\s+(stworzone|wykonane|przygotowane)\s+przez"""),
        Regex("""(?i)amara\.org"""),
        Regex("""(?i)^\W*(dziękuję za (obejrzenie|uwagę)|subskrybuj|zasubskrybuj)[\W]*$"""),
        Regex("""(?i)^\W*(\[?muzyka\]?|\[?śmiech\]?|\[?oklaski\]?)\W*$"""),
        Regex("""^\W*$"""),
    )

    fun isJunk(text: String): Boolean = junk.any { it.containsMatchIn(text.trim()) }

    /** Usuwa śmieci i zapętlenia (ten sam tekst powtórzony więcej niż 2 razy z rzędu). */
    fun cleanSegments(segments: List<Segment>): List<Segment> {
        val out = ArrayList<Segment>()
        var repeat = 0
        for (s in segments) {
            val t = collapseRepeats(s.text.trim())
            if (isJunk(t)) continue
            val prev = out.lastOrNull()
            if (prev != null && normalize(prev.text) == normalize(t)) {
                repeat++
                if (repeat >= 2) continue
            } else {
                repeat = 0
            }
            out += s.copy(text = t)
        }
        return out
    }

    /** Zapętlenie wewnątrz jednego segmentu: to samo zdanie kilka razy z rzędu zostaje raz. */
    fun collapseRepeats(text: String): String {
        val sentences = splitSentences(text)
        if (sentences.size < 2) return text
        val out = ArrayList<String>()
        for (sentence in sentences) {
            if (out.isNotEmpty() && normalize(out.last()) == normalize(sentence)) continue
            out += sentence
        }
        return out.joinToString(" ")
    }

    private fun normalize(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    fun formatClock(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    fun formatDuration(ms: Long): String {
        val min = (ms / 60_000).toInt()
        val sec = ((ms / 1000) % 60).toInt()
        return when {
            min >= 60 -> "${min / 60} h ${min % 60} min"
            min > 0 -> "$min min"
            else -> "$sec s"
        }
    }

    /** Czas pracy z dokładnością do sekund: „45 s”, „3 min 10 s”, „1 h 05 min”. */
    fun formatWork(ms: Long): String {
        val total = (ms + 500) / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return when {
            h > 0 -> "%d h %02d min".format(h, m)
            m > 0 -> "%d min %d s".format(m, s)
            else -> "$s s"
        }
    }

    /** Ile razy dłużej niż nagranie, np. „1,6× czasu nagrania”. */
    fun ratio(workMs: Long, recordingMs: Long): String? {
        if (workMs <= 0 || recordingMs < 1000) return null
        val r = workMs.toDouble() / recordingMs
        return String.format(java.util.Locale("pl"), "%.1f× czasu nagrania", r)
    }

    /**
     * Łączy segmenty w akapity z czasem początku: nowy akapit po przerwie > 2,5 s
     * albo gdy akapit przekroczy ~450 znaków (na granicy zdania).
     */
    fun buildTranscript(segments: List<Segment>): String {
        if (segments.isEmpty()) return ""
        val sb = StringBuilder()
        var para = StringBuilder()
        var paraStart = segments.first().startMs
        var lastEnd = segments.first().startMs
        fun flush() {
            if (para.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append("\n\n")
                sb.append('[').append(formatClock(paraStart)).append("] ").append(para.toString().trim())
            }
            para = StringBuilder()
        }
        for (s in segments) {
            val gap = s.startMs - lastEnd
            val endsSentence = para.trimEnd().lastOrNull()?.let { it == '.' || it == '?' || it == '!' } ?: false
            if (para.isNotEmpty() && (gap > 2500 || (para.length > 450 && endsSentence) || para.length > 900)) {
                flush()
            }
            if (para.isEmpty()) paraStart = s.startMs
            if (para.isNotEmpty()) para.append(' ')
            para.append(s.text.trim())
            lastEnd = s.endMs
        }
        flush()
        return sb.toString()
    }

    /** Akapity transkrypcji (niepuste bloki oddzielone pustą linią). */
    fun paragraphs(transcript: String): List<String> =
        transcript.split(Regex("""\n\s*\n""")).map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * Dzieli tekst na fragmenty o długości do [maxTokens] tokenów, na granicach akapitów,
     * a zbyt długie akapity na granicach zdań. [count] liczy tokeny.
     */
    fun chunk(paragraphs: List<String>, maxTokens: Int, count: (String) -> Int): List<String> {
        val pieces = ArrayList<String>()
        for (p in paragraphs) {
            if (count(p) <= maxTokens) {
                pieces += p
            } else {
                var cur = StringBuilder()
                val sentences = splitSentences(p).flatMap { sentence ->
                    if (count(sentence) <= maxTokens) listOf(sentence) else splitWords(sentence, maxTokens, count)
                }
                for (sentence in sentences) {
                    val candidate = if (cur.isEmpty()) sentence else "$cur $sentence"
                    if (cur.isNotEmpty() && count(candidate) > maxTokens) {
                        pieces += cur.toString()
                        cur = StringBuilder(sentence)
                    } else {
                        cur = StringBuilder(candidate)
                    }
                }
                if (cur.isNotEmpty()) pieces += cur.toString()
            }
        }
        val chunks = ArrayList<String>()
        var cur = StringBuilder()
        var curTokens = 0
        for (p in pieces) {
            val t = count(p)
            if (cur.isNotEmpty() && curTokens + t > maxTokens) {
                chunks += cur.toString()
                cur = StringBuilder()
                curTokens = 0
            }
            if (cur.isNotEmpty()) cur.append("\n\n")
            cur.append(p)
            curTokens += t
        }
        if (cur.isNotEmpty()) chunks += cur.toString()
        return chunks
    }

    /** Ostateczność dla bardzo długiego „zdania” bez kropek: dzieli po słowach. */
    private fun splitWords(text: String, maxTokens: Int, count: (String) -> Int): List<String> {
        val out = ArrayList<String>()
        var cur = StringBuilder()
        for (w in text.split(Regex("""\s+""")).filter { it.isNotEmpty() }) {
            val candidate = if (cur.isEmpty()) w else "$cur $w"
            if (cur.isNotEmpty() && count(candidate) > maxTokens) {
                out += cur.toString()
                cur = StringBuilder(w)
            } else {
                cur = StringBuilder(candidate)
            }
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    fun splitSentences(text: String): List<String> =
        text.split(Regex("""(?<=[.!?…])\s+""")).map { it.trim() }.filter { it.isNotEmpty() }
}
