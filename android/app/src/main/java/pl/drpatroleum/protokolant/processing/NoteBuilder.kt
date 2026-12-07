package pl.drpatroleum.protokolant.processing

/**
 * Polecenia dla modelu językowego i składanie notatki z kolejnych fragmentów.
 * Notatka ma wiernie uporządkować wszystko, co padło w nagraniu, a nie streszczać.
 */
object NoteBuilder {

    val SYSTEM = """
Jesteś skrupulatnym protokolantem. Porządkujesz automatyczne transkrypcje nagrań spotkań w języku polskim.
Twoja praca to wierne uporządkowanie treści, nie streszczenie. Nie pomijasz żadnej informacji, liczby, kwoty, daty, nazwy, nazwiska, argumentu ani zastrzeżenia.
Niczego nie dodajesz od siebie i niczego nie zgadujesz. Jeśli fragment jest niezrozumiały, piszesz to wprost zamiast zgadywać.
Piszesz poprawną polszczyzną, pełnymi zdaniami.
""".trim()

    fun chunkPrompt(chunk: String, index: Int, total: Int, previousTopic: String?): String {
        val position = if (total > 1) "To fragment ${index + 1} z $total." else "To całe nagranie."
        val continuity = if (previousTopic != null && index > 0) {
            "\nPoprzedni fragment kończył się wątkiem: „$previousTopic”. Jeśli ten fragment go kontynuuje, użyj tego samego nagłówka."
        } else ""
        return """
Poniżej jest transkrypcja nagrania spotkania (rozpoznawanie mowy mogło przekręcić pojedyncze słowa). $position$continuity

Przepisz CAŁĄ treść tego fragmentu w uporządkowanej formie, według zasad:
1. Nie streszczaj i niczego nie pomijaj. Każda informacja z fragmentu musi się znaleźć w notatce.
2. Niczego nie dodawaj od siebie.
3. Usuń tylko powtórzenia, przejęzyczenia i słowa-wypełniacze (yyy, eee, no, jakby, prawda).
4. Grupuj treść w wątki. Każdy wątek zacznij linią „## ” z krótkim tytułem, a pod nim wypisz w punktach „- ” wszystko, co w tym wątku padło, pełnymi zdaniami, w kolejności z nagrania.
5. Jeśli z wypowiedzi jasno wynika, kto mówi, podaj to. Jeśli nie wiadomo, nie zgaduj.
6. Ewidentnie przekręcone słowa popraw tylko wtedy, gdy znaczenie jest oczywiste z kontekstu.

Na końcu dodaj dokładnie dwie sekcje:
### USTALENIA
- każda decyzja lub ustalenie z tego fragmentu (jeśli brak, napisz „- brak”)
### ZADANIA
- Kto: … | Co: … | Do kiedy: … (jeśli termin nie padł, napisz „nie podano”; jeśli zadań brak, napisz „- brak”)

=== POCZĄTEK TRANSKRYPCJI ===
$chunk
=== KONIEC TRANSKRYPCJI ===
""".trim()
    }

    fun titlePrompt(headings: List<String>, firstLines: String): String = """
Na podstawie tematów omawianych na spotkaniu podaj krótki tytuł notatki (najwyżej 8 słów, bez cudzysłowów i bez kropki na końcu). Odpowiedz wyłącznie tytułem.

Tematy:
${headings.take(12).joinToString("\n") { "- $it" }}

Początek notatki:
$firstLines
""".trim()

    data class Part(val body: String, val decisions: List<String>, val tasks: List<String>)

    private val decisionsHeader = Regex("""(?im)^[ \t]*(#{1,6}[ \t]*|\*\*)?[ \t]*USTALENIA[ \t]*:?[ \t]*(\*\*)?[ \t]*$""")
    private val tasksHeader = Regex("""(?im)^[ \t]*(#{1,6}[ \t]*|\*\*)?[ \t]*ZADANIA[ \t]*:?[ \t]*(\*\*)?[ \t]*$""")

