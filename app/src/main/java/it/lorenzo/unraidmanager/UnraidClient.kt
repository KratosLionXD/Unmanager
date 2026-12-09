package it.lorenzo.unraidmanager

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

data class Server(
    val host: String = "",
    val port: Int = 22,
    val user: String = "root",
    val password: String = "",
    val key: String = "",
)

data class Container(
    val id: String, val name: String, val image: String,
    val state: String, val status: String,
    val cpu: String = "", val mem: String = "",
    val icon: String = "", val webui: String = "", val ports: String = "",
    val autostart: Boolean = false,
    val template: Boolean = false, val updatable: Boolean = false,
    val folder: Folder? = null,
) { val running get() = state == "running"; val paused get() = state == "paused" }

data class Plugin(val file: String, val name: String, val author: String, val version: String, val latest: String) {
    // stesso confronto della GUI di Unraid (le versioni sono date, quindi basta l'ordine alfabetico)
    val updatable get() = latest.isNotEmpty() && latest > version
}
data class RemoteFile(val name: String, val path: String, val isDir: Boolean, val size: Long, val mtime: Long)
data class Vm(val name: String, val state: String)
fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

/** Tutto passa da SSH/SFTP: funziona su qualsiasi versione di Unraid, senza API. */
class UnraidClient(private val server: Server) {
    private val AUTOSTART = "/var/lib/docker/unraid-autostart"
    private val TEMPLATES = "/boot/config/plugins/dockerMan/templates-user"
    private val BACKUP = "/boot/config/plugins/dockerMan/unmanager-backup"
    private val SCRIPTS = "/usr/local/emhttp/plugins/dynamix.docker.manager/scripts"
    private val UPDATES = "/var/lib/docker/unraid-update-status.json"
    private var session: Session? = null

    @Synchronized
    fun connect() {
        close()
        val jsch = JSch()
        if (server.key.isNotBlank()) {
            jsch.addIdentity("key", server.key.toByteArray(), null, server.password.takeIf { it.isNotEmpty() }?.toByteArray())
        }
        val s = jsch.getSession(server.user, server.host, server.port)
        if (server.password.isNotEmpty()) s.setPassword(server.password)
        s.setConfig("StrictHostKeyChecking", "no") // rete locale: niente verifica della chiave host
        s.setConfig("PreferredAuthentications", "publickey,password,keyboard-interactive")
        s.serverAliveInterval = 15000
        s.connect(10000)
        session = s
    }

    @Synchronized
    private fun live(): Session {
        val s = session
        if (s == null || !s.isConnected) connect()
        return session!!
    }

    fun close() { session?.disconnect(); session = null; forwards.clear() }

    private val forwards = HashMap<String, Int>()

    /** Porta locale che, dentro SSH, arriva a host:port visto dal server. */
    @Synchronized
    fun forward(host: String, port: Int): Int {
        val s = live()
        return forwards.getOrPut("$host:$port") { s.setPortForwardingL("127.0.0.1", 0, host, port) }
    }

    @Volatile var lastOpenMs = 0L
    @Volatile var lastRunMs = 0L

    fun exec(cmd: String, timeoutMs: Int = 30000, onData: ((String) -> Unit)? = null): String {
        val t0 = System.currentTimeMillis()
        val ch = live().openChannel("exec") as ChannelExec
        ch.setCommand(cmd)
        val out = ByteArrayOutputStream()
        ch.setErrStream(out)
        val input = ch.inputStream
        ch.connect(10000)
        val t1 = System.currentTimeMillis()
        var timedOut = false
        // Lettura bloccante (nessun polling): i dati arrivano subito; il watchdog chiude il canale allo scadere.
        val watchdog = Thread {
            try { Thread.sleep(timeoutMs.toLong()); timedOut = true; ch.disconnect() } catch (_: InterruptedException) {}
        }.also { it.isDaemon = true; it.start() }
        try {
            val buf = ByteArray(8192)
            while (true) {
                val n = try { input.read(buf) } catch (e: java.io.IOException) { -1 }
                if (n < 0) break
                synchronized(out) { out.write(buf, 0, n) }
                onData?.invoke(out.toString("UTF-8"))
            }
        } finally { watchdog.interrupt(); ch.disconnect() }
        lastOpenMs = t1 - t0; lastRunMs = System.currentTimeMillis() - t1
        if (timedOut) out.write("\n[timeout]".toByteArray())
        return out.toString("UTF-8")
    }

