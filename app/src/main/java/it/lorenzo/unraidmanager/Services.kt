package it.lorenzo.unraidmanager

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

enum class ServiceType(val title: String, val port: Int, val match: String) {
    Jellyfin("Jellyfin", 8096, "jellyfin"),
    Qbittorrent("qBittorrent", 8080, "qbittorrent"),
    Transmission("Transmission", 9091, "transmission"),
    Syncthing("Syncthing", 8384, "syncthing"),
}

/**
 * Un servizio mostrato nella scheda Server. In [url] "localhost" significa "il server":
 * le richieste passano dentro la connessione SSH. [ready] = si può interrogare.
 */
data class Service(
    val id: String, val type: ServiceType, val name: String, val url: String,
    val user: String = "", val secret: String = "", val ready: Boolean = false,
) {
    val key get() = "svc:$id"

    fun json(): JSONObject = JSONObject().put("id", id).put("type", type.name).put("name", name).put("url", url)
        .put("user", user).put("secret", secret).put("ready", ready)

    companion object {
        fun list(text: String): List<Service> = runCatching {
            val a = JSONArray(text)
            (0 until a.length()).mapNotNull { i ->
                val o = a.getJSONObject(i)
                val type = ServiceType.entries.firstOrNull { it.name == o.optString("type") } ?: return@mapNotNull null
                Service(o.getString("id"), type, o.optString("name"), o.optString("url"), o.optString("user"), o.optString("secret"), o.optBoolean("ready"))
            }
        }.getOrDefault(emptyList())
    }
}

data class ServiceRow(val title: String, val detail: String, val progress: Int? = null)
data class ServiceData(val summary: List<String>, val rows: List<ServiceRow> = emptyList())
/** [locked] = accesso rifiutato: non si riprova da soli, alcuni servizi bloccano l'IP dopo troppi tentativi. */
data class ServiceState(val data: ServiceData? = null, val error: String? = null, val locked: Boolean = false)

class AuthException(message: String) : Exception(message)

fun speed(bytes: Long) = when {
    bytes >= 1_048_576 -> "%.1f MB/s".format(bytes / 1048576.0)
    bytes >= 1024 -> "${bytes / 1024} KB/s"
    else -> "$bytes B/s"
}

private fun amount(bytes: Long) = when {
    bytes >= 1_073_741_824 -> "%.1f GB".format(bytes / 1073741824.0)
    bytes >= 1_048_576 -> "${bytes / 1_048_576} MB"
    else -> "${bytes / 1024} KB"
}

private fun duration(sec: Long): String = when {
    sec >= 86400 -> "${sec / 86400} ${tr("g", "d")} ${sec % 86400 / 3600} h"
    sec >= 3600 -> "${sec / 3600} h ${sec % 3600 / 60} min"
    sec >= 60 -> "${sec / 60} min"
    else -> "$sec s"
}

// ---------- Riconoscimento automatico dai container del server ----------
object ServiceDetector {
    private fun inspect(ssh: UnraidClient, names: String): List<JSONObject> {
        val a = runCatching { JSONArray(ssh.exec("docker inspect $names 2>/dev/null").trim()) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }
    }

    private fun env(c: JSONObject): Map<String, String> {
        val a = c.optJSONObject("Config")?.optJSONArray("Env") ?: return emptyMap()
        return (0 until a.length()).associate { a.getString(it).substringBefore('=') to a.getString(it).substringAfter('=', "") }
    }

    private fun typeOf(name: String, image: String): ServiceType? {
        val repo = image.substringAfterLast('/').substringBefore(':').lowercase()
        return ServiceType.entries.firstOrNull { it.match in repo } ?: ServiceType.entries.firstOrNull { it.match == name.lowercase() }
    }

    /** Indirizzo visto dal server: rete host, porta pubblicata, IP proprio del container o rete di un altro container. */
    private fun address(ssh: UnraidClient, c: JSONObject, port: Int): String {
        val mode = c.optJSONObject("HostConfig")?.optString("NetworkMode").orEmpty()
        // es. torrent che passa da un container VPN: porte e IP sono quelli del container "padre"
        val net = if (mode.startsWith("container:")) inspect(ssh, q(mode.removePrefix("container:"))).firstOrNull() ?: c else c
        val netMode = net.optJSONObject("HostConfig")?.optString("NetworkMode").orEmpty()
        if (netMode == "host") return "localhost:$port"
        val published = net.optJSONObject("HostConfig")?.optJSONObject("PortBindings")?.optJSONArray("$port/tcp")?.optJSONObject(0)?.optString("HostPort")
        if (!published.isNullOrEmpty()) return "localhost:$published"
        val networks = net.optJSONObject("NetworkSettings")?.optJSONObject("Networks")
        val ip = networks?.keys()?.asSequence()?.mapNotNull { networks.optJSONObject(it)?.optString("IPAddress")?.ifEmpty { null } }?.firstOrNull()
        return "${ip ?: "localhost"}:$port"
    }

