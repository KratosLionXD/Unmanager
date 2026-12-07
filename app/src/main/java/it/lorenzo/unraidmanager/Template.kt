package it.lorenzo.unraidmanager

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.StringWriter
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/** Una voce modificabile del template Unraid (porta, cartella, variabile...). */
data class Field(
    val index: Int, val name: String, val type: String, val target: String, val mode: String,
    val default: String, val value: String, val description: String, val secret: Boolean,
)

data class Template(val path: String, val container: String, val xml: String, val fields: List<Field>, val extraNetworks: Boolean)

/** Lettura e modifica del file my-NOME.xml: si cambia solo il testo delle voci toccate, il resto del file resta com'è. */
object TemplateXml {
    private fun parse(xml: String): Document =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray()))

    private fun configs(doc: Document): List<Element> {
        val n = doc.getElementsByTagName("Config")
        return (0 until n.length).map { n.item(it) as Element }
    }

    // Unraid salva i valori codificati due volte e li decodifica due volte: qui il secondo passaggio
    private fun decode(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    fun read(path: String, container: String, xml: String): Template {
        val doc = parse(xml)
        val fields = configs(doc).mapIndexed { i, e ->
            fun a(n: String) = decode(e.getAttribute(n))
            Field(i, a("Name"), a("Type"), a("Target"), a("Mode"), a("Default"), decode(e.textContent), a("Description"), a("Mask") == "true")
        }.filter { it.type.lowercase() in setOf("port", "path", "variable", "label", "device") }
        val extra = doc.getElementsByTagName("ExtraNetworks").item(0)?.textContent?.isNotBlank() == true
        return Template(path, container, xml, fields, extra)
    }

    fun write(xml: String, changes: Map<Int, String>): String {
        val doc = parse(xml)
        val all = configs(doc)
        changes.forEach { (i, v) -> all[i].textContent = v }
        val out = StringWriter()
        TransformerFactory.newInstance().newTransformer().transform(DOMSource(doc), StreamResult(out))
        return out.toString()
    }
}