    private inline fun <T> sftp(block: (ChannelSftp) -> T): T {
        val ch = live().openChannel("sftp") as ChannelSftp
        ch.connect(10000)
        try { return block(ch) } finally { ch.disconnect() }
    }

    // ---------- Sistema ----------
    fun sysInfo(sensors: Boolean): SysInfo = SysCommand.parse(exec(SysCommand.build(sensors)))

    fun power(reboot: Boolean) { exec(if (reboot) "nohup sh -c 'sleep 1; reboot' >/dev/null 2>&1 &" else "nohup sh -c 'sleep 1; poweroff' >/dev/null 2>&1 &") }

    // ---------- Docker ----------
    fun containers(): List<Container> {
        val out = exec(
            "docker ps -a --format '{{.ID}}|{{.Names}}|{{.Image}}|{{.State}}|{{.Status}}|" +
                "{{.Label \"net.unraid.docker.icon\"}}|{{.Label \"net.unraid.docker.webui\"}}|{{.Ports}}" +
                Folders.LABELS.joinToString("") { "|{{.Label \"$it\"}}" } + "'" +
                "; echo @@AUTO; cat $AUTOSTART 2>/dev/null" +
                "; echo @@TPL; grep -ho '<Name>[^<]*</Name>' $TEMPLATES/*.xml 2>/dev/null" +
                "; echo @@UPD; cat $UPDATES 2>/dev/null" +
                "; " + Folders.COMMAND,
        )
        // una riga per container: "nome" oppure "nome attesa"
        val auto = out.substringAfter("@@AUTO", "").substringBefore("@@TPL").lines().map { it.trim().substringBefore(' ') }.filter { it.isNotEmpty() }.toSet()
        val templates = out.substringAfter("@@TPL", "").substringBefore("@@UPD").lines()
            .map { it.trim().removePrefix("<Name>").removeSuffix("</Name>") }.toSet()
        // esito dell'ultimo controllo fatto da Unraid: status "false" = c'è un aggiornamento
        val updates = runCatching { JSONObject(out.substringAfter("@@UPD", "").substringBefore("@@FOLD").trim()) }.getOrNull()
        fun outdated(image: String): Boolean {
            val tagged = if (':' in image.substringAfterLast('/')) image else "$image:latest"
            val entry = updates?.optJSONObject(tagged) ?: updates?.optJSONObject("library/$tagged")
            return entry?.optString("status") == "false"
        }
        val labels = HashMap<String, Map<String, String>>()
        val list = out.substringBefore("@@AUTO").lines().mapNotNull {
            val f = it.split("|")
            if (f.size >= 8) labels[f[1]] = Folders.LABELS.withIndex().associate { (i, label) -> label to f.getOrElse(8 + i) { "" } }
            if (f.size < 8) null else Container(f[0], f[1], f[2], f[3], f[4], icon = f[5], webui = f[6], ports = f[7], autostart = f[1] in auto,
                template = f[1] in templates, updatable = f[1] in templates && outdated(f[2]))
        }.sortedWith(compareByDescending<Container> { it.running }.thenBy { it.name.lowercase() })
        return Folders.assign(list, labels, out)
    }

    /** Stesso file usato dalla GUI di Unraid. Le righe degli altri container (e le loro attese) restano intatte. */
    fun setAutostart(name: String, on: Boolean) {
        val out = exec(
            "f=$AUTOSTART; t=\$f.tmp; touch \"\$f\" && awk -v n=${q(name)} -v on=${if (on) 1 else 0} " +
                "'\$1==n { if (on && !seen) { print; seen=1 }; next } { print } END { if (on && !seen) print n }' \"\$f\" > \"\$t\" " +
                "&& mv \"\$t\" \"\$f\" && { [ -s \"\$f\" ] || rm -f \"\$f\"; } 2>&1",
        )
        if (out.isNotBlank()) error(out.trim())
    }

