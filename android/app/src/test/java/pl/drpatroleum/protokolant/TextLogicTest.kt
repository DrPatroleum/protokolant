package pl.drpatroleum.protokolant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.drpatroleum.protokolant.audio.Wav
import pl.drpatroleum.protokolant.data.Segment
import pl.drpatroleum.protokolant.processing.NoteBuilder
import pl.drpatroleum.protokolant.processing.TextTools

class TextLogicTest {

    @Test
    fun usuwaHalucynacjeIZapetlenia() {
        val segs = listOf(
            Segment(0, 1000, "Dzień dobry, zaczynamy spotkanie."),
            Segment(1000, 2000, "Napisy stworzone przez społeczność Amara.org"),
            Segment(2000, 3000, "Budżet na przyszły rok."),
            Segment(3000, 4000, "Budżet na przyszły rok."),
            Segment(4000, 5000, "Budżet na przyszły rok."),
            Segment(5000, 6000, "Budżet na przyszły rok!"),
            Segment(6000, 7000, "  "),
            Segment(7000, 8000, "Dziękuję za uwagę."),
            Segment(8000, 9000, "Dziękuję za uwagę, kończymy o 15."),
        )
        val out = TextTools.cleanSegments(segs).map { it.text }
        assertEquals(
            listOf(
                "Dzień dobry, zaczynamy spotkanie.",
                "Budżet na przyszły rok.",
                "Budżet na przyszły rok.",
                "Dziękuję za uwagę, kończymy o 15.",
            ),
            out,
        )
    }

    @Test
    fun skladaAkapityZCzasem() {
        val segs = listOf(
            Segment(0, 2000, "Pierwsze zdanie."),
            Segment(2100, 4000, "Drugie zdanie."),
            Segment(9000, 11000, "Po dłuższej przerwie."),
            Segment(3_700_000, 3_702_000, "Po godzinie."),
        )
        val t = TextTools.buildTranscript(segs)
        assertEquals(
            "[00:00] Pierwsze zdanie. Drugie zdanie.\n\n[00:09] Po dłuższej przerwie.\n\n[1:01:40] Po godzinie.",
            t,
        )
        assertEquals(3, TextTools.paragraphs(t).size)
    }

    @Test
    fun dzieliNaFragmentyWedlugTokenow() {
        val words: (String) -> Int = { s -> s.split(Regex("\\s+")).count { it.isNotBlank() } }
        val paras = listOf(
            "a b c d e",
            "f g h",
            "i j k l m n o p q r s t. u v w. x y z.",
        )
        val chunks = TextTools.chunk(paras, 8, words)
        assertTrue(chunks.all { words(it) <= 8 })
        val joined = chunks.joinToString(" ").split(Regex("\\s+")).filter { it.isNotBlank() }
        assertEquals(paras.joinToString(" ").split(" ").filter { it.isNotBlank() }, joined)
    }

    @Test
    fun rozbieraOdpowiedzModelu() {
        val raw = """
## Budżet
- Omówiono budżet na 2027 rok, wstępnie 120 tys. zł.
- Ustalenia z poprzedniego spotkania nadal obowiązują.
- Ustalenia z poprzedniego spotkania nadal obowiązują.

**Harmonogram**
* Prace mają ruszyć w marcu.

### USTALENIA
- Budżet zostaje przyjęty wstępnie.
- brak

### Zadania:
- Kto: Anna | Co: przygotować kosztorys | Do kiedy: 15 stycznia
""".trimIndent()
        val p = NoteBuilder.parsePart(raw)
        assertEquals(listOf("Budżet zostaje przyjęty wstępnie."), p.decisions)
        assertEquals(listOf("Kto: Anna | Co: przygotować kosztorys | Do kiedy: 15 stycznia"), p.tasks)
        assertTrue(p.body.contains("## Budżet"))
        assertTrue(p.body.contains("- Prace mają ruszyć w marcu."))
        assertEquals(1, Regex("Ustalenia z poprzedniego").findAll(p.body).count())
        assertFalse(p.body.contains("USTALENIA"))
    }

