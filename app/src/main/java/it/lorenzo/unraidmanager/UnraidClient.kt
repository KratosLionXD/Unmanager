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
) { val running get() = state == "running"; val paused get() = state == "paused" }

data class RemoteFile(val name: String, val path: String, val isDir: Boolean, val size: Long, val mtime: Long)
data class Vm(val name: String, val state: String)
data class DiskUse(val mount: String, val size: String, val used: String, val pct: Int)
data class SysInfo(
    val version: String, val uptime: String, val load: String,
    val memPct: Int, val memText: String, val arrayState: String, val disks: List<DiskUse>,
)

fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

/** Tutto passa da SSH/SFTP: funziona su qualsiasi versione di Unraid, senza API. */
class UnraidClient(private val server: Server) {
    private val AUTOSTART = "/var/lib/docker/unraid-autostart"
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

    fun close() { session?.disconnect(); session = null }

    @Volatile var lastOpenMs = 0L
    @Volatile var lastRunMs = 0L

    fun exec(cmd: String, timeoutMs: Int = 30000): String {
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
    fun sysInfo(): SysInfo {
        val raw = exec(
            "cat /etc/unraid-version; echo @@; (uptime -p 2>/dev/null || uptime); echo @@; cat /proc/loadavg; echo @@; " +
                "grep -E 'MemTotal|MemAvailable' /proc/meminfo; echo @@; grep -E '^mdState' /var/local/emhttp/var.ini; echo @@; " +
                "df -hP 2>/dev/null",
        )
        val p = raw.split("@@").map { it.trim() }
        fun part(i: Int) = p.getOrElse(i) { "" }
        val version = Regex("\"([^\"]+)\"").find(part(0))?.groupValues?.get(1) ?: part(0).ifBlank { "?" }
        val mem = part(3).lines().associate {
            val (k, v) = it.split(":").let { s -> s[0] to s.getOrElse(1) { "0" } }
            k to (v.filter(Char::isDigit).toLongOrNull() ?: 0L)
        }
        val total = mem["MemTotal"] ?: 1L
        val used = total - (mem["MemAvailable"] ?: 0L)
        val arr = Regex("\"([^\"]+)\"").find(part(4))?.groupValues?.get(1) ?: "?"
        val skip = setOf("/mnt/user0", "/mnt/rootshare")
        val disks = part(5).lines().drop(1).mapNotNull {
            val c = it.trim().split(Regex("[ \t]+"))
            if (c.size < 6) null else DiskUse(c[5], c[1], c[2], c[4].trimEnd('%').toIntOrNull() ?: 0)
        }.filter { it.mount in setOf("/mnt/user", "/mnt/cache", "/boot") || it.mount.startsWith("/mnt/disks/") }
            .sortedWith(compareBy({ it.mount.startsWith("/mnt/disks/") }, { it.mount != "/mnt/user" }, { it.mount }))
        return SysInfo(
            version, part(1), part(2).split(" ").take(3).joinToString(" "),
            (used * 100 / total).toInt(), "%.1f / %.1f GB".format(used / 1048576.0, total / 1048576.0),
            arr, disks,
        )
    }

    fun power(reboot: Boolean) { exec(if (reboot) "nohup sh -c 'sleep 1; reboot' >/dev/null 2>&1 &" else "nohup sh -c 'sleep 1; poweroff' >/dev/null 2>&1 &") }

    // ---------- Docker ----------
    fun containers(): List<Container> {
        val out = exec(
            "docker ps -a --format '{{.ID}}|{{.Names}}|{{.Image}}|{{.State}}|{{.Status}}|" +
                "{{.Label \"net.unraid.docker.icon\"}}|{{.Label \"net.unraid.docker.webui\"}}|{{.Ports}}'" +
                "; echo @@AUTO; cat $AUTOSTART 2>/dev/null",
        )
        // una riga per container: "nome" oppure "nome attesa"
        val auto = out.substringAfter("@@AUTO", "").lines().map { it.trim().substringBefore(' ') }.filter { it.isNotEmpty() }.toSet()
        return out.substringBefore("@@AUTO").lines().mapNotNull {
            val f = it.split("|")
            if (f.size < 8) null else Container(f[0], f[1], f[2], f[3], f[4], icon = f[5], webui = f[6], ports = f[7], autostart = f[1] in auto)
        }.sortedWith(compareByDescending<Container> { it.running }.thenBy { it.name.lowercase() })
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

    /** id -> (cpu, mem). Lento (campiona ogni container): va chiamato dopo aver mostrato la lista. */
    fun stats(): Map<String, Pair<String, String>> = runCatching {
        exec("docker stats --no-stream --format '{{.ID}}|{{.CPUPerc}}|{{.MemUsage}}'", 25000).lines().mapNotNull {
            val f = it.split("|")
            if (f.size < 3) null else f[0] to (f[1] to f[2].substringBefore(" /"))
        }.toMap()
    }.getOrDefault(emptyMap())

    fun docker(action: String, id: String) = exec("docker $action ${q(id)} 2>&1", 60000)
    fun dockerLogs(id: String) = exec("docker logs --tail 300 ${q(id)} 2>&1")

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