    // ---------- Aggiornamento e modifica (con gli script di Unraid) ----------
    private fun state(name: String) = exec("docker inspect -f '{{.State.Status}}' ${q(name)} 2>/dev/null").trim()

    private fun script(name: String, container: String, timeoutMs: Int, extra: String = ""): Pair<Boolean, String> {
        val out = exec("/usr/bin/php -q $SCRIPTS/$name ${q(container)}$extra 2>&1; echo @@EXIT\$?", timeoutMs)
        return out.contains("@@EXIT0") to out.substringBefore("@@EXIT").trim()
    }

    /**
     * Ascolta il canale su cui Unraid pubblica l'avanzamento (lo stesso della finestra del browser).
     * Restituisce la funzione che chiude l'ascolto.
     */
    private fun follow(onMessage: (String) -> Unit): () -> Unit {
        val ch = live().openChannel("exec") as ChannelExec
        ch.setCommand(
            "v=/var/local/emhttp/var.ini; p=\$(sed -n 's/^PORT=\"\\([0-9]*\\)\".*/\\1/p' \$v); s=\$(sed -n 's/^PORTSSL=\"\\([0-9]*\\)\".*/\\1/p' \$v); " +
                "o='-sNf -m 1800 -H Accept:text/event-stream -H X-Unmanager:1'; curl \$o http://127.0.0.1:\${p:-80}/sub/docker; r=\$?; " +
                "[ \$r = 7 ] || [ \$r = 22 ] && curl -k \$o https://127.0.0.1:\${s:-443}/sub/docker",
        )
        val input = ch.inputStream
        ch.connect(10000)
        val reader = Thread {
            runCatching {
                val data = ArrayList<String>() // un messaggio può occupare più righe "data:"
                input.bufferedReader().forEachLine { line ->
                    if (line.startsWith("data:")) data.add(line.removePrefix("data:").removePrefix(" "))
                    else if (line.isEmpty() && data.isNotEmpty()) { onMessage(data.joinToString("\n")); data.clear() }
                }
            }
        }.also { it.isDaemon = true; it.start() }
        return {
            reader.join(700) // gli ultimi messaggi possono essere ancora in arrivo
            runCatching { exec("pkill -f '[X]-Unmanager' 2>/dev/null", 5000) }
            ch.disconnect()
        }
    }

    /** Scarica la nuova immagine e ricrea il container. Se il download fallisce Unraid non tocca quello esistente. */
    fun update(name: String, wasRunning: Boolean, onMessage: (String) -> Unit) {
        // se l'ascolto non riesce l'aggiornamento va avanti lo stesso, solo senza dettagli
        val stop = runCatching { follow(onMessage).also { Thread.sleep(700) } }.getOrNull()
        val (ok, out) = try { script("update_container", name, 1_800_000) } finally { stop?.invoke() }
        if (!ok) error(tr("Aggiornamento di $name non riuscito (download dell'immagine). ", "Update of $name failed (image download). ") + out)
        val now = state(name)
        if (now.isEmpty()) error(tr("$name non è stato ricreato: controllalo dalla GUI di Unraid.", "$name was not recreated: check it in the Unraid web UI."))
        if (wasRunning && now != "running") error(tr("$name è aggiornato ma non è ripartito: controlla i log.", "$name was updated but did not start: check its logs."))
    }

