package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SvgSanitizerTest {

    private val scene = """
        <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100">
          <defs><linearGradient id="g"><stop offset="0" stop-color="#f00"/></linearGradient></defs>
          <g id="cup">
            <path d="M10 10 L90 90" fill="url(#g)"/>
            <animateTransform attributeName="transform" type="rotate" from="0" to="45" dur="2s"/>
          </g>
        </svg>
    """.trimIndent()

    @Test
    fun keepsPresentationMarkup() {
        val clean = SvgSanitizer.sanitize(scene)
        assertTrue(clean.startsWith("<svg"))
        assertTrue(clean.contains("<path"))
        assertTrue(clean.contains("linearGradient"))
        assertTrue(clean.contains("animateTransform"))
        assertTrue(clean.contains("url(#g)"))
        assertFalse(clean.contains("<?xml"))
    }

    @Test
    fun removesScriptsHandlersAndRemoteReferences() {
        val hostile = """
            <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" onload="alert(1)">
              <script>fetch('https://evil.example/x')</script>
              <a xlink:href="https://evil.example"><text>click</text></a>
              <use href="#safe"/>
              <image href="https://evil.example/p.png"/>
              <image href="data:image/png;base64,AAAA"/>
              <foreignObject><div xmlns="http://www.w3.org/1999/xhtml">html</div></foreignObject>
              <style>@import url(https://evil.example/x.css);</style>
              <rect width="5" height="5" style="fill:url(https://evil.example/x)" onclick="steal()"/>
              <circle r="4" style="fill:#0f0"/>
            </svg>
        """.trimIndent()
        val clean = SvgSanitizer.sanitize(hostile)
        assertFalse(clean.contains("script", ignoreCase = true))
        assertFalse(clean.contains("onload", ignoreCase = true))
        assertFalse(clean.contains("onclick", ignoreCase = true))
        assertFalse(clean.contains("foreignObject", ignoreCase = true))
        assertFalse(clean.contains("<style", ignoreCase = true))
        assertFalse(clean.contains("https://evil.example"))
        assertTrue(clean.contains("href=\"#safe\""))
        assertTrue(clean.contains("data:image/png"))
        assertTrue(clean.contains("fill:#0f0"))
        assertTrue(clean.contains("<circle"))
    }

    @Test
    fun extractsTheFirstSvgBlock() {
        val answer = "Here is the drawing:\n```xml\n$scene\n```\nDone."
        val extracted = SvgSanitizer.extract(answer)
        assertTrue(extracted!!.startsWith("<svg"))
        assertTrue(extracted.endsWith("</svg>"))
        assertNull(SvgSanitizer.extract("no markup here"))
    }

    @Test
    fun rejectsMalformedOrNonSvgInput() {
        for (bad in listOf("<svg><path></svg>", "<html><body>hi</body></html>", "not xml")) {
            try {
                SvgSanitizer.sanitize(bad)
                throw AssertionError("must reject: $bad")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message!!.isNotBlank())
            } catch (expected: Exception) {
                // The parser reports malformed XML with its own SAX exception.
                assertTrue(expected.message!!.isNotBlank())
            }
        }
    }
}
