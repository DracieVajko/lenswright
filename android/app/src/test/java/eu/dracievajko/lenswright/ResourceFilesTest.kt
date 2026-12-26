package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.pow

/** Every language must stay complete, and every colour pair readable. */
class ResourceFilesTest {
    private fun values(file: String, tag: String): Map<String, String> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$file")).getElementsByTagName(tag)
        return (0 until nodes.length).associate { i ->
            val e = nodes.item(i) as org.w3c.dom.Element
            e.getAttribute("name") + (if (e.getAttribute("translatable") == "false") "!" else "") to e.textContent
        }
    }

    @Test fun everyLanguageIsComplete() {
        val en = values("values/strings.xml", "string").filterKeys { !it.endsWith("!") }
        val argument = Regex("%(\\d+\\$)?[ds]")
        fun arguments(text: String) = argument.findAll(text).map { it.value }.sorted().toList()
        for (code in Appearance.languages - "" - "en") {
            val other = values("values-$code/strings.xml", "string")
            assertEquals(code, en.keys, other.keys)
            assertEquals(code, other["app_language"])
            for ((key, text) in en) {
                assertTrue("$code $key", other.getValue(key).isNotBlank())
                assertEquals("$code $key", arguments(text), arguments(other.getValue(key)))
            }
        }
    }

    @Test fun everyTranslationIsOffered() {
        val folders = File("src/main/res").list().orEmpty().filter { File("src/main/res/$it/strings.xml").exists() }
            .map { it.removePrefix("values").removePrefix("-").ifEmpty { "en" } }.toSet()
        assertEquals(folders, (Appearance.languages - "").toSet())
        val config = File("src/main/res/xml/locales_config.xml").readText()
        assertEquals(folders, Regex("android:name=\"(\\w+)\"").findAll(config).map { it.groupValues[1] }.toSet())
    }

    /** freezesText restores the saved words, so a text from resources would keep the old language. */
    @Test fun savedTextsDoNotKeepTheOldLanguage() {
        for (file in File("src/main/res/layout").listFiles().orEmpty()) {
            val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("*")
            for (i in 0 until nodes.length) {
                val e = nodes.item(i) as org.w3c.dom.Element
                if (e.getAttribute("android:freezesText") == "true")
                    assertTrue("${file.name} ${e.getAttribute("android:id")}: use android:hint",
                        !e.getAttribute("android:text").startsWith("@string/"))
            }
        }
    }

    private fun luminance(hex: String): Double {
        fun channel(at: Int): Double {
            val v = hex.substring(at, at + 2).toInt(16) / 255.0
            return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(1) + 0.7152 * channel(3) + 0.0722 * channel(5)
    }

    private fun contrast(a: String, b: String): Double {
        val (dark, light) = listOf(luminance(a), luminance(b)).sorted()
        return (light + 0.05) / (dark + 0.05)
    }

    @Test fun coloursAreReadable() {
        for (file in listOf("values/colors.xml", "values-night/colors.xml")) {
            val c = values("values/colors.xml", "color") + values(file, "color")
            fun check(text: String, back: String, least: Double) {
                val value = contrast(c.getValue("lenswright_$text"), c.getValue("lenswright_$back"))
                assertTrue("$file: $text on $back is ${"%.2f".format(value)}", value >= least)
            }
            for (back in listOf("bg", "panel", "panel2"))
                for (text in listOf("text", "muted", "accent_ink", "red_ink")) check(text, back, 4.5)
            check("accent_on", "accent", 4.5)
            check("accent_ink", "accent_soft", 4.5)
            check("accent_on", "red", 4.5)
            for (back in listOf("bg", "panel")) check("field_border", back, 3.0)
        }
    }
}