    /**
     * Installa un'app del catalogo: scrive il template, prepara le cartelle e lancia lo script di Unraid
     * (scarica l'immagine, crea e avvia il container).
     */
    fun install(name: String, xml: String, folders: List<String>, onMessage: (String) -> Unit) {
        if (state(name).isNotEmpty()) error(tr("Esiste già un container chiamato $name.", "A container named $name already exists."))
        val path = "$TEMPLATES/my-$name.xml"
        val copy = "$BACKUP/my-$name.xml"
        // un template rimasto da una vecchia installazione non va perso
        val had = exec("mkdir -p $TEMPLATES $BACKUP; [ -f ${q(path)} ] && cp -- ${q(path)} ${q(copy)} && echo si").trim() == "si"
        upload(xml.byteInputStream(), path)
        // come la GUI: le cartelle nuove appartengono a nobody:users
        folders.forEach { exec("[ -e ${q(it)} ] || { mkdir -p -- ${q(it)} && chown 99:100 -- ${q(it)}; }") }
        val stop = runCatching { follow(onMessage).also { Thread.sleep(700) } }.getOrNull()
        val (ok, out) = try { script("update_container", name, 1_800_000, " ca_docker_run_override") } finally { stop?.invoke() }
        if (!ok) {
            exec(if (had) "cp -- ${q(copy)} ${q(path)}" else "rm -f -- ${q(path)}")
            error(tr("Download dell'immagine non riuscito: non ho installato nulla. ", "Image download failed: nothing was installed. ") + out)
        }
        val now = state(name)
        if (now.isEmpty()) error(tr("Il container non è stato creato: controlla le impostazioni.", "The container was not created: check the settings."))
        if (now != "running") error(tr("$name è stato creato ma non parte (porta occupata?). Dalla scheda Docker puoi modificarlo o rimuoverlo.", "$name was created but does not start (port in use?). Edit or remove it from the Docker tab."))
    }

    fun template(name: String): Template {
        val path = exec("grep -lF -- ${q("<Name>$name</Name>")} $TEMPLATES/*.xml 2>/dev/null | head -n 1").trim()
        if (path.isEmpty()) error(tr("$name non ha un template Unraid: non si può modificare.", "$name has no Unraid template: it cannot be edited."))
        return TemplateXml.read(path, name, readText(path))
    }

    /** Ricrea il container dal template e lo riporta allo stato di prima. Restituisce l'errore, o null se è andata bene. */
    private fun rebuild(name: String, wasRunning: Boolean): String? {
        val (ok, out) = script("rebuild_container", name, 600_000)
        if (!ok) return out.ifEmpty { "rebuild_container" }
        if (state(name).isEmpty()) return out.ifEmpty { tr("container non creato", "container not created") }
        // lo script ferma i container senza avvio automatico e avvia gli altri: si ripristina com'era
        if (!wasRunning) { exec("docker stop ${q(name)} 2>&1", 60000); return null }
        val start = exec("docker start ${q(name)} 2>&1", 60000).trim()
        return if (state(name) == "running") null else start
    }

    /** Salva le modifiche (con copia di sicurezza) e ricrea il container; se non parte, rimette il file di prima. */
    fun saveTemplate(t: Template, changes: Map<Int, String>, wasRunning: Boolean) {
        val xml = TemplateXml.write(t.xml, changes)
        val copy = BACKUP + "/" + t.path.substringAfterLast('/')
        val err = exec("mkdir -p $BACKUP && cp -- ${q(t.path)} ${q(copy)} 2>&1").trim()
        if (err.isNotEmpty()) error(tr("Copia di sicurezza non riuscita, non ho modificato nulla: ", "Backup failed, nothing was changed: ") + err)
        upload(xml.byteInputStream(), t.path)
        val failure = rebuild(t.container, wasRunning) ?: return
        exec("cp -- ${q(copy)} ${q(t.path)} 2>&1")
        val restore = rebuild(t.container, wasRunning)
        if (restore != null) error(tr("Modifica fallita e ripristino non riuscito. Copia del template: $copy. ", "Change failed and restore failed too. Template copy: $copy. ") + failure)
        error(tr("Modifica non applicata, ho ripristinato la configurazione di prima. Motivo: ", "Change not applied, previous configuration restored. Reason: ") + failure)
    }

    /** id -> (cpu, mem). Lento (campiona ogni container): va chiamato dopo aver mostrato la lista. */
    fun stats(): Map<String, Pair<String, String>> = runCatching {
        exec("docker stats --no-stream --format '{{.ID}}|{{.CPUPerc}}|{{.MemUsage}}'", 25000).lines().mapNotNull {
            val f = it.split("|")
            if (f.size < 3) null else f[0] to (f[1] to f[2].substringBefore(" /"))
        }.toMap()
    }.getOrDefault(emptyMap())

