package it.lorenzo.unraidmanager

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainVM(app: Application) : AndroidViewModel(app) {
    private var client: UnraidClient? = null

    var saved by mutableStateOf(loadServer())
    var connected by mutableStateOf(false)
    var connecting by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)

    var info by mutableStateOf<SysInfo?>(null)
    var containers by mutableStateOf<List<Container>>(emptyList())
    var vms by mutableStateOf<List<Vm>>(emptyList())
    var path by mutableStateOf("/mnt")
    var files by mutableStateOf<List<RemoteFile>>(emptyList())
    var logTitle by mutableStateOf<String?>(null)
    var logText by mutableStateOf("")
    val term = mutableStateListOf<String>()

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
                client = cl
                prefs().edit().putString("host", s.host).putInt("port", s.port).putString("user", s.user)
                    .putString("password", s.password).putString("key", s.key).apply()
                saved = s
                connected = true
                refreshInfo(); refreshFiles("/mnt")
            } catch (e: Exception) {
                message = "Connessione fallita: ${e.message}"
            }
            connecting = false
        }
    }

    fun disconnect() {
        client?.close(); client = null; connected = false
        info = null; containers = emptyList(); vms = emptyList(); files = emptyList(); term.clear()
    }

    fun refreshInfo() = io { info = c().sysInfo() }
    fun refreshDocker() = io { containers = c().containers() }
    fun refreshVms() = io { vms = c().vms() }

    fun docker(action: String, ct: Container) = io {
        val out = c().docker(action, ct.id)
        if (action == "rm") message = "Container ${ct.name} rimosso" else if (out.contains("Error")) message = out.trim()
        containers = c().containers()
    }

    fun showLogs(ct: Container) = io {
        logTitle = ct.name; logText = "Caricamento..."
        logText = c().dockerLogs(ct.id).ifBlank { "(nessun log)" }
    }

    fun closeLogs() { logTitle = null }

    fun vm(action: String, v: Vm) = io {
        val out = c().vm(action, v.name)
        message = out.lines().firstOrNull { it.isNotBlank() }
        vms = c().vms()
    }

    fun power(reboot: Boolean) = io { c().power(reboot); message = if (reboot) "Riavvio inviato" else "Spegnimento inviato" }

    fun refreshFiles(p: String = path) = io {
        files = c().list(p); path = p
    }

    fun up() { if (path != "/") refreshFiles(path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }) }

    fun mkdir(name: String) = io { c().mkdir(path.trimEnd('/') + "/" + name); files = c().list(path) }
    fun rename(f: RemoteFile, name: String) = io {
        c().rename(f.path, f.path.substringBeforeLast('/') + "/" + name); files = c().list(path)
    }
    fun delete(f: RemoteFile) = io {
        val out = c().delete(f.path); if (out.isNotBlank()) message = out.trim(); files = c().list(path)
    }

    fun download(f: RemoteFile, uri: Uri) = io {
        val ctx = getApplication<Application>()
        ctx.contentResolver.openOutputStream(uri)!!.use { c().download(f.path, it) }
        message = "Scaricato: ${f.name}"
    }

    fun upload(uri: Uri, name: String) = io {
        val ctx = getApplication<Application>()
        ctx.contentResolver.openInputStream(uri)!!.use { c().upload(it, path.trimEnd('/') + "/" + name) }
        files = c().list(path); message = "Caricato: $name"
    }

    fun run(cmd: String) = io {
        term.add("# $cmd")
        term.add(c().exec(cmd, 60000).trimEnd())
    }
}
