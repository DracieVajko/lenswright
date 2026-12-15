package eu.dracievajko.lenswright

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Text pulled out of a document. `method` names the parser, for the API. */
data class ExtractedDocument(val text: String, val method: String)

/** A generated document ready to be written to the output store. */
class CreatedDocument(val filename: String, val mime: String, val bytes: ByteArray)

/**
 * Pure document text handling: extraction for text/office formats and
 * generation of text, Markdown, CSV, JSON, DOCX and PDF.
 *
 * PDF and image *input* need Android APIs (PdfRenderer + OCR), so they stay in
 * the server route; everything here runs (and is tested) on a plain JVM.
 */
object DocumentText {
    const val MAX_INPUT_BYTES = 64 * 1024 * 1024
    const val MAX_TEXT_CHARS = 8 * 1024 * 1024

    private val TEXT_EXTENSIONS = setOf(
        "txt", "md", "markdown", "csv", "tsv", "log", "json", "jsonl", "xml",
        "html", "htm", "yaml", "yml", "ini", "srt", "vtt", "srt",
    )

    fun extensionOf(filename: String): String =
        filename.substringAfterLast('.', "").lowercase(Locale.US)

    /** Extraction for formats that need no Android runtime, or null. */
    fun extract(bytes: ByteArray, ext: String): ExtractedDocument? {
        if (bytes.size > MAX_INPUT_BYTES) return null
        val e = ext.lowercase(Locale.US)
        if (e in TEXT_EXTENSIONS) {
            return ExtractedDocument(String(bytes, Charsets.UTF_8).removePrefix("\uFEFF"), "text")
        }
        return when (e) {
            "docx" -> officeZip(bytes, DOCX_ENTRY)?.let { xml ->
                ExtractedDocument(docxText(xml), "docx-xml")
            }
            "pptx" -> pptxText(bytes)?.let { ExtractedDocument(it, "pptx-xml") }
            "xlsx" -> xlsxText(bytes)?.let { ExtractedDocument(it, "xlsx-xml") }
            "odt", "ods", "odp" -> officeZip(bytes, "content.xml")?.let { xml ->
                ExtractedDocument(odtText(xml), "odf-xml")
            }
            else -> null
        }
    }

    /** Generate a document. Unknown formats throw [IllegalArgumentException]. */
    fun create(format: String, title: String, text: String, filename: String = ""): CreatedDocument {
        val f = format.lowercase(Locale.US).trimStart('.')
        val base = filename.trim().ifEmpty {
            val slug = title.trim().ifEmpty { "document" }
                .lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .ifEmpty { "document" }
            "$slug.$f"
        }
        return when (f) {
            "txt", "text" -> CreatedDocument(withExtension(base, "txt"), "text/plain",
                text.toByteArray())
            "md", "markdown" -> CreatedDocument(withExtension(base, "md"), "text/markdown",
                ((if (title.isNotBlank()) "# $title\n\n" else "") + text).toByteArray())
            "csv" -> CreatedDocument(withExtension(base, "csv"), "text/csv", text.toByteArray())
            "json" -> CreatedDocument(withExtension(base, "json"), "application/json",
                text.toByteArray())
            "docx" -> CreatedDocument(withExtension(base, "docx"),
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                docx(title, text))
            "pdf" -> CreatedDocument(withExtension(base, "pdf"), "application/pdf",
                pdf(title, text))
            else -> throw IllegalArgumentException("unsupported format: $format")
        }
    }

    private fun withExtension(name: String, ext: String): String =
        if (name.substringAfterLast('.', "").equals(ext, ignoreCase = true)) name else "$name.$ext"

    // ---------------------------------------------------------------- zip

