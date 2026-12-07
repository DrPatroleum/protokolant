package pl.drpatroleum.protokolant.processing

/**
 * Polecenia dla modelu językowego i składanie notatki z kolejnych fragmentów.
 * Notatka ma wiernie uporządkować wszystko, co padło w nagraniu, a nie streszczać.
 */
object NoteBuilder {

    val SYSTEM = """
Jesteś skrupulatnym protokolantem. Porządkujesz automatyczne transkrypcje nagrań spotkań i rozmów w języku polskim.
Twoja praca to wierne uporządkowanie treści, nie streszczenie: nie pomijasz żadnej informacji, liczby, kwoty, daty, nazwy, nazwiska, argumentu ani zastrzeżenia.
Niczego nie dodajesz od siebie i niczego nie zgadujesz.
Piszesz własnymi słowami, poprawną polszczyzną, pełnymi zdaniami w trzeciej osobie. Nie cytujesz wypowiedzi dosłownie.
""".trim()

    /** Wzorzec odpowiedzi: małe modele dużo lepiej trzymają się formatu, gdy widzą przykład. */
    private val EXAMPLE = """
PRZYKŁAD
Transkrypcja: No to słuchaj, może w czwartek pojedziemy do tego warsztatu, bo ten hamulec piszczy, no. No w czwartek mogę, ale dopiero po szesnastej. Dobra, to ja jutro zadzwonię i się umówię. A, i trzeba kupić opony zimowe, ale to w przyszłym miesiącu.
Odpowiedź:
## Naprawa hamulców
- Hamulec w samochodzie piszczy, dlatego padła propozycja wizyty w warsztacie w czwartek.
- Druga osoba może jechać w czwartek, ale dopiero po 16:00.
- Jedna z osób jutro zadzwoni do warsztatu i umówi wizytę.
## Opony zimowe
- Trzeba kupić opony zimowe, ale dopiero w przyszłym miesiącu.
### USTALENIA
- Wizyta w warsztacie w czwartek po 16:00.
- Zakup opon zimowych w przyszłym miesiącu.
### ZADANIA
- Kto: nie podano | Co: zadzwonić do warsztatu i umówić wizytę | Do kiedy: jutro
- Kto: nie podano | Co: kupić opony zimowe | Do kiedy: przyszły miesiąc
KONIEC PRZYKŁADU
""".trim()

    fun chunkPrompt(chunk: String, index: Int, total: Int, previousTopic: String?): String {
        val position = if (total > 1) "To fragment ${index + 1} z $total." else "To całe nagranie."
        val continuity = if (previousTopic != null && index > 0) {
            "\nPoprzedni fragment kończył się wątkiem: „$previousTopic”. Jeśli ten fragment go kontynuuje, użyj tego samego nagłówka."
        } else ""
        return """
Poniżej jest automatyczna transkrypcja nagrania spotkania lub rozmowy. Rozpoznawanie mowy mogło przekręcić słowa. $position$continuity

Uporządkuj CAŁĄ treść według zasad:
1. Nie streszczaj i niczego nie pomijaj. Każda informacja z transkrypcji musi się znaleźć w notatce.
2. Niczego nie dodawaj od siebie i nie zgaduj.
3. Pisz własnymi słowami, pełnymi zdaniami, w trzeciej osobie (np. „Padła propozycja, żeby…”, „Jedna z osób chce…”). Nie cytuj wypowiedzi i nie używaj cudzysłowów.
4. Nie oznaczaj mówców jako „Osoba 1”, „Osoba 2”. Imię lub rolę podaj tylko wtedy, gdy padła w nagraniu.
5. Pomiń powtórzenia, przejęzyczenia, słowa-wypełniacze i przekleństwa. Fragmenty, z których nie da się wydobyć sensu, pomiń.
6. Przekręcone słowa popraw tylko wtedy, gdy znaczenie jest oczywiste z kontekstu (np. „obca osoba” zamiast „owca osoba”).
7. Grupuj treść w wątki. Każdy wątek zacznij linią „## ” z krótkim tytułem, pod nią punkty „- ”, w kolejności z nagrania.
8. Nie używaj pogrubień ani innych znaczników. Nie dodawaj żadnych uwag o transkrypcji ani o swojej pracy.

Na końcu dodaj dokładnie dwie sekcje, jak w przykładzie:
### USTALENIA
- każda decyzja lub ustalenie (jeśli brak, napisz „- brak”)
### ZADANIA
- Kto: … | Co: … | Do kiedy: … (jeśli osoba lub termin nie padły, napisz „nie podano”; jeśli zadań brak, napisz „- brak”)

$EXAMPLE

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
        return Part(
            body = normalizeBody(body),
            decisions = section(dm, tm).filterNot { isMeta(it) },
            tasks = section(tm, dm).filter { it.contains("Co:", ignoreCase = true) },
        )
    }

    private fun items(block: String): List<String> = block.lines()
        .map { stripMarkup(it.trim().removePrefix("-").removePrefix("•").removePrefix("*").trim()) }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .filterNot { it.trimEnd('.').equals("brak", ignoreCase = true) || it.equals("brak zadań", true) || it.equals("brak ustaleń", true) }

    /** Usuwa pogrubienia i kursywę w stylu Markdown (** __ *), których notatka nie używa. */
    fun stripMarkup(s: String): String = s
        .replace(Regex("""\*\*(.+?)\*\*"""), "$1")
        .replace(Regex("""__(.+?)__"""), "$1")
        .replace("**", "")

    private val metaRe = Regex(
        """(?i)(transkrypcj\w*|instrukcj\w*|nagrani\w*).{0,80}(zachowan\w*|usunięt\w*|poprawion\w*|przejęzycz\w*|wypełniacz\w*|pominięt\w*)""",
    )

    /** Komentarz modelu o własnej pracy (np. „Słowa-wypełniacze zostały usunięte”), nie treść spotkania. */
    fun isMeta(line: String): Boolean = metaRe.containsMatchIn(line) ||
        line.contains("słowa-wypełniacze", ignoreCase = true) || line.contains("zgodnie z instrukcją", ignoreCase = true)

    /** Ujednolica przebieg: wątki jako „## ”, punkty jako „- ”. */
    private fun normalizeBody(body: String): String = body.lines().filterNot { isMeta(it) }.joinToString("\n") { line ->
        val t = stripMarkup(line.trimEnd())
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

    /** Nagłówki nadające się do tytułu (bez pojedynczych słów wielkimi literami w stylu „USTALENIA”). */
    fun titleHeadings(body: String): List<String> = headings(body).filterNot { h ->
        h.length < 3 || (!h.contains(' ') && h == h.uppercase())
    }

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