    fun docker(action: String, id: String) = exec("docker $action ${q(id)} 2>&1", 60000)
    private fun checked(cmd: String, timeoutMs: Int): Pair<Boolean, String> {
        val out = exec("$cmd 2>&1; echo @@EXIT\$?", timeoutMs)
        return out.contains("@@EXIT0") to out.substringBefore("@@EXIT").trim()
    }

    /** Come [docker], ma dice con un'eccezione se il comando è fallito. */
    fun dockerChecked(action: String, id: String) {
        val (ok, out) = checked("docker $action ${q(id)}", 120_000)
        if (!ok) error(out)
    }

    /** Rimuove il container e, se chiesto, anche la sua immagine. */
    fun remove(ct: Container, image: Boolean) {
        dockerChecked("rm -f", ct.id)
        if (!image) return
        val (ok, out) = checked("docker rmi ${q(ct.image)}", 120_000)
        if (!ok) error(tr("Container rimosso, ma l'immagine no: ", "Container removed, but not its image: ") + out)
    }

    // ---------- Cartelle del plugin FolderView ----------
    private fun foldersFile(f: Folder) = "/boot/config/plugins/${f.plugin}/docker.json"
    private fun folders(f: Folder) = org.json.JSONObject(exec("cat ${q(foldersFile(f))}"))

    fun folderMembers(f: Folder): List<String> {
        val a = folders(f).getJSONObject(f.id).optJSONArray("containers") ?: return emptyList()
        return (0 until a.length()).map { a.getString(it) }
    }

    /** Riscrive il file del plugin (tenendo una copia di quello di prima): è quello che fa anche la sua pagina web. */
    private fun changeFolders(f: Folder, change: (org.json.JSONObject) -> Unit) {
        val json = folders(f)
        change(json)
        val path = foldersFile(f)
        val (ok, out) = checked("cp -- ${q(path)} ${q("$path.unmanager.bak")}", 20_000)
        if (!ok) error(out)
        upload(json.toString().byteInputStream(), path)
    }

    fun saveFolder(f: Folder, name: String, containers: List<String>) = changeFolders(f) {
        it.getJSONObject(f.id).put("name", name).put("containers", org.json.JSONArray(containers))
    }

    fun removeFolder(f: Folder) = changeFolders(f) { it.remove(f.id) }

    fun networks() = exec("docker network ls --format '{{.Name}}' 2>/dev/null").lines().map { it.trim() }.filter { it.isNotEmpty() }

    /** Lo stesso controllo del tasto "Check for Updates": lo script di Unraid riscrive il file degli aggiornamenti. */
    fun checkDockerUpdates() {
        val (ok, out) = checked("/usr/bin/php -q $SCRIPTS/dockerupdate", 600_000)
        // se è già in corso un controllo lo script esce senza fare né scrivere nulla
        if (!ok || "Done" !in out) error(tr("Unraid non ha eseguito il controllo. ", "Unraid did not run the check. ") + out)
    }

    fun dockerLogs(id: String) = exec("docker logs --tail 300 ${q(id)} 2>&1")

    // ---------- Plugin (con il comando "plugin" di Unraid) ----------
    private val PLUGIN = "P=/usr/local/sbin/plugin; [ -x \$P ] || P=/usr/local/emhttp/plugins/dynamix.plugin.manager/scripts/plugin; "

    /** Plugin installati; il sistema operativo (unRAIDServer) resta fuori: si aggiorna dalla GUI. */
    fun plugins(): List<Plugin> {
        val out = exec(
            PLUGIN + "for f in /var/log/plugins/*.plg; do [ -e \"\$f\" ] || continue; b=\$(basename \"\$f\"); echo \"@@P|\$b\"; " +
                "for a in name author version; do echo \"\$a=\$(\$P \$a \"\$f\" 2>/dev/null | head -n 1)\"; done; " +
                "[ -f \"/tmp/plugins/\$b\" ] && echo \"latest=\$(\$P version \"/tmp/plugins/\$b\" 2>/dev/null | head -n 1)\"; done",
            90000,
        )
        return out.split("@@P|").drop(1).map { block ->
            val lines = block.lines()
            val file = lines.first().trim()
            val a = lines.drop(1).filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=').trim() }
            // se un attributo manca il comando risponde "plugin: ... not present"
            fun get(k: String) = a[k].orEmpty().takeUnless { it.startsWith("plugin:") }.orEmpty()
            Plugin(file, get("name").ifEmpty { file.removeSuffix(".plg") }, get("author"), get("version"), get("latest"))
        }.filterNot { it.file.startsWith("unRAIDServer") }.sortedWith(compareByDescending<Plugin> { it.updatable }.thenBy { it.name.lowercase() })
    }

