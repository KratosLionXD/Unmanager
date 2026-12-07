package it.lorenzo.unraidmanager

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import java.io.File
import java.io.StringWriter
import java.net.HttpURLConnection
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/** Una voce di configurazione di un'app del catalogo. */
data class AppField(val attrs: Map<String, String>, val value: String) {
    fun attr(n: String) = attrs[n].orEmpty()
    val type get() = attr("Type").lowercase()
    // "a|b|c" = scelta tra alternative, la prima è quella predefinita
    val options get() = attr("Default").let { if ('|' in it) it.split('|') else emptyList() }
    val initial get() = value.ifEmpty { options.firstOrNull() ?: attr("Default") }
    val advanced get() = attr("Display").startsWith("advanced")
    val required get() = attr("Required") == "true"
    val secret get() = attr("Mask") == "true"
}

data class App(
    val name: String, val author: String, val overview: String, val icon: String,
    val categories: List<String>, val downloads: Long, val official: Boolean,
    val pluginUrl: String, val minVer: String, val maxVer: String, val warning: String,
    val meta: Map<String, String>, val fields: List<AppField>,
) {
    val plugin get() = pluginUrl.isNotEmpty()
    val repository get() = meta["Repository"].orEmpty()
    val key get() = if (plugin) pluginUrl else "$author/$name/$repository"
    fun fits(server: String) = (minVer.isEmpty() || compareVersions(server, minVer) >= 0) && (maxVer.isEmpty() || compareVersions(server, maxVer) <= 0)
}

private fun compareVersions(a: String, b: String): Int {
    val x = a.split('.', '-'); val y = b.split('.', '-')
    for (i in 0 until maxOf(x.size, y.size)) {
        val d = (x.getOrNull(i)?.toIntOrNull() ?: 0) - (y.getOrNull(i)?.toIntOrNull() ?: 0)
        if (d != 0) return d
    }
    return 0
}

/** Il catalogo di Community Applications, lo stesso usato dalla GUI di Unraid. */
object Catalog {
    private val FEEDS = listOf(
        "https://assets.ca.unraid.net/feed/applicationFeed.json",
        "https://raw.githubusercontent.com/Squidly271/AppFeed/master/applicationFeed.json",
    )

    /** Scarica il catalogo (circa 24 MB) al massimo una volta al giorno, salvo richiesta esplicita. */
    fun load(cache: File, force: Boolean): List<App> {
        val file = File(cache, "appfeed.json")
        val old = !file.exists() || System.currentTimeMillis() - file.lastModified() > 86_400_000
        if (force || old) {
            try { download(file) } catch (e: Exception) { if (!file.exists()) throw e }
        }
        return try { parse(file) } catch (e: Exception) { file.delete(); throw e }
    }

