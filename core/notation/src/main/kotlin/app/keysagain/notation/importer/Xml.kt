package app.keysagain.notation.importer

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** Small DOM helpers. javax.xml works on Android and on the JVM, so parsers stay unit-testable. */
internal object Xml {

    /**
     * Parses [xml] without ever touching the network: MusicXML files carry a DOCTYPE that points at
     * musicxml.org, so external DTDs and entities are disabled and resolved to nothing.
     */
    fun parse(xml: String): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        factory.isValidating = false
        factory.isExpandEntityReferences = false
        trySet { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        trySet { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        trySet { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        trySet { factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
        builder.setErrorHandler(null)
        return builder.parse(InputSource(StringReader(stripBom(xml))))
    }

    private inline fun trySet(block: () -> Unit) {
        try { block() } catch (_: Exception) { /* feature unsupported on this platform's parser */ }
    }

    fun stripBom(s: String): String = if (s.isNotEmpty() && s[0] == '﻿') s.substring(1) else s

    fun Element.children(): List<Element> {
        val out = ArrayList<Element>()
        var n: Node? = firstChild
        while (n != null) {
            if (n is Element) out += n
            n = n.nextSibling
        }
        return out
    }

    fun Element.children(name: String): List<Element> = children().filter { it.tagName == name }

    fun Element.child(name: String): Element? {
        var n: Node? = firstChild
        while (n != null) {
            if (n is Element && n.tagName == name) return n
            n = n.nextSibling
        }
        return null
    }

    fun Element.childText(name: String): String? = child(name)?.textContent?.trim()

    fun Element.path(vararg names: String): Element? {
        var e: Element? = this
        for (n in names) e = e?.child(n) ?: return null
        return e
    }

    fun Element.attr(name: String): String? = getAttribute(name).takeIf { hasAttribute(name) }
}
