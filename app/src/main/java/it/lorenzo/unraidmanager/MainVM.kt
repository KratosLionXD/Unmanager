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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    private var tabOrder by mutableStateOf(settings.getString("tab_order", "").orEmpty().split(','))
    /** Tutte le finestre nell'ordine scelto; quelle nuove (di un aggiornamento) vanno in fondo. */
    val allTabs: List<Tab> get() = tabOrder.mapNotNull { n -> Tab.entries.firstOrNull { it.name == n } }.let { chosen -> chosen + Tab.entries.filter { it !in chosen } }
    private var tileOrder by mutableStateOf(settings.getString("tiles", "").orEmpty().split(',').filter { it.isNotEmpty() })
    var hiddenTiles by mutableStateOf((settings.getString("hidden_tiles", null) ?: Tile.Sensors.name).split(',').toSet())
    var services by mutableStateOf<List<Service>>(emptyList())
    var serviceData by mutableStateOf<Map<String, ServiceState>>(emptyMap())
    private var serviceClient: ServiceClient? = null
    /** Riquadri nell'ordine scelto; quelli nuovi vanno in coda. */
    val tiles: List<String>
        get() {
            val all = Tile.entries.map { it.name } + services.map { it.key }
            val chosen = tileOrder.filter { it in all }
            return chosen + all.filter { it !in chosen }
        }
    var stale by mutableStateOf(false) // l'ultimo aggiornamento automatico della dashboard è fallito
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

    fun moveTab(tab: Tab, by: Int) {
        val list = allTabs.toMutableList()
        val i = list.indexOf(tab)
        val j = i + by
        if (j !in list.indices) return
        list[i] = list[j]; list[j] = tab
        tabOrder = list.map { it.name }
        settings.edit().putString("tab_order", tabOrder.joinToString(",")).apply()
    }

    fun showTab(name: String, show: Boolean) {
        hiddenTabs = if (show) hiddenTabs - name else hiddenTabs + name
        settings.edit().putStringSet("hidden_tabs", hiddenTabs).apply()
    }

    // ---------- Dashboard ----------
    fun showTile(key: String, show: Boolean) {
        hiddenTiles = if (show) hiddenTiles - key else hiddenTiles + key
        settings.edit().putString("hidden_tiles", hiddenTiles.joinToString(",")).apply()
        if (show) refreshInfo()
    }

    fun moveTile(key: String, by: Int) {
        val list = tiles.toMutableList()
        val i = list.indexOf(key)
        val j = i + by
        if (i < 0 || j !in list.indices) return
        list[i] = list[j]; list[j] = key
        tileOrder = list
        settings.edit().putString("tiles", list.joinToString(",")).apply()
    }

    // ---------- Servizi (Jellyfin, torrent, Syncthing): salvati cifrati, uno per server ----------
    private fun storeServices(list: List<Service>) {
        services = list
        val json = org.json.JSONArray()
        list.forEach { json.put(it.json()) }
        prefs().edit().putString("services:${saved.host}", json.toString()).apply()
    }

    private fun seen() = settings.getStringSet("seen:${saved.host}", emptySet())!!.toSet()

    /** Cerca tra i container i servizi riconosciuti non ancora proposti: quelli tolti a mano non ritornano. */
    private fun detectServices() = io(busy = false) {
        if (!detecting.compareAndSet(false, true)) return@io // due ricerche insieme creerebbero doppioni
        try { addDetected() } finally { detecting.set(false) }
        pollServices()
    }

    private val detecting = java.util.concurrent.atomic.AtomicBoolean()

    private fun addDetected() {
        val cl = c()
        val found = ServiceDetector.detect(cl, seen())
        if (client !== cl || found.isEmpty()) return
        settings.edit().putStringSet("seen:${saved.host}", seen() + found.map { it.id }).apply()
        // due container dello stesso tipo: si distinguono col nome
        val fresh = found.filter { f -> services.none { it.id == f.id } }.map { f ->
            if (services.any { it.type == f.type } || found.count { it.type == f.type } > 1) f.copy(name = "${f.type.title} (${f.id})") else f
        }
        storeServices(services + fresh)
    }

    /** Per il modulo "Aggiungi servizio": cerca di nuovo tra i container quelli di un tipo, anche già proposti. */
    suspend fun findServices(type: ServiceType): List<Service> = withContext(Dispatchers.IO) {
        ServiceDetector.detect(c(), emptySet()).filter { it.type == type }
    }

    fun saveService(s: Service) {
        storeServices(if (services.any { it.id == s.id }) services.map { if (it.id == s.id) s else it } else services + s)
        serviceClient?.forget(s.id)
        serviceData = serviceData - s.id
        viewModelScope.launch { pollServices() }
    }

    fun removeService(s: Service) {
        storeServices(services.filter { it.id != s.id })
        serviceData = serviceData - s.id
    }

    suspend fun pollServices() = withContext(Dispatchers.IO) {
        val reader = serviceClient ?: return@withContext
        coroutineScope {
            services.filter { it.ready && it.key !in hiddenTiles && serviceData[it.id]?.locked != true }.forEach { s ->
                launch {
                    val state = try {
                        ServiceState(reader.read(s))
                    } catch (e: AuthException) {
                        ServiceState(error = e.message, locked = true)
                    } catch (e: Exception) {
                        ServiceState(data = serviceData[s.id]?.data, error = e.message ?: e.toString())
                    }
                    synchronized(this@MainVM) { if (serviceClient === reader && s in services) serviceData = serviceData + (s.id to state) }
                }
            }
        }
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
                services = Service.list(prefs().getString("services:${s.host}", "[]") ?: "[]")
                serviceData = emptyMap()
                serviceClient = ServiceClient(cl, s.host)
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
        info = null; stale = false; serviceClient = null; services = emptyList(); serviceData = emptyMap(); containers = emptyList(); vms = emptyList(); plugins = emptyList(); progressOpen = false; listing = Listing("/mnt", emptyList()); term.clear()
    }

    /** Esci e dimentica password e chiave salvate. */
    fun logout() {
        disconnect()
        // via anche chiavi e password dei servizi di questo server
        prefs().edit().remove("password").remove("key").remove("services:${saved.host}").apply()
        settings.edit().remove("seen:${saved.host}").apply()
        saved = saved.copy(password = "", key = "")
        changeAutoLogin(false)
    }

    private fun readInfo() {
        val cl = c()
        val i = cl.sysInfo(Tile.Sensors.name !in hiddenTiles)
        if (client === cl) { info = i; stale = false } // nel frattempo si può essere usciti
    }

    fun refreshInfo() {
        io { readInfo() }
        if (Tile.Docker.name !in hiddenTiles) {
            io(busy = false) { containers = c().containers() }
            io(busy = false) { plugins = c().plugins() }
        }
        serviceData = serviceData.filterValues { !it.locked } // aggiornando a mano si ritenta
        detectServices()
    }

    /** Aggiornamento automatico: silenzioso, senza riga di caricamento né messaggi d'errore. */
    suspend fun pollInfo() = withContext(Dispatchers.IO) {
        try { readInfo() } catch (e: Exception) { stale = true }
    }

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
        if (out.contains("Error")) message = out.trim()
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

    /** Container e plugin uno dopo l'altro: se uno fallisce si va avanti e alla fine si dice quale. */
    fun updateContainers(list: List<Container>, pluginList: List<Plugin> = emptyList()) {
        val total = list.size + pluginList.size
        if (total == 0) return
        if (total == 1) { if (list.isEmpty()) updatePlugin(pluginList.first()) else updateContainer(list.first()); return }
        if (working != null) { message = tr("Attendi che finisca con $working", "Wait for $working to finish"); return }
        // ogni voce: nome e comando; i plugin per ultimi (quello di Tailscale può far cadere la connessione)
        val steps: List<Pair<String, ((String) -> Unit) -> Unit>> = list.map { ct ->
            ct.name to { show: (String) -> Unit ->
                val log = ProgressLog()
                c().update(ct.name, ct.running || ct.paused) { if (log.accept(it)) show(log.text()) }
            }
        } + pluginList.map { p -> p.name to { show: (String) -> Unit -> c().updatePlugin(p.file, show) } }
        working = steps.first().first
        progressTitle = tr("Aggiorno $total elementi", "Updating $total items"); progressText = ""; progressOpen = true
        viewModelScope.launch(Dispatchers.IO) {
            var results = ""
            var ok = 0
            steps.forEachIndexed { i, (name, run) ->
                working = name
                progressTitle = tr("Aggiorno $name (${i + 1} di $total)", "Updating $name (${i + 1} of $total)")
                progressText = results
                results += try {
                    run { progressText = (results + "\n" + it).trim() }
                    ok++
                    "✔ $name\n"
                } catch (e: Exception) {
                    "✘ $name: ${e.message}\n"
                }
            }
            progressTitle = tr("Aggiornati $ok di $total", "Updated $ok of $total")
            progressText = results.trim()
            runCatching { containers = c().containers() }
            if (pluginList.isNotEmpty()) runCatching { plugins = c().plugins() }
            working = null
            loadStats()
        }
    }

    fun remove(ct: Container, image: Boolean) = io {
        try {
            c().remove(ct, image)
            message = tr("Container ${ct.name} rimosso", "Container ${ct.name} removed")
        } finally {
            containers = c().containers()
            loadStats()
        }
    }

    /** Avvia, ferma, mette in pausa o riprende i container uno alla volta: chi fallisce non ferma gli altri. */
    fun dockerAll(action: String, list: List<Container>) {
        if (list.isEmpty()) return
        val (doing, done) = when (action) {
            "start" -> tr("Avvio", "Starting") to tr("Avviati", "Started")
            "stop" -> tr("Fermo", "Stopping") to tr("Fermati", "Stopped")
            "pause" -> tr("Metto in pausa", "Pausing") to tr("Messi in pausa", "Paused")
            "restart" -> tr("Riavvio", "Restarting") to tr("Riavviati", "Restarted")
            else -> tr("Riprendo", "Resuming") to tr("Ripresi", "Resumed")
        }
        // Tailscale per ultimo: se la connessione passa da lui, gli altri comandi sono già partiti
        val ordered = list.sortedBy { "tailscale" in it.image.lowercase() }
        if (working == null) progressTitle = null // qui non c'è una finestra di avanzamento
        job(doing, "$done: ${list.size}") {
            fun run(cts: List<Container>) = cts.mapIndexedNotNull { i, ct ->
                working = "$doing ${ct.name} (${i + 1}/${cts.size})"
                try { c().dockerChecked(action, ct.id); null } catch (e: Exception) { ct to (e.message ?: e.toString()) }
            }
            var failed = run(ordered)
            // chi usa la rete di un altro container parte solo dopo di lui: si riprova una volta
            if (action == "start" && failed.isNotEmpty()) failed = run(failed.map { it.first })
            if (failed.isNotEmpty()) error("$done: ${list.size - failed.size}/${list.size}\n" + failed.joinToString("\n") { "✘ ${it.first.name}: ${it.second}" })
        }
    }

    fun checkDockerUpdates() {
        if (working != null) { message = tr("Attendi che finisca con $working", "Wait for $working to finish"); return }
        working = tr("controllo aggiornamenti", "checking for updates")
        progressTitle = null
        viewModelScope.launch(Dispatchers.IO) {
            message = try {
                c().checkDockerUpdates()
                containers = c().containers()
                val n = containers.count { it.updatable }
                if (n == 0) tr("Nessun aggiornamento trovato", "No updates found") else tr("Aggiornamenti trovati: $n", "Updates found: $n")
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            working = null
            loadStats()
        }
    }

    var openFolders by mutableStateOf(emptySet<String>())
        private set
    fun toggleFolder(id: String) { openFolders = if (id in openFolders) openFolders - id else openFolders + id }

    fun folderMembers(f: Folder, onResult: (List<String>) -> Unit) = io { onResult(c().folderMembers(f)) }
    fun saveFolder(f: Folder, name: String, list: List<String>) = io { c().saveFolder(f, name, list); containers = c().containers(); loadStats() }
    fun removeFolder(f: Folder) = io { c().removeFolder(f); containers = c().containers(); loadStats() }

    fun dockerNetworks(onResult: (List<String>) -> Unit) = io(busy = false) { onResult(c().networks()) }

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