    private fun download(file: File) {
        var last: Exception? = null
        for (url in FEEDS) {
            try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 15000; c.readTimeout = 60000
                c.setRequestProperty("User-Agent", "Unmanager")
                if (c.responseCode != 200) error("HTTP ${c.responseCode}")
                val tmp = File(file.path + ".tmp")
                c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                if (!tmp.renameTo(file)) error("rename")
                return
            } catch (e: Exception) { last = e }
        }
        throw last!!
    }

    // Lettura a flusso: si tiene in memoria una voce alla volta, non l'intero file
    private fun parse(file: File): List<App> {
        val apps = ArrayList<App>()
        JsonReader(file.reader()).use { r ->
            r.beginObject()
            while (r.hasNext()) {
                if (r.nextName() == "applist") {
                    r.beginArray()
                    while (r.hasNext()) (value(r) as? JSONObject)?.let { o -> app(o)?.let(apps::add) }
                    r.endArray()
                } else r.skipValue()
            }
            r.endObject()
        }
        // per le immagini ufficiali (nginx, postgres...) i download sono quelli dell'immagine, non dell'app: vanno in coda
        return apps.sortedByDescending { if (it.official) 0 else it.downloads }
    }

    private fun value(r: JsonReader): Any? = when (r.peek()) {
        JsonToken.BEGIN_OBJECT -> JSONObject().also { o -> r.beginObject(); while (r.hasNext()) { val k = r.nextName(); o.put(k, value(r)) }; r.endObject() }
        JsonToken.BEGIN_ARRAY -> JSONArray().also { a -> r.beginArray(); while (r.hasNext()) a.put(value(r)); r.endArray() }
        JsonToken.BOOLEAN -> r.nextBoolean()
        JsonToken.NULL -> { r.nextNull(); null }
        else -> r.nextString()
    }

    private fun text(o: JSONObject, k: String) = (o.opt(k) as? String)?.trim().orEmpty()
    private fun flag(o: JSONObject, k: String) = o.opt(k)?.toString().equals("true", ignoreCase = true)

    private fun app(o: JSONObject): App? {
        // come la GUI: fuori le voci bloccate, abbandonate e i pacchetti lingua
        if (flag(o, "Blacklist") || flag(o, "Deprecated") || o.has("Language")) return null
        val name = text(o, "Name")
        val plugin = text(o, "PluginURL")
        if (name.isEmpty() || (plugin.isEmpty() && text(o, "Repository").isEmpty())) return null
        val configs = when (val c = o.opt("Config")) {
            is JSONArray -> (0 until c.length()).mapNotNull { c.optJSONObject(it) }
            is JSONObject -> listOf(c)
            else -> emptyList()
        }.mapNotNull { e ->
            val a = e.optJSONObject("@attributes") ?: return@mapNotNull null
            AppField(a.keys().asSequence().associateWith { a.optString(it) }, (e.opt("value") as? String).orEmpty())
        }
        val meta = listOf("Repository", "Registry", "Network", "Shell", "Privileged", "Support", "Project", "WebUI", "TemplateURL", "ExtraParams", "PostArgs", "Requires")
            .associateWith { text(o, it) }.toMutableMap()
        if (meta["Network"].isNullOrEmpty()) meta["Network"] = o.optJSONObject("Networking")?.optString("Mode").orEmpty().ifEmpty { "bridge" }
        val cats = o.optJSONArray("CategoryList")?.let { a -> (0 until a.length()).map { a.optString(it).substringBefore('-') } }.orEmpty()
        val overview = text(o, "Overview").replace("[br]", "\n").replace(Regex("\\[/?[a-zA-Z]+[^\\]]*]|<[^>]*>"), "").trim()
        return App(
            name, text(o, "PluginAuthor").ifEmpty { text(o, "Repo") }, overview, text(o, "Icon"),
            cats.filter { it.isNotEmpty() }.distinct(), o.optString("downloads").toLongOrNull() ?: 0, flag(o, "Official"),
            plugin, text(o, "MinVer"), text(o, "MaxVer"),
            listOf(text(o, "ModeratorComment"), text(o, "CAComment")).filter { it.isNotEmpty() }.joinToString("\n"),
            meta, configs,
        )
    }

    /** Nome valido per un container Docker. */
    fun containerName(s: String) = s.replace(Regex("[^a-zA-Z0-9_.-]"), "").trimStart('.', '-', '_')

    /** Template my-NOME.xml nel formato di Unraid, con i valori scelti dall'utente. */
    fun template(app: App, name: String, values: List<String>): String {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
        val root = doc.createElement("Container").apply { setAttribute("version", "2") }
        doc.appendChild(root)
        fun add(tag: String, text: String): Element = doc.createElement(tag).also { it.textContent = text; root.appendChild(it) }
        add("Name", name)
        app.meta.forEach { (k, v) -> add(k, if (k == "Privileged") v.ifEmpty { "false" } else v) }
        add("Overview", app.overview)
        add("Icon", app.icon)
        add("DateInstalled", (System.currentTimeMillis() / 1000).toString())
        app.fields.forEachIndexed { i, f ->
            val e = add("Config", values[i])
            f.attrs.forEach { (k, v) -> e.setAttribute(k, v) }
        }
        val out = StringWriter()
        TransformerFactory.newInstance().newTransformer().apply { setOutputProperty(OutputKeys.INDENT, "yes") }.transform(DOMSource(doc), StreamResult(out))
        return out.toString()
    }
}