    /** Read a stream but never more than [limit] bytes; null when it is larger. */
    internal fun readCapped(input: java.io.InputStream, limit: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var remaining = limit
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            remaining -= n
            if (remaining < 0) return null
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun zipEntries(bytes: ByteArray, wanted: (String) -> Boolean): Map<String, ByteArray> =
        zipEntries(bytes, wanted, MAX_INPUT_BYTES.toLong())

    internal fun zipEntries(
        bytes: ByteArray,
        wanted: (String) -> Boolean,
        cap: Long,
    ): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && wanted(entry.name)) {
                    // Cap while reading: readBytes() would allocate a whole
                    // expanded entry before the size check could reject it.
                    val data = readCapped(zis, cap - total) ?: return emptyMap()
                    total += data.size
                    out[entry.name] = data
                }
                entry = zis.nextEntry
            }
        }
        return out
    }

    private fun officeZip(bytes: ByteArray, entry: String): String? =
        zipEntries(bytes) { it == entry }[entry]?.toString(Charsets.UTF_8)

    // ------------------------------------------------------------ extract

    private fun docxText(xml: String): String {
        val marked = xml
            .replace(Regex("<w:tab[^>]*/>"), "\t")
            .replace(Regex("<w:(br|cr)[^>]*/>"), "\n")
            .replace("</w:p>", "\n")
        return decodeXml(marked.replace(Regex("<[^>]+>"), ""))
            .lineSequence()
            .map { it.trimEnd() }
            .joinToString("\n")
            .trim()
    }

    private fun pptxText(bytes: ByteArray): String? {
        val slides = zipEntries(bytes) { Regex("ppt/slides/slide\\d+\\.xml").matches(it) }
        if (slides.isEmpty()) return null
        val ordered = slides.entries.sortedBy { entry ->
            Regex("(\\d+)").find(entry.key)?.value?.toIntOrNull() ?: 0
        }
        return ordered.joinToString("\n\n") { (name, data) ->
            val xml = data.toString(Charsets.UTF_8)
            val texts = Regex("<a:t[^>]*>(.*?)</a:t>", RegexOption.DOT_MATCHES_ALL)
                .findAll(xml)
                .map { decodeXml(it.groupValues[1]) }
                .toList()
            "-- ${name.substringAfterLast('/').substringBefore('.')} --\n" + texts.joinToString("\n")
        }.trim()
    }

    private fun xlsxText(bytes: ByteArray): String? {
        val entries = zipEntries(bytes) { it == "xl/sharedStrings.xml" || Regex("xl/worksheets/sheet\\d+\\.xml").matches(it) }
        if (entries.isEmpty()) return null
        val shared = entries["xl/sharedStrings.xml"]?.toString(Charsets.UTF_8)
            ?.let { xml ->
                Regex("<si>(.*?)</si>", RegexOption.DOT_MATCHES_ALL).findAll(xml)
                    .map { decodeXml(it.groupValues[1].replace(Regex("<[^>]+>"), "")) }
                    .toList()
            } ?: emptyList()
        val sheets = entries.filterKeys { it != "xl/sharedStrings.xml" }
            .entries.sortedBy { Regex("(\\d+)").find(it.key)?.value?.toIntOrNull() ?: 0 }
        val out = StringBuilder()
        for ((name, data) in sheets) {
            out.append("-- ").append(name.substringAfterLast('/').substringBefore('.')).append(" --\n")
            val xml = data.toString(Charsets.UTF_8)
            Regex("<row[^>]*>(.*?)</row>", RegexOption.DOT_MATCHES_ALL).findAll(xml).forEach { row ->
                val cells = Regex("<c([^>]*)>(.*?)</c>", RegexOption.DOT_MATCHES_ALL)
                    .findAll(row.groupValues[1])
                    .map { cell ->
                        val attrs = cell.groupValues[1]
                        val inner = cell.groupValues[2]
                        val raw = Regex("<v>(.*?)</v>", RegexOption.DOT_MATCHES_ALL)
                            .find(inner)?.groupValues?.get(1)
                        val inline = Regex("<t[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL)
                            .find(inner)?.groupValues?.get(1)
                        when {
                            attrs.contains("t=\"s\"") -> raw?.toIntOrNull()
                                ?.let { shared.getOrNull(it) } ?: raw.orEmpty()
                            inline != null -> decodeXml(inline)
                            else -> raw.orEmpty()
                        }
                    }
                    .toList()
                if (cells.any { it.isNotBlank() }) out.append(cells.joinToString("\t")).append('\n')
            }
        }
        return out.toString().trim()
    }

    private fun odtText(xml: String): String {
        val marked = xml
            .replace("</text:p>", "\n")
            .replace("</text:h>", "\n")
            .replace("<text:tab/>", "\t")
            .replace("<text:line-break/>", "\n")
        return decodeXml(marked.replace(Regex("<[^>]+>"), ""))
            .lineSequence().map { it.trimEnd() }.joinToString("\n").trim()
    }

    // -------------------------------------------------------------- create

    private fun docx(title: String, text: String): ByteArray {
        val paragraphs = buildList {
            if (title.isNotBlank()) add(paragraph(title, bold = true))
            text.lines().forEach { add(paragraph(it)) }
        }.joinToString("")
        val document = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$paragraphs<w:sectPr/></w:body></w:document>"""
        val types = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>"""
        val rels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>"""
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, body) in listOf(
                "[Content_Types].xml" to types,
                "_rels/.rels" to rels,
                "word/document.xml" to document,
            )) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray())
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun paragraph(text: String, bold: Boolean = false): String {
        val props = if (bold) "<w:pPr><w:rPr><w:b/></w:rPr></w:pPr>" else ""
        return "<w:p>$props<w:r><w:t xml:space=\"preserve\">${escapeXml(text)}</w:t></w:r></w:p>"
    }

    /**
     * A minimal, valid PDF 1.4 with Helvetica text, wrapped at ~92 columns and
     * paginated at 55 lines per A4 page. Pure bytes, so it is unit-testable.
     */
    private fun pdf(title: String, text: String): ByteArray {
        val lines = mutableListOf<String>()
        if (title.isNotBlank()) {
            lines.add(title)
            lines.add("")
        }
        for (raw in text.lines()) {
            val clean = raw.map { if (it.code in 32..126) it else '?' }.joinToString("")
            if (clean.isEmpty()) {
                lines.add("")
                continue
            }
            var rest = clean
            while (rest.length > 92) {
                var cut = rest.lastIndexOf(' ', 92)
                if (cut < 40) cut = 92
                lines.add(rest.substring(0, cut))
                rest = rest.substring(cut).trimStart()
            }
            lines.add(rest)
        }
        val pages = lines.chunked(55).ifEmpty { listOf(emptyList()) }

        val out = StringBuilder("%PDF-1.4\n")
        val offsets = HashMap<Int, Int>()
        fun obj(id: Int, body: String) {
            offsets[id] = out.length
            out.append(id).append(" 0 obj\n").append(body).append("\nendobj\n")
        }
        val maxId = 3 + pages.size * 2
        obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        val kids = pages.indices.joinToString(" ") { "${4 + it * 2} 0 R" }
        obj(2, "<< /Type /Pages /Kids [$kids] /Count ${pages.size} >>")
        obj(3, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
        pages.forEachIndexed { index, pageLines ->
            val pageId = 4 + index * 2
            val contentId = 5 + index * 2
            obj(pageId, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] " +
                "/Resources << /Font << /F1 3 0 R >> >> /Contents $contentId 0 R >>")
            val content = buildString {
                append("BT /F1 11 Tf 50 792 Td 14 TL\n")
                for (line in pageLines) append("(").append(escapePdf(line)).append(") Tj T*\n")
                append("ET")
            }
            obj(contentId, "<< /Length ${content.toByteArray(Charsets.US_ASCII).size} >>\n" +
                "stream\n$content\nendstream")
        }
        val xref = out.length
        out.append("xref\n0 ").append(maxId + 1).append("\n")
        out.append("0000000000 65535 f \n")
        for (id in 1..maxId) out.append(String.format(Locale.US, "%010d 00000 n \n", offsets[id] ?: 0))
        out.append("trailer\n<< /Size ").append(maxId + 1).append(" /Root 1 0 R >>\n")
        out.append("startxref\n").append(xref).append("\n%%EOF\n")
        return out.toString().toByteArray(Charsets.US_ASCII)
    }

    // --------------------------------------------------------------- util

    private fun escapePdf(value: String): String =
        value.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")

    private fun escapeXml(value: String): String =
        value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun decodeXml(value: String): String =
        value.replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
            .replace(Regex("&#(x?)([0-9a-fA-F]+);")) { match ->
                val code = if (match.groupValues[1] == "x") {
                    match.groupValues[2].toInt(16)
                } else {
                    match.groupValues[2].toInt()
                }
                String(Character.toChars(code))
            }

    private const val DOCX_ENTRY = "word/document.xml"
}
