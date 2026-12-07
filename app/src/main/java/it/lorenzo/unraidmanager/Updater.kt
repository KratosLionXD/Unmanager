package it.lorenzo.unraidmanager

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Update(val version: String, val url: String)

/** Aggiornamenti di Unmanager (l'app), presi dall'ultima release pubblicata su GitHub. */
object Updater {
    private const val LATEST = "https://api.github.com/repos/KratosLionXD/Unmanager/releases/latest"

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        setRequestProperty("User-Agent", "Unmanager")
        connectTimeout = 10000
        readTimeout = 30000
        if (responseCode != 200) error("GitHub HTTP $responseCode")
    }

    fun latest(): Update? {
        val j = JSONObject(open(LATEST).inputStream.bufferedReader().use { it.readText() })
        val assets = j.getJSONArray("assets")
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.getString("name").endsWith(".apk") }
            ?: return null
        return Update(j.getString("tag_name").removePrefix("v"), apk.getString("browser_download_url"))
    }

    /** true se la versione a è più recente di b (confronto numero per numero). */
    fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    fun download(url: String, out: File) {
        open(url).inputStream.use { input -> out.outputStream().use { input.copyTo(it) } }
    }
}