    fun checkPlugins() { exec(PLUGIN + "\$P checkall 2>&1", 600_000) }

    private fun pluginRun(args: String, onOutput: (String) -> Unit) {
        val out = exec(PLUGIN + "$args 2>&1; echo @@EXIT\$?", 1_800_000) { onOutput(it.substringBefore("@@EXIT").trim()) }
        if (!out.contains("@@EXIT0")) error(tr("Unraid ha segnalato un errore (vedi i dettagli).", "Unraid reported an error (see the details)."))
    }

    fun updatePlugin(file: String, onOutput: (String) -> Unit) = pluginRun("\$P check ${q(file)} && \$P update ${q(file)}", onOutput)
    fun removePlugin(file: String, onOutput: (String) -> Unit) = pluginRun("\$P remove ${q(file)}", onOutput)
    fun installPlugin(url: String, onOutput: (String) -> Unit) = pluginRun("\$P install ${q(url)}", onOutput)

    // ---------- VM ----------
    fun vms(): List<Vm> {
        val out = exec("virsh list --all 2>&1")
        return out.lines().drop(2).mapNotNull {
            Regex("^\\s*(\\S+)\\s+(.+?)\\s{2,}(.+?)\\s*$").find(it)?.let { m -> Vm(m.groupValues[2], m.groupValues[3]) }
        }
    }

    fun vm(action: String, name: String) = exec("virsh $action ${q(name)} 2>&1")

    // ---------- File (SFTP) ----------
    fun list(path: String): List<RemoteFile> = sftp { ch ->
        @Suppress("UNCHECKED_CAST")
        (ch.ls(path) as java.util.Vector<ChannelSftp.LsEntry>).filter { it.filename != "." && it.filename != ".." }.map {
            val full = path.trimEnd('/') + "/" + it.filename
            val dir = it.attrs.isDir || (it.attrs.isLink && runCatching { ch.stat(full).isDir }.getOrDefault(false))
            RemoteFile(it.filename, full, dir, it.attrs.size, it.attrs.mTime * 1000L)
        }.sortedWith(compareByDescending<RemoteFile> { it.isDir }.thenBy { it.name.lowercase() })
    }

    fun download(path: String, out: OutputStream) = sftp { it.get(path, out) }
    fun upload(input: InputStream, remote: String) = sftp { it.put(input, remote) }
    fun mkdir(path: String) = sftp { it.mkdir(path) }
    fun rename(from: String, to: String) = sftp { it.rename(from, to) }
    fun delete(path: String) = exec("rm -rf -- ${q(path)} 2>&1")

    fun move(from: String, toDir: String) = exec("mv -n -- ${q(from)} ${q(toDir.trimEnd('/') + "/")} 2>&1")
    fun copy(from: String, toDir: String) = exec("cp -a -n -- ${q(from)} ${q(toDir.trimEnd('/') + "/")} 2>&1", 300000)
    fun fileSize(path: String): Long = sftp { it.stat(path).size }

    fun readText(path: String, max: Int = 1_000_000): String = sftp { ch ->
        ch.get(path).use { ins ->
            val buf = ByteArray(max); var n = 0
            while (n < max) { val r = ins.read(buf, n, max - n); if (r < 0) break; n += r }
            String(buf, 0, n, Charsets.UTF_8)
        }
    }

    /** Legge da `skip` in poi e passa lo stream a `block` (usato dal server di streaming locale). */
    fun <T> readFrom(path: String, skip: Long, block: (InputStream) -> T): T = sftp { ch ->
        ch.get(path, null as com.jcraft.jsch.SftpProgressMonitor?, skip).use(block)
    }
}