    // Syncthing tiene la sua chiave in config.xml, nella cartella di configurazione del container
    private fun syncthingConfig(ssh: UnraidClient, c: JSONObject): Pair<String, Boolean> {
        val mounts = c.optJSONArray("Mounts") ?: return "" to false
        val files = (0 until mounts.length()).map { mounts.getJSONObject(it) }
            .filter { it.optString("Destination").trimEnd('/') in setOf("/config", "/var/syncthing") }
            .flatMap { listOf(it.optString("Source") + "/config.xml", it.optString("Source") + "/config/config.xml") }
        if (files.isEmpty()) return "" to false
        val out = ssh.exec("grep -hE '<apikey>|<gui ' -- ${files.joinToString(" ") { q(it) }} 2>/dev/null")
        return (Regex("<apikey>([^<]+)</apikey>").find(out)?.groupValues?.get(1).orEmpty()) to ("tls=\"true\"" in out)
    }

    /** I servizi riconosciuti tra i container, saltando quelli in [known]. */
    fun detect(ssh: UnraidClient, known: Set<String>): List<Service> {
        val listed = ssh.exec("docker ps -a --format '{{.Names}}|{{.Image}}' 2>/dev/null").lines().mapNotNull {
            val name = it.substringBefore('|').trim()
            val type = typeOf(name, it.substringAfter('|', "")) ?: return@mapNotNull null
            if (name.isEmpty() || name in known) null else name to type
        }
        if (listed.isEmpty()) return emptyList()
        val details = inspect(ssh, listed.joinToString(" ") { q(it.first) }).associateBy { it.optString("Name").removePrefix("/") }
        return listed.mapNotNull { (name, type) ->
            val c = details[name] ?: return@mapNotNull null
            val vars = env(c)
            val label = c.optJSONObject("Config")?.optJSONObject("Labels")?.optString("net.unraid.docker.webui").orEmpty()
            val port = Regex("\\[PORT:(\\d+)]").find(label)?.groupValues?.get(1)?.toIntOrNull()
                ?: vars["WEBUI_PORT"]?.takeIf { type == ServiceType.Qbittorrent }?.toIntOrNull() ?: type.port
            var scheme = "http"
            var user = ""
            var secret = ""
            var ready = false
            when (type) {
                ServiceType.Syncthing -> {
                    val (apiKey, tls) = syncthingConfig(ssh, c)
                    secret = apiKey; ready = apiKey.isNotEmpty()
                    if (tls) scheme = "https"
                }
                // le immagini linuxserver passano l'accesso come variabili; senza, di solito non c'è password
                ServiceType.Transmission -> { user = vars["USER"].orEmpty(); secret = vars["PASS"].orEmpty(); ready = true }
                else -> {}
            }
            Service(name, type, type.title, "$scheme://${address(ssh, c, port)}", user, secret, ready)
        }
    }
}

// ---------- Lettura dei dati ----------
class ServiceClient(private val ssh: UnraidClient, private val serverHost: String) {
    private val cookies = ConcurrentHashMap<String, String>()
    private val sessions = ConcurrentHashMap<String, String>()

    private class Reply(val code: Int, val text: String, val header: (String) -> String?)

    fun forget(id: String) { cookies.remove(id); sessions.remove(id) }