    /** Rozbiera odpowiedź modelu na przebieg, ustalenia i zadania. */
    fun parsePart(raw: String): Part {
        val text = dedupeLines(raw.replace("\r", "")).trim()
        val dm = decisionsHeader.find(text)
        val tm = tasksHeader.find(text)
        val bodyEnd = listOfNotNull(dm?.range?.first, tm?.range?.first).minOrNull() ?: text.length
        val body = text.substring(0, bodyEnd).trim()
        fun section(start: MatchResult?, other: MatchResult?): List<String> {
            if (start == null) return emptyList()
            val from = start.range.last + 1
            val to = if (other != null && other.range.first > start.range.first) other.range.first else text.length
            return items(text.substring(from.coerceAtMost(text.length), to.coerceAtLeast(from)))
        }
        return Part(body = normalizeBody(body), decisions = section(dm, tm), tasks = section(tm, dm))
    }

    private fun items(block: String): List<String> = block.lines()
        .map { it.trim().removePrefix("-").removePrefix("•").removePrefix("*").trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .filterNot { it.trimEnd('.').equals("brak", ignoreCase = true) || it.equals("brak zadań", true) || it.equals("brak ustaleń", true) }

    /** Ujednolica przebieg: wątki jako „## ”, punkty jako „- ”. */
    private fun normalizeBody(body: String): String = body.lines().joinToString("\n") { line ->
        val t = line.trimEnd()
        when {
            t.trimStart().startsWith("#") -> "## " + t.trimStart().trimStart('#').trim().trim('*').trim()
            t.trimStart().startsWith("* ") || t.trimStart().startsWith("• ") -> "- " + t.trimStart().drop(2)
            else -> t
        }
    }.replace(Regex("""\n{3,}"""), "\n\n").trim()

    /** Usuwa zapętlenia modelu: ta sama linia powtórzona więcej niż raz pod rząd. */
    fun dedupeLines(text: String): String {
        val out = ArrayList<String>()
        for (line in text.lines()) {
            if (line.isNotBlank() && out.isNotEmpty() && out.last().trim() == line.trim()) continue
            out += line
        }
        return out.joinToString("\n")
    }

    fun headings(body: String): List<String> =
        body.lines().filter { it.startsWith("## ") }.map { it.removePrefix("## ").trim() }

    fun cleanTitle(raw: String): String {
        val strip = charArrayOf('"', '„', '”', '“', '\'', '*', '#', ' ', '.', '\t')
        return raw.lines().firstOrNull { it.isNotBlank() }.orEmpty()
            .trim(*strip).removePrefix("Tytuł:").removePrefix("tytuł:").trim(*strip)
            .take(90)
    }

    /**
     * Składa końcową notatkę. [parts] to wyniki kolejnych fragmentów (null = model zawiódł,
     * wtedy wstawiamy surowy fragment transkrypcji, żeby nic nie zginęło).
     */
    fun assemble(
        title: String,
        dateLine: String,
        parts: List<Part?>,
        rawChunks: List<String>,
        modelInfo: String,
    ): String {
        val sb = StringBuilder()
        sb.append("# ").append(title).append("\n\n")
        sb.append(dateLine).append("\n\n")
        sb.append("## Przebieg spotkania\n")
        var lastHeading: String? = null
        parts.forEachIndexed { i, part ->
            if (part == null || part.body.isBlank()) {
                sb.append("\n### Fragment ${i + 1} (nieuporządkowany, z transkrypcji)\n")
                sb.append(rawChunks.getOrElse(i) { "" }.trim()).append('\n')
                lastHeading = null
                return@forEachIndexed
            }
            for (line in part.body.lines()) {
                if (line.startsWith("## ")) {
                    val h = line.removePrefix("## ").trim()
                    if (lastHeading != null && h.equals(lastHeading, ignoreCase = true)) continue
                    sb.append("\n### ").append(h).append('\n')
                    lastHeading = h
                } else if (line.isNotBlank()) {
                    sb.append(line).append('\n')
                }
            }
        }
        val decisions = parts.filterNotNull().flatMap { it.decisions }.distinct()
        val tasks = parts.filterNotNull().flatMap { it.tasks }.distinct()
        sb.append("\n## Ustalenia\n")
        if (decisions.isEmpty()) sb.append("- Nie odnotowano ustaleń.\n") else decisions.forEach { sb.append("- ").append(it).append('\n') }
        sb.append("\n## Zadania\n")
        if (tasks.isEmpty()) sb.append("- Nie odnotowano zadań.\n") else tasks.forEach { sb.append("- ").append(it).append('\n') }
        sb.append("\n---\n").append(modelInfo).append('\n')
        return sb.toString()
    }
}
