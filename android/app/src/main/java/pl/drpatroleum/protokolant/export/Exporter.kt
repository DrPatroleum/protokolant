package pl.drpatroleum.protokolant.export

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File

enum class ExportFormat(val label: String, val extension: String, val mime: String) {
    PDF("PDF", "pdf", "application/pdf"),
    DOCX("Word (DOCX)", "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    TXT("Tekst (TXT)", "txt", "text/plain"),
}

object Exporter {

    /** Treść do eksportu: notatka, opcjonalnie z pełną transkrypcją na końcu. */
    fun content(note: String, transcript: String, withTranscript: Boolean): String {
        if (!withTranscript || transcript.isBlank()) return note.trimEnd() + "\n"
        return note.trimEnd() + "\n\n## Pełna transkrypcja\n\n" + transcript.trim() + "\n"
    }

    fun bytes(format: ExportFormat, text: String, title: String): ByteArray = when (format) {
        ExportFormat.TXT -> plainText(text).toByteArray(Charsets.UTF_8)
        ExportFormat.DOCX -> Docx.build(text, title)
        ExportFormat.PDF -> pdf(text)
    }

    fun fileName(title: String, format: ExportFormat): String {
        val safe = title.replace(Regex("""[\\/:*?"<>|\n\r\t]"""), " ").replace(Regex("""\s+"""), " ").trim().take(80)
        return (safe.ifBlank { "Notatka" }) + "." + format.extension
    }

    /** Tekst bez znaczników nagłówków, czytelny w każdym edytorze. */
    fun plainText(text: String): String = text.lines().joinToString("\n") { line ->
        when {
            line.startsWith("# ") -> line.drop(2).uppercase()
            line.startsWith("## ") -> "\n" + line.drop(3).uppercase()
            line.startsWith("### ") -> line.drop(4)
            line.trim() == "---" -> "—".repeat(20)
            else -> line
        }
    }

    /** Wysyłka e-mailem: plik w pamięci podręcznej, udostępniony przez FileProvider. */
    fun emailIntent(context: Context, format: ExportFormat, text: String, title: String): Intent {
        val dir = File(context.cacheDir, "eksport").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = File(dir, fileName(title, format))
        f.writeBytes(bytes(format, text, title))
        val uri: Uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = format.mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, "W załączniku notatka ze spotkania: $title.")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            selector = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
        }
        return Intent.createChooser(send, "Wyślij notatkę e-mailem")
    }

    // ------------------------------------------------------------------ PDF

    private const val PAGE_W = 595
    private const val PAGE_H = 842
    private const val MARGIN = 56f

    private fun pdf(text: String): ByteArray {
        val doc = PdfDocument()
        val width = (PAGE_W - 2 * MARGIN).toInt()
        val body = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f; color = Color.rgb(25, 25, 25) }
        val h1 = TextPaint(body).apply { textSize = 18f; typeface = Typeface.DEFAULT_BOLD; color = Color.rgb(31, 58, 95) }
        val h2 = TextPaint(body).apply { textSize = 14f; typeface = Typeface.DEFAULT_BOLD; color = Color.rgb(31, 58, 95) }
        val h3 = TextPaint(body).apply { textSize = 11.5f; typeface = Typeface.DEFAULT_BOLD }
        val small = TextPaint(body).apply { textSize = 8.5f; color = Color.rgb(110, 110, 110) }

        var pageNo = 0
        var page: PdfDocument.Page? = null
        var y = 0f

        fun newPage() {
            page?.let { doc.finishPage(it) }
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNo).create())
            y = MARGIN
            page!!.canvas.drawText("$pageNo", PAGE_W - MARGIN, PAGE_H - 28f, small.apply { textAlign = android.graphics.Paint.Align.RIGHT })
            small.textAlign = android.graphics.Paint.Align.LEFT
        }

        fun block(content: String, paint: TextPaint, indent: Float = 0f, before: Float = 0f, after: Float = 4f, bullet: Boolean = false) {
            if (page == null) newPage()
            y += before
            val w = (width - indent).toInt().coerceAtLeast(50)
            val layout = StaticLayout.Builder.obtain(content, 0, content.length, paint, w)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.15f)
                .setIncludePad(false)
                .build()
            for (line in 0 until layout.lineCount) {
                val lh = (layout.getLineBottom(line) - layout.getLineTop(line)).toFloat()
                if (y + lh > PAGE_H - MARGIN) newPage()
                val c = page!!.canvas
                if (bullet && line == 0) c.drawText("•", MARGIN + indent - 10f, y - layout.getLineAscent(line), paint)
                val s = content.substring(layout.getLineStart(line), layout.getLineEnd(line)).trimEnd('\n')
                c.drawText(s, MARGIN + indent, y - layout.getLineAscent(line), paint)
                y += lh
            }
            y += after
        }

        for (raw in text.lines()) {
            val line = raw.trimEnd()
            when {
                line.isBlank() -> y += 3f
                line.startsWith("# ") -> block(line.drop(2), h1, after = 10f)
                line.startsWith("## ") -> block(line.drop(3), h2, before = 10f, after = 6f)
                line.startsWith("### ") -> block(line.drop(4), h3, before = 6f, after = 3f)
                line.startsWith("- ") -> block(line.drop(2), body, indent = 14f, after = 2f, bullet = true)
                line.trim() == "---" -> {
                    if (page == null) newPage()
                    y += 6f
                    page!!.canvas.drawLine(MARGIN, y, PAGE_W - MARGIN, y, small)
                    y += 8f
                }
                else -> block(line, body)
            }
        }
        if (page == null) newPage()
        doc.finishPage(page!!)
        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        return out.toByteArray()
    }
}