    private fun send(url: URL, hostHeader: String, headers: Map<String, String>, body: String?, trustAny: Boolean): Reply {
        val c = url.openConnection() as HttpURLConnection
        // dentro il tunnel il certificato (spesso autofirmato) non può corrispondere a 127.0.0.1: protegge SSH
        if (trustAny && c is HttpsURLConnection) {
            val trust = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            c.sslSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }.socketFactory
            c.setHostnameVerifier { _, _ -> true }
        }
        c.connectTimeout = 8000; c.readTimeout = 10000
        c.setRequestProperty("Host", hostHeader)
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) {
            c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        try {
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return Reply(code, text) { name -> c.getHeaderField(name) }
        } finally { c.disconnect() }
    }

    private fun request(s: Service, path: String, headers: Map<String, String> = emptyMap(), body: String? = null): Reply {
        val u = URL(s.url.trimEnd('/') + path)
        val port = if (u.port > 0) u.port else u.defaultPort
        val host = "${u.host}:$port"
        return try {
            val local = ssh.forward(u.host, port)
            send(URL(u.protocol, "127.0.0.1", local, u.file), host, headers, body, trustAny = true)
        } catch (e: Exception) {
            // il server non permette il tunnel: si prova ad andare diretti dal telefono
            val target = if (u.host == "localhost" || u.host == "127.0.0.1") serverHost else u.host
            try {
                send(URL(u.protocol, target, port, u.file), host.replace(u.host, target), headers, body, trustAny = false)
            } catch (_: IOException) {
                throw IOException(tr("Non raggiungibile: ", "Unreachable: ") + (e.message ?: e.toString()))
            }
        }
    }

    private fun check(r: Reply): String {
        if (r.code == 401 || r.code == 403) throw AuthException(tr("Accesso rifiutato: controlla chiave o password.", "Access denied: check the key or password."))
        if (r.code !in 200..299) error("HTTP ${r.code}")
        return r.text
    }

    fun read(s: Service): ServiceData = when (s.type) {
        ServiceType.Jellyfin -> jellyfin(s)
        ServiceType.Qbittorrent -> qbittorrent(s)
        ServiceType.Transmission -> transmission(s)
        ServiceType.Syncthing -> syncthing(s)
    }

    private fun objects(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }
    // optString su un valore JSON null restituisce "null"
    private fun JSONObject.text(k: String) = if (isNull(k)) "" else optString(k)

    private fun jellyfin(s: Service): ServiceData {
        val auth = "MediaBrowser Token=\"${s.secret}\", Client=\"Unmanager\", Device=\"Android\", DeviceId=\"unmanager\", Version=\"1\""
        val playing = objects(JSONArray(check(request(s, "/Sessions", mapOf("Authorization" to auth))))).filter { it.optJSONObject("NowPlayingItem") != null }
        val rows = playing.map { p ->
            val item = p.getJSONObject("NowPlayingItem")
            val state = p.optJSONObject("PlayState") ?: JSONObject()
            val series = item.text("SeriesName")
            val episode = if (series.isEmpty() || !item.has("IndexNumber")) "" else "S%02dE%02d ".format(item.optInt("ParentIndexNumber"), item.optInt("IndexNumber"))
            val title = if (series.isEmpty()) item.text("Name") else "$series · $episode${item.text("Name")}"
            val length = item.optLong("RunTimeTicks")
            val how = when (state.text("PlayMethod")) {
                "Transcode" -> tr("transcodifica", "transcoding")
                "DirectPlay", "DirectStream" -> tr("diretto", "direct")
                else -> null
            }
            val who = listOf(p.text("UserName"), listOf(p.text("Client"), p.text("DeviceName")).filter { it.isNotEmpty() }.joinToString(" / "),
                if (state.optBoolean("IsPaused")) tr("in pausa", "paused") else "", how.orEmpty())
            ServiceRow(title, who.filter { it.isNotEmpty() }.joinToString(" · "),
                if (length > 0) (state.optLong("PositionTicks") * 100 / length).toInt().coerceIn(0, 100) else null)
        }
        val head = if (rows.isEmpty()) tr("Nessuno sta guardando", "Nobody is watching") else tr("In riproduzione: ${rows.size}", "Playing: ${rows.size}")
        return ServiceData(listOf(head), rows)
    }

    private data class Torrent(val name: String, val done: Double, val down: Long, val eta: Long, val stopped: Boolean)

    private fun torrents(down: Long, up: Long, all: List<Torrent>): ServiceData {
        val open = all.filter { it.done < 1.0 }.sortedByDescending { it.down }
        val rows = open.take(5).map { t ->
            val pct = (t.done * 100).toInt()
            val state = if (t.stopped) tr("in pausa", "paused") else "↓ ${speed(t.down)}"
            // 8640000 è il valore che qBittorrent usa per "infinito"
            val eta = if (!t.stopped && t.eta in 1 until 8640000) " · ${duration(t.eta)}" else ""
            ServiceRow(t.name, "$pct% · $state$eta", pct)
        }
        val more = if (open.size > rows.size) listOf(tr("Altri ${open.size - rows.size} non mostrati", "${open.size - rows.size} more not shown")) else emptyList()
        return ServiceData(
            listOf("↓ ${speed(down)}    ↑ ${speed(up)}", tr("Da scaricare: ${open.size}, completati: ${all.size - open.size}", "Downloading: ${open.size}, completed: ${all.size - open.size}")) + more,
            rows,
        )
    }

    private fun qbitLogin(s: Service, origin: Map<String, String>) {
        val form = "username=" + URLEncoder.encode(s.user, "UTF-8") + "&password=" + URLEncoder.encode(s.secret, "UTF-8")
        val r = request(s, "/api/v2/auth/login", origin + ("Content-Type" to "application/x-www-form-urlencoded"), form)
        // fino alla 5.1 anche la password sbagliata risponde 200: conta solo se arriva il cookie
        val cookie = r.header("Set-Cookie")?.substringBefore(';')
        if (r.code !in 200..299 || cookie.isNullOrEmpty()) {
            throw AuthException(
                if (r.code == 403) tr("qBittorrent ha bloccato i tentativi: aspetta o riavvialo, poi controlla la password.", "qBittorrent banned this address: wait or restart it, then check the password.")
                else tr("Utente o password errati.", "Wrong user name or password."),
            )
        }
        cookies[s.id] = cookie
    }

    private fun qbittorrent(s: Service): ServiceData {
        val u = URL(s.url)
        val origin = mapOf("Referer" to "${u.protocol}://${u.host}:${if (u.port > 0) u.port else u.defaultPort}")
        val login = s.secret.isNotEmpty()
        if (login && cookies[s.id] == null) qbitLogin(s, origin)
        fun get(path: String): String {
            fun once() = request(s, path, origin + (cookies[s.id]?.let { mapOf("Cookie" to it) } ?: emptyMap()))
            var r = once()
            if (r.code == 403 && login) { cookies.remove(s.id); qbitLogin(s, origin); r = once() } // sessione scaduta
            return check(r)
        }
        val info = JSONObject(get("/api/v2/transfer/info"))
        val all = objects(JSONArray(get("/api/v2/torrents/info"))).map {
            val state = it.text("state")
            Torrent(it.text("name"), it.optDouble("progress", 0.0), it.optLong("dlspeed"), it.optLong("eta"), state.startsWith("paused") || state.startsWith("stopped"))
        }
        return torrents(info.optLong("dl_info_speed"), info.optLong("up_info_speed"), all)
    }

    private fun transmission(s: Service): ServiceData {
        fun call(body: String): JSONObject {
            val headers = HashMap<String, String>()
            headers["Content-Type"] = "application/json"
            if (s.user.isNotEmpty() || s.secret.isNotEmpty()) {
                headers["Authorization"] = "Basic " + java.util.Base64.getEncoder().encodeToString("${s.user}:${s.secret}".toByteArray())
            }
            fun once() = request(s, "/transmission/rpc", headers + (sessions[s.id]?.let { mapOf("X-Transmission-Session-Id" to it) } ?: emptyMap()), body)
            var r = once()
            if (r.code == 409) { r.header("X-Transmission-Session-Id")?.let { sessions[s.id] = it }; r = once() }
            return JSONObject(check(r)).getJSONObject("arguments")
        }
        val stats = call("{\"method\":\"session-stats\"}")
        val list = call("{\"method\":\"torrent-get\",\"arguments\":{\"fields\":[\"name\",\"percentDone\",\"rateDownload\",\"eta\",\"status\"]}}")
        val all = objects(list.getJSONArray("torrents")).map {
            Torrent(it.text("name"), it.optDouble("percentDone", 0.0), it.optLong("rateDownload"), it.optLong("eta"), it.optInt("status") == 0)
        }
        return torrents(stats.optLong("downloadSpeed"), stats.optLong("uploadSpeed"), all)
    }

    private fun syncthing(s: Service): ServiceData {
        fun get(path: String) = check(request(s, path, mapOf("X-API-Key" to s.secret)))
        val me = JSONObject(get("/rest/system/status")).text("myID")
        val connections = JSONObject(get("/rest/system/connections")).optJSONObject("connections") ?: JSONObject()
        val devices = objects(JSONArray(get("/rest/config/devices"))).filter { it.text("deviceID") != me }
        val completion = JSONObject(get("/rest/db/completion"))
        var online = 0
        val rows = devices.map { d ->
            val id = d.text("deviceID")
            val c = connections.optJSONObject(id)
            val connected = c?.optBoolean("connected") == true
            if (connected) online++
            val state = if (c?.optBoolean("paused") == true) tr("in pausa", "paused") else if (connected) tr("collegato", "connected") else tr("non collegato", "disconnected")
            ServiceRow(d.text("name").ifEmpty { id.take(7) }, state)
        }
        val need = completion.optLong("needBytes")
        val done = completion.optDouble("completion", 100.0).toInt()
        return ServiceData(
            listOf(
                tr("Sincronizzato al $done%", "$done% in sync") + if (need > 0) tr(" (mancano ${amount(need)})", " (${amount(need)} left)") else "",
                tr("Dispositivi collegati: $online di ${devices.size}", "Connected devices: $online of ${devices.size}"),
            ),
            rows,
        )
    }
}
