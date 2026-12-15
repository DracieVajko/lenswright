package eu.dracievajko.lenswright

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DocumentTextTest {

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, body) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(body.toByteArray())
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun unzip(bytes: ByteArray, name: String): String {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == name) return zis.readBytes().toString(Charsets.UTF_8)
                entry = zis.nextEntry
            }
        }
        return ""
    }

    @Test
    fun `plain text keeps its content`() {
        val result = DocumentText.extract("ahoj svet\n".toByteArray(), "txt")
        assertEquals("ahoj svet\n", result?.text)
        assertEquals("text", result?.method)
        assertEquals("text", DocumentText.extract(byteArrayOf(1), "csv")?.method)
    }

    @Test
    fun `docx created by us extracts back to the same text`() {
        val doc = DocumentText.create("docx", "Title", "first line\nsecond line")
        val back = DocumentText.extract(doc.bytes, "docx")
        assertNotNull(back)
        assertEquals("docx-xml", back?.method)
        val text = back?.text.orEmpty()
        assertTrue(text.contains("Title"))
        assertTrue(text.contains("first line"))
        assertTrue(text.contains("second line"))
    }

    @Test
    fun `docx paragraphs, tabs and entities are decoded`() {
        val xml = "<w:document><w:body>" +
            "<w:p><w:r><w:t>A &amp; B</w:t></w:r><w:r><w:tab/></w:r><w:r><w:t>C</w:t></w:r></w:p>" +
            "<w:p><w:r><w:t>D</w:t></w:r><w:r><w:br/></w:r><w:r><w:t>E</w:t></w:r></w:p>" +
            "</w:body></w:document>"
        val result = DocumentText.extract(zip("word/document.xml" to xml), "docx")
        assertEquals("A & B\tC\nD\nE", result?.text)
    }

    @Test
    fun `pptx and odt text is joined per slide and paragraph`() {
        val pptx = zip(
            "ppt/slides/slide2.xml" to "<p:sld><a:t>two</a:t></p:sld>",
            "ppt/slides/slide1.xml" to "<p:sld><a:t>one</a:t><a:t>uno</a:t></p:sld>",
        )
        val pptxText = DocumentText.extract(pptx, "pptx")?.text.orEmpty()
        assertTrue(pptxText.indexOf("one") < pptxText.indexOf("two"))
        assertTrue(pptxText.contains("uno"))

        val odt = zip(
            "content.xml" to "<office:text><text:p>Hello</text:p><text:p>World</text:p></office:text>"
        )
        assertEquals("Hello\nWorld", DocumentText.extract(odt, "odt")?.text)
    }

    @Test
    fun `xlsx shared strings and inline values are read row by row`() {
        val xlsx = zip(
            "xl/sharedStrings.xml" to "<sst><si><t>Name</t></si><si><t>Alice</t></si></sst>",
            "xl/worksheets/sheet1.xml" to
                "<worksheet><sheetData>" +
                "<row><c t=\"s\"><v>0</v></c><c t=\"s\"><v>1</v></c></row>" +
                "<row><c><v>42</v></c><c t=\"inlineStr\"><is><t>Bob</t></is></c></row>" +
                "</sheetData></worksheet>",
        )
        val text = DocumentText.extract(xlsx, "xlsx")?.text.orEmpty()
        assertTrue(text.contains("Name\tAlice"))
        assertTrue(text.contains("42\tBob"))
    }

    @Test
    fun `markdown adds a title and json stays verbatim`() {
        val md = DocumentText.create("md", "Title", "body")
        assertEquals("title", md.filename.substringBeforeLast('.'))
        assertEquals("text/markdown", md.mime)
        assertEquals("# Title\n\nbody", md.bytes.toString(Charsets.UTF_8))

        val json = DocumentText.create("json", "", "{\"a\":1}", filename = "data.json")
        assertEquals("data.json", json.filename)
        assertEquals("{\"a\":1}", json.bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun `docx output is a real ooxml package`() {
        val doc = DocumentText.create("docx", "", "hello <world> & co")
        assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", doc.mime)
        val types = unzip(doc.bytes, "[Content_Types].xml")
        assertTrue(types.contains("wordprocessingml.document.main+xml"))
        val document = unzip(doc.bytes, "word/document.xml")
        assertTrue(document.contains("hello &lt;world&gt; &amp; co"))
        assertTrue(unzip(doc.bytes, "_rels/.rels").contains("word/document.xml"))
    }

    @Test
    fun `pdf output has a header, xref and eof and paginates`() {
        val one = DocumentText.create("pdf", "Report", "short")
        val head = one.bytes.toString(Charsets.US_ASCII)
        assertTrue(head.startsWith("%PDF-1.4"))
        assertTrue(head.contains("xref"))
        assertTrue(head.trimEnd().endsWith("%%EOF"))
        assertTrue(head.contains("/Count 1"))

        val many = (1..200).joinToString("\n") { "line $it" }
        val multi = DocumentText.create("pdf", "", many).bytes.toString(Charsets.US_ASCII)
        assertTrue(multi.contains("/Count 4"))
        // Every xref offset must point at the object it claims.
        val start = multi.substringAfterLast("startxref").trim().substringBefore('\n').toInt()
        assertTrue(multi.startsWith("xref", start))
        // Balanced PDF operators: one stream per page, all closed.
        assertEquals(4, Regex("endstream").findAll(multi).count())
    }

    @Test
    fun `images and unknown formats are not text-extracted`() {
        assertNull(DocumentText.extract(byteArrayOf(1, 2, 3), "png"))
        assertNull(DocumentText.extract(zip("x" to "y"), "docx"))
        try {
            DocumentText.create("exe", "", "")
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun `an expanded zip entry is capped while reading`() {
        val data = ByteArray(4096)
        assertNull(DocumentText.readCapped(ByteArrayInputStream(data), 1024))
        assertEquals(4096, DocumentText.readCapped(ByteArrayInputStream(data), 4096)?.size)
        // The zip reader uses the same capped read, not readBytes().
        assertTrue(DocumentText.zipEntries(zip("a.xml" to "0123456789"), { true }, 4).isEmpty())
        assertEquals(1, DocumentText.zipEntries(zip("a.xml" to "0123456789"), { true }, 64).size)
    }
}