    @Test
    fun skladaNotatkeIScalaWatki() {
        val p1 = NoteBuilder.Part("## Budżet\n- Zdanie A.", listOf("Decyzja 1"), emptyList())
        val p2 = NoteBuilder.Part("## budżet\n- Zdanie B.\n## Harmonogram\n- Zdanie C.", listOf("Decyzja 1", "Decyzja 2"), listOf("Kto: Jan | Co: X | Do kiedy: nie podano"))
        val note = NoteBuilder.assemble("Tytuł", "Data: dziś", listOf(p1, p2), listOf("a", "c"), "Info")
        assertEquals(1, Regex("### Budżet", RegexOption.IGNORE_CASE).findAll(note).count())
        val withGap = NoteBuilder.assemble("Tytuł", "Data: dziś", listOf(p1, null, p2), listOf("a", "surowy fragment", "c"), "Info")
        assertTrue(withGap.contains("surowy fragment"))
        assertTrue(note.contains("- Decyzja 2"))
        assertEquals(1, Regex("- Decyzja 1").findAll(note).count())
        assertTrue(note.contains("## Zadania\n- Kto: Jan"))
    }

    @Test
    fun czysciTytul() {
        assertEquals("Budżet gminy na 2027 rok", NoteBuilder.cleanTitle("„Budżet gminy na 2027 rok”.\n"))
        assertEquals("Plan prac", NoteBuilder.cleanTitle("Tytuł: Plan prac"))
    }

    @Test
    fun znajdujeNajcichszeMiejsce() {
        val s = FloatArray(16000) { i -> if (i in 9000..10000) 0.001f else 0.5f }
        val at = Wav.quietestIndex(s, 400)
        assertTrue("$at", at in 9000..10000)
    }

    @Test
    fun formatujeCzas() {
        assertEquals("02:05", TextTools.formatClock(125_000))
        assertEquals("1 h 5 min", TextTools.formatDuration(3_900_000))
        assertEquals("45 s", TextTools.formatDuration(45_000))
    }

    @Test
    fun czysciOdpowiedzZPierwszegoTestu() {
        // Fragmenty prawdziwej odpowiedzi modelu z pierwszego nagrania (pogrubienia, komentarze w zadaniach).
        val raw = """
## UJĘCIA
- **Osoba 1**: Można zadzwonić do niani.

### USTALENIA
- **Zatrudnienie niani**: Ustalono, że należy skontaktować się z nianią.

### ZADANIA
- **Kto: Osoba 2** | **Co: Zadzwonić do niani** | **Do kiedy: Nie podano**
- W transkrypcji występują powtórzenia i przejęzyczenia, które zostały zachowane zgodnie z instrukcją.
- Słowa-wypełniacze ("yyy", "eee") zostały usunięte.
""".trimIndent()
        val p = NoteBuilder.parsePart(raw)
        assertEquals(listOf("Kto: Osoba 2 | Co: Zadzwonić do niani | Do kiedy: Nie podano"), p.tasks)
        assertEquals(listOf("Zatrudnienie niani: Ustalono, że należy skontaktować się z nianią."), p.decisions)
        assertFalse(p.body.contains("**"))
        assertTrue(NoteBuilder.titleHeadings(p.body).isEmpty())
    }

    @Test
    fun zwijaZapetleniaWSegmencie() {
        assertEquals("Prawda. Tak jest.", TextTools.collapseRepeats("Prawda. Prawda. Prawda. Tak jest. Tak jest."))
        val segs = listOf(Segment(0, 1000, "Okej. Okej. Dobrze."))
        assertEquals("Okej. Dobrze.", TextTools.cleanSegments(segs).single().text)
    }

    @Test
    fun polecenieZawieraPrzykladIZasady() {
        val p = NoteBuilder.chunkPrompt("tekst", 0, 1, null)
        assertTrue(p.contains("PRZYKŁAD"))
        assertTrue(p.contains("Nie cytuj"))
        assertTrue(p.contains("=== POCZĄTEK TRANSKRYPCJI ===\ntekst\n=== KONIEC TRANSKRYPCJI ==="))
        val parsedExample = NoteBuilder.parsePart(p.substringAfter("Odpowiedź:\n").substringBefore("KONIEC PRZYKŁADU"))
        assertEquals(2, parsedExample.tasks.size)
        assertEquals(2, parsedExample.decisions.size)
    }

    @Test
    fun formatujeCzasPracy() {
        assertEquals("45 s", TextTools.formatWork(45_200))
        assertEquals("3 min 10 s", TextTools.formatWork(190_000))
        assertEquals("1 h 05 min", TextTools.formatWork(3_930_000))
        assertEquals("1,6× czasu nagrania", TextTools.ratio(96_000, 60_000))
    }
}
