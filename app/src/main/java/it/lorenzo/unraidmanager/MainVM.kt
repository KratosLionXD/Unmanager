package it.lorenzo.unraidmanager

import android.app.Application
import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/** Lingua corrente: tr("italiano", "english"). */
object L { var lang by mutableStateOf("it") }
fun tr(it: String, en: String) = if (L.lang == "en") en else it

data class Listing(val path: String, val files: List<RemoteFile>)
data class Pick(val file: RemoteFile, val copy: Boolean, val path: String, val dirs: List<RemoteFile>)
data class ExternalOpen(val uri: Uri, val mime: String)

class MainVM(app: Application) : AndroidViewModel(app) {
    private var client: UnraidClient? = null
    private var stream: StreamServer? = null
    private val settings = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var theme by mutableStateOf(settings.getString("theme", "system") ?: "system")
    var autoLogin by mutableStateOf(settings.getBoolean("autologin", false))
    var saved by mutableStateOf(loadServer())
    var hiddenTabs by mutableStateOf(settings.getStringSet("hidden_tabs", emptySet())!!.toSet())
    var autoUpdate by mutableStateOf(settings.getBoolean("autoupdate", false))
    var update by mutableStateOf<Update?>(null)
    var downloading by mutableStateOf(false)
    val version: String = app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "0"
    var connected by mutableStateOf(false)
    var connecting by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)

    var info by mutableStateOf<SysInfo?>(null)
    var containers by mutableStateOf<List<Container>>(emptyList())
    var vms by mutableStateOf<List<Vm>>(emptyList())
    var plugins by mutableStateOf<List<Plugin>>(emptyList())
    var apps by mutableStateOf<List<App>>(emptyList())
    var appDetail by mutableStateOf<App?>(null)
    var listing by mutableStateOf(Listing("/mnt", emptyList()))
    val path get() = listing.path
    val files get() = listing.files
    var wantPath by mutableStateOf<String?>(null) // cartella da aprire passando alla scheda File (tocco su un disco)
    var logTitle by mutableStateOf<String?>(null)
    var logText by mutableStateOf("")
    var working by mutableStateOf<String?>(null) // container che si sta aggiornando o ricreando
    var editing by mutableStateOf<Template?>(null)
    var progressTitle by mutableStateOf<String?>(null) // finestra con l'avanzamento dell'aggiornamento
    var progressText by mutableStateOf("")
    var progressOpen by mutableStateOf(false)
    val term = mutableStateListOf<String>()

    var viewImage by mutableStateOf<File?>(null)
    var viewText by mutableStateOf<Pair<String, String>?>(null)
    var external by mutableStateOf<ExternalOpen?>(null)
    var pick by mutableStateOf<Pick?>(null)

    init {
        L.lang = settings.getString("lang", null) ?: if (java.util.Locale.getDefault().language == "it") "it" else "en"
        File(app.cacheDir, "open").deleteRecursively()
        if (autoLogin && saved.host.isNotBlank()) connect(saved)
        if (autoUpdate) checkUpdate(manual = false)
    }

    fun setLang(l: String) { L.lang = l; settings.edit().putString("lang", l).apply() }
    fun changeTheme(t: String) { theme = t; settings.edit().putString("theme", t).apply() }
    fun changeAutoLogin(b: Boolean) { autoLogin = b; settings.edit().putBoolean("autologin", b).apply() }

    fun showTab(name: String, show: Boolean) {
        hiddenTabs = if (show) hiddenTabs - name else hiddenTabs + name
        settings.edit().putStringSet("hidden_tabs", hiddenTabs).apply()
    }

    private fun prefs() = runCatching {
        val ctx = getApplication<Application>()
        val key = MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            ctx, "server", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrElse { getApplication<Application>().getSharedPreferences("server_plain", Context.MODE_PRIVATE) }

    private fun loadServer(): Server {
        val p = prefs()
        return Server(
            p.getString("host", "") ?: "", p.getInt("port", 22), p.getString("user", "root") ?: "root",
            p.getString("password", "") ?: "", p.getString("key", "") ?: "",
        )
    }

    private fun io(busy: Boolean = true, block: suspend () -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        if (busy) loading = true
        try { block() } catch (e: Exception) { message = e.message ?: e.toString() }
        if (busy) loading = false
    }

    private fun c() = client ?: error("Non connesso")

    fun connect(s: Server) {
        viewModelScope.launch(Dispatchers.IO) {
            connecting = true
            try {
                val cl = UnraidClient(s)
                cl.connect()
                client = cl; stream = StreamServer(cl)
                prefs().edit().putString("host", s.host).putInt("port", s.port).putString("user", s.user)
                    .putString("password", s.password).putString("key", s.key).apply()
                saved = s
                connected = true
                refreshInfo(); refreshFiles("/mnt")
            } catch (e: Exception) {
                message = tr("Connessione fallita: ", "Connection failed: ") + e.message
            }
            connecting = false
        }
    }

    fun disconnect() {
        stream?.stop(); stream = null
        client?.close(); client = null; connected = false
        info = null; containers = emptyList(); vms = emptyList(); plugins = emptyList(); progressOpen = false; listing = Listing("/mnt", emptyList()); term.clear()
    }

    /** Esci e dimentica password e chiave salvate. */
    fun logout() {
        disconnect()
        prefs().edit().remove("password").remove("key").apply()
        saved = saved.copy(password = "", key = "")
        changeAutoLogin(false)
    }

    fun refreshInfo() = io { info = c().sysInfo() }
    fun refreshVms() = io { vms = c().vms() }
    fun refreshDocker() {
        io { containers = c().containers() }.invokeOnCompletion { loadStats() }
    }

    // ---------- Apps (Community Applications) ----------
    fun loadApps(force: Boolean = false) {
        // servono i container per sapere quali nomi sono già presi
        io(busy = false) { containers = c().containers() }
        if (apps.isNotEmpty() && !force) return
        io { apps = Catalog.load(getApplication<Application>().cacheDir, force) }
    }

    fun installApp(app: App, name: String, values: List<String>) {
        appDetail = null
        if (app.plugin) { installPlugin(app.pluginUrl); return }
        if (working != null) { message = tr("Attendi che finisca con $working", "Wait for $working to finish"); return }
        working = name
        val log = ProgressLog()
        progressTitle = tr("Installo $name", "Installing $name"); progressText = ""; progressOpen = true
        val folders = app.fields.indices.filter { app.fields[it].type == "path" && app.fields[it].attr("Mode").startsWith("rw") }
            .map { values[it].trimEnd('/') }.filter { it.startsWith("/mnt/") && "/../" !in "$it/" }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                c().install(name, Catalog.template(app, name, values), folders) { if (log.accept(it)) progressText = log.text() }
                progressTitle = tr("$name installato", "$name installed")
            } catch (e: Exception) {
                progressTitle = tr("Installazione di $name non riuscita", "Installation of $name failed")
                progressText = (log.text() + "\n\n" + (e.message ?: e.toString())).trim()
            }
            runCatching { containers = c().containers() }
            working = null
        }
    }

    // ---------- Plugin ----------
    fun refreshPlugins() = io { plugins = c().plugins() }

    fun checkPlugins() = io {
        c().checkPlugins()
        plugins = c().plugins()
        val n = plugins.count { it.updatable }
        message = if (n == 0) tr("Nessun aggiornamento trovato", "No updates found") else tr("Aggiornamenti trovati: $n", "Updates found: $n")
    }

    /** Aggiorna, rimuove o installa un plugin mostrando quello che scrive Unraid. */
    private fun pluginJob(key: String, running: String, done: String, failed: String, action: (UnraidClient, (String) -> Unit) -> Unit) {
        if (working != null) { message = tr("Attendi che finisca con $working", "Wait for $working to finish"); return }
        working = key
        progressTitle = running; progressText = ""; progressOpen = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                action(c()) { progressText = it }
                progressTitle = done
            } catch (e: Exception) {
                progressTitle = failed
                progressText = (progressText + "\n\n" + (e.message ?: e.toString())).trim()
            }
            runCatching { plugins = c().plugins() }
            working = null
        }
    }

    fun updatePlugin(p: Plugin) = pluginJob(p.name, tr("Aggiorno ${p.name}", "Updating ${p.name}"), tr("${p.name} aggiornato", "${p.name} updated"),
        tr("Aggiornamento fallito", "Update failed")) { cl, out -> cl.updatePlugin(p.file, out) }

    fun removePlugin(p: Plugin) = pluginJob(p.name, tr("Rimuovo ${p.name}", "Removing ${p.name}"), tr("${p.name} rimosso", "${p.name} removed"),
        tr("Rimozione fallita", "Removal failed")) { cl, out -> cl.removePlugin(p.file, out) }

    fun installPlugin(url: String) = url.substringAfterLast('/').let { file ->
        pluginJob(file, tr("Installo $file", "Installing $file"), tr("$file installato", "$file installed"),
            tr("Installazione fallita", "Installation failed")) { cl, out -> cl.installPlugin(url, out) }
    }

    // Le statistiche arrivano dopo, senza bloccare la lista.
    private fun loadStats() = io(busy = false) {
        val st = c().stats()
        containers = containers.map { ct -> st[ct.id]?.let { ct.copy(cpu = it.first, mem = it.second) } ?: ct }
    }

    fun autostart(ct: Container, on: Boolean) = io {
        c().setAutostart(ct.name, on)
        containers = containers.map { if (it.id == ct.id) it.copy(autostart = on) else it }
    }

    // ---------- Aggiornamenti di Unmanager ----------
    fun changeAutoUpdate(b: Boolean) { autoUpdate = b; settings.edit().putBoolean("autoupdate", b).apply() }

    /** All'avvio gli errori (es. niente rete) restano silenziosi; con "Controlla ora" vengono mostrati. */
    fun checkUpdate(manual: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        try {
            val u = Updater.latest()
            if (u != null && Updater.newer(u.version, version)) update = u
            else if (manual) message = tr("Hai già l'ultima versione", "You already have the latest version")
        } catch (e: Exception) {
            if (manual) message = tr("Controllo non riuscito: ", "Check failed: ") + e.message
        }
    }

    fun installUpdate() {
        val u = update ?: return
        update = null
        viewModelScope.launch(Dispatchers.IO) {
            downloading = true
            try {
                val ctx = getApplication<Application>()
                val file = File(File(ctx.cacheDir, "open").apply { mkdirs() }, "Unmanager-${u.version}.apk")
                Updater.download(u.url, file)
                external = ExternalOpen(FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file), "application/vnd.android.package-archive")
            } catch (e: Exception) {
                message = tr("Download non riuscito: ", "Download failed: ") + e.message
            }
            downloading = false
        }
    }

    fun docker(action: String, ct: Container) = io {
        val out = c().docker(action, ct.id)
        if (action.startsWith("rm")) message = tr("Container ${ct.name} rimosso", "Container ${ct.name} removed") else if (out.contains("Error")) message = out.trim()
        containers = c().containers()
        loadStats()
    }

    /** Aggiornamento e modifica durano: uno alla volta, e al termine si rilegge la lista. */
    private fun job(name: String, done: String, block: () -> Unit) {
        if (working != null) { message = tr("Attendi che finisca con $working", "Wait for $working to finish"); return }
        working = name
        viewModelScope.launch(Dispatchers.IO) {
            val result = try { block(); done } catch (e: Exception) { e.message ?: e.toString() }
            runCatching { containers = c().containers() }
            working = null
            message = result
            loadStats()
        }
    }

    fun updateContainer(ct: Container) {
        if (working != null) { message = tr("Attendi che finisca con $working", "Wait for $working to finish"); return }
        val log = ProgressLog()
        progressTitle = tr("Aggiorno ${ct.name}", "Updating ${ct.name}"); progressText = ""; progressOpen = true
        job(ct.name, tr("${ct.name} aggiornato", "${ct.name} updated")) {
            try {
                c().update(ct.name, ct.running || ct.paused) { if (log.accept(it)) progressText = log.text() }
                progressTitle = tr("${ct.name} aggiornato", "${ct.name} updated")
            } catch (e: Exception) {
                progressTitle = tr("Aggiornamento di ${ct.name} fallito", "Update of ${ct.name} failed")
                progressText = (log.text() + "\n\n" + e.message).trim()
                throw e
            }
        }
    }

    fun edit(ct: Container) = io { editing = c().template(ct.name) }

    fun saveTemplate(t: Template, changes: Map<Int, String>) {
        val ct = containers.firstOrNull { it.name == t.container } ?: return
        editing = null
        job(t.container, tr("${t.container} ricreato con le nuove impostazioni", "${t.container} recreated with the new settings")) {
            c().saveTemplate(t, changes, ct.running || ct.paused)
        }
    }

    /** URL della WebUI del container (etichetta Unraid), con [IP] e [PORT:n] sostituiti. */
    fun webUrl(ct: Container): String? {
        if (ct.webui.isBlank()) return null
        val u = ct.webui.replace("[IP]", saved.host)
        return Regex("\\[PORT:(\\d+)]").replace(u) { m ->
            val cp = m.groupValues[1]
            Regex(":(\\d+)->$cp/tcp").find(ct.ports)?.groupValues?.get(1) ?: cp
        }
    }

    fun showLogs(ct: Container) = io {
        logTitle = ct.name; logText = tr("Caricamento...", "Loading...")
        logText = c().dockerLogs(ct.id).ifBlank { tr("(nessun log)", "(no logs)") }
    }

    fun closeLogs() { logTitle = null }

    fun vm(action: String, v: Vm) = io {
        val out = c().vm(action, v.name)
        message = out.lines().firstOrNull { it.isNotBlank() }
        vms = c().vms()
    }

    fun power(reboot: Boolean) = io { c().power(reboot); message = if (reboot) tr("Riavvio inviato", "Reboot sent") else tr("Spegnimento inviato", "Shutdown sent") }

    fun refreshFiles(p: String = path) = io {
        wantPath = null
        listing = Listing(p, c().list(p))
    }

    fun up() { if (path != "/") refreshFiles(path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }) }

    fun mkdir(name: String) = io { c().mkdir(path.trimEnd('/') + "/" + name); listing = listing.copy(files = c().list(path)) }
    fun rename(f: RemoteFile, name: String) = io {
        c().rename(f.path, f.path.substringBeforeLast('/') + "/" + name); listing = listing.copy(files = c().list(path))
    }
    fun delete(f: RemoteFile) = io {
        val out = c().delete(f.path); if (out.isNotBlank()) message = out.trim(); listing = listing.copy(files = c().list(path))
    }

    fun download(f: RemoteFile, uri: Uri) = io {
        val ctx = getApplication<Application>()
        ctx.contentResolver.openOutputStream(uri)!!.use { c().download(f.path, it) }
        message = tr("Scaricato: ${f.name}", "Downloaded: ${f.name}")
    }

    fun upload(uri: Uri, name: String) = io {
        val ctx = getApplication<Application>()
        ctx.contentResolver.openInputStream(uri)!!.use { c().upload(it, path.trimEnd('/') + "/" + name) }
        listing = listing.copy(files = c().list(path)); message = tr("Caricato: $name", "Uploaded: $name")
    }

    // ---------- Apri file ----------
    private fun mimeOf(name: String) =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: ""

    private val textExt = setOf("txt", "log", "md", "json", "xml", "yml", "yaml", "conf", "cfg", "ini", "sh", "py", "js", "csv", "env", "toml", "php", "html", "css", "nfo", "srt")

    /** Foto → visualizzatore interno; testo → visualizzatore interno; video/audio → streaming; altro → scarica e apri con un'altra app. */
    fun open(f: RemoteFile, forceExternal: Boolean = false) = io {
        val mime = mimeOf(f.name)
        val ext = f.name.substringAfterLast('.', "").lowercase()
        val ctx = getApplication<Application>()
        when {
            mime.startsWith("video/") || mime.startsWith("audio/") ->
                external = ExternalOpen(Uri.parse(stream!!.urlFor(f.path)), mime)
            !forceExternal && mime.startsWith("image/") -> viewImage = cacheCopy(f)
            !forceExternal && (mime.startsWith("text/") || ext in textExt) -> {
                if (f.size > 1_000_000) message = tr("File troppo grande: mostro solo il primo MB", "File too large: showing the first MB only")
                viewText = f.name to c().readText(f.path)
            }
            else -> {
                val file = cacheCopy(f)
                external = ExternalOpen(FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file), mime.ifBlank { "*/*" })
            }
        }
    }

    private fun cacheCopy(f: RemoteFile): File {
        val dir = File(getApplication<Application>().cacheDir, "open").apply { mkdirs() }
        val out = File(dir, f.name)
        out.outputStream().use { c().download(f.path, it) }
        return out
    }

    // ---------- Sposta / Copia ----------
    fun startPick(f: RemoteFile, copy: Boolean) = io {
        pick = Pick(f, copy, path, c().list(path).filter { it.isDir })
    }

    fun pickGo(p: String) = io { pick = pick?.copy(path = p, dirs = c().list(p).filter { it.isDir }) }
    fun pickUp() { pick?.let { pickGo(it.path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }) } }

    fun pickConfirm() {
        val p = pick ?: return
        pick = null
        io {
            val out = if (p.copy) c().copy(p.file.path, p.path) else c().move(p.file.path, p.path)
            message = out.trim().ifBlank { if (p.copy) tr("Copiato", "Copied") else tr("Spostato", "Moved") }
            listing = listing.copy(files = c().list(path))
        }
    }

    fun run(cmd: String) = io {
        term.add("# $cmd")
        term.add(c().exec(cmd, 60000).trimEnd())
    }
}
