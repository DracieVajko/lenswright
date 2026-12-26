package eu.dracievajko.lenswright

import java.io.ByteArrayInputStream
import java.io.StringWriter
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * Pulls an SVG document out of model output and makes it safe to save and
 * open.
 *
 * Model-written SVG is untrusted: it may contain scripts, event handlers,
 * external references or CSS that phones home when the file is opened in a
 * browser. Only presentation markup is kept; anything executable or remote is
 * removed, and the result must still be well-formed SVG.
 */
object SvgSanitizer {
    const val MAX_CHARS = 4 * 1024 * 1024

    private val BLOCK = Regex("<svg\\b.*?</svg\\s*>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    /** Elements that can execute code, load remote content or embed documents. */
    private val BANNED_ELEMENTS = setOf(
        "script", "foreignobject", "iframe", "object", "embed", "audio", "video",
        "canvas", "style", "link", "meta", "base",
    )

    /** Find the first complete SVG document in [text], or null. */
    fun extract(text: String): String? = BLOCK.find(text)?.value

    /**
     * Parse [svg], drop everything executable or remote and serialize it back.
     * Throws [IllegalArgumentException] when it is not a well-formed SVG.
     */
    fun sanitize(svg: String): String {
        require(svg.length <= MAX_CHARS) { "SVG is larger than ${MAX_CHARS / 1024} KB" }
        // Checked in the text because Android's XML parser cannot be told to refuse a DTD.
        require(!DTD.containsMatchIn(svg)) { "SVG with a DOCTYPE or ENTITY is not accepted" }
        val document = parse(svg)
        val root = document.documentElement
            ?: throw IllegalArgumentException("SVG has no root element")
        require(root.tagName.equals("svg", ignoreCase = true) ||
            root.localName.equals("svg", ignoreCase = true)) {
            "root element is <${root.tagName}>, not <svg>"
        }
        scrub(root)
        val writer = StringWriter()
        val transformer = TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
            setOutputProperty(OutputKeys.INDENT, "no")
            setOutputProperty(OutputKeys.METHOD, "xml")
        }
        transformer.transform(DOMSource(document), StreamResult(writer))
        return writer.toString().trim()
    }

    private fun parse(svg: String): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            // Desktop parsers understand these; Android's throws on every one of
            // them (which used to make saving any SVG fail on a phone).
            for ((feature, on) in listOf(
                "http://apache.org/xml/features/disallow-doctype-decl" to true,
                "http://xml.org/sax/features/external-general-entities" to false,
                "http://xml.org/sax/features/external-parameter-entities" to false,
            )) runCatching { setFeature(feature, on) }
            for (attribute in listOf("accessExternalDTD", "accessExternalSchema")) {
                runCatching { setAttribute("http://javax.xml.XMLConstants/property/$attribute", "") }
            }
        }
        return factory.newDocumentBuilder()
            .parse(ByteArrayInputStream(svg.toByteArray(Charsets.UTF_8)))
    }

    /** Fragments of the same file and embedded bitmaps; an embedded SVG could carry scripts again. */
    private fun isSafeReference(value: String): Boolean {
        val v = value.trim().lowercase()
        return v.startsWith("#") || SAFE_IMAGES.any { v.startsWith("data:image/$it;base64,") }
    }

    /** `fill="url(https://…)"` loads a remote file just like CSS does; `url(#id)` is local. */
    private fun hasRemoteUrl(value: String): Boolean =
        URL_REFERENCE.findAll(value).any { !it.groupValues[1].startsWith("#") }

    /** `<set attributeName="href" to="javascript:…">` would put back what [scrub] removed. */
    private fun animatesReference(element: Element): Boolean {
        val target = element.getAttribute("attributeName").substringAfter(':').lowercase()
        return target == "href" || target.startsWith("on")
    }

    private val DTD = Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE)
    private val SAFE_IMAGES = listOf("png", "jpeg", "jpg", "webp", "gif")
    private val URL_REFERENCE = Regex("url\\(\\s*['\"]?\\s*([^)]*)", RegexOption.IGNORE_CASE)

    private fun scrub(element: Element) {
        val attributes = element.attributes
        val remove = ArrayList<String>()
        for (i in 0 until attributes.length) {
            val attr = attributes.item(i)
            val name = (attr.localName ?: attr.nodeName).lowercase()
            val value = attr.nodeValue.orEmpty()
            val unsafe = name.startsWith("on") ||
                (name == "href" && !isSafeReference(value)) ||
                hasRemoteUrl(value) ||
                (name == "style" && (value.contains("expression", true) || value.contains("@import", true)))
            if (unsafe) remove.add(attr.nodeName)
        }
        for (name in remove) element.removeAttribute(name)

        val children = ArrayList<Node>()
        for (i in 0 until element.childNodes.length) children.add(element.childNodes.item(i))
        for (child in children) {
            when (child.nodeType) {
                Node.ELEMENT_NODE -> {
                    val childElement = child as Element
                    val tag = (childElement.localName ?: childElement.tagName).lowercase()
                    if (tag in BANNED_ELEMENTS || animatesReference(childElement)) element.removeChild(child) else scrub(childElement)
                }
                Node.COMMENT_NODE, Node.PROCESSING_INSTRUCTION_NODE -> element.removeChild(child)
                else -> {}
            }
        }
    }
}
