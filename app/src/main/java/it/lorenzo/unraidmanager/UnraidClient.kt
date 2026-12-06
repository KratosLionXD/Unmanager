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

    fun exec(cmd: String, timeoutMs: Int = 30000): String {
        val ch = live().openChannel("exec") as ChannelExec
        ch.setCommand(cmd)
        val out = ByteArrayOutputStream()
        ch.setErrStream(out)
        val input = ch.inputStream
        ch.connect(10000)
        val buf = ByteArray(8192)
        val deadline = System.currentTimeMillis() + timeoutMs
        try {
            while (true) {
                while (input.available() > 0) {
                    val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n)
                }
                if (ch.isClosed && input.available() == 0) break
                if (System.currentTimeMillis() > deadline) { out.write("\n[timeout]".toByteArray()); break }
                Thread.sleep(30)
            }
        } finally { ch.disconnect() }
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
                "df -hP /mnt/user /mnt/cache /boot 2>/dev/null",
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
        val disks = part(5).lines().drop(1).mapNotNull {
            val c = it.trim().split(Regex("\\s+"))
            if (c.size < 6) null else DiskUse(c[5], c[1], c[2], c[4].trimEnd('%').toIntOrNull() ?: 0)
        }
        return SysInfo(
            version, part(1), part(2).split(" ").take(3).joinToString(" "),
            (used * 100 / total).toInt(), "%.1f / %.1f GB".format(used / 1048576.0, total / 1048576.0),
            arr, disks,
        )
    }

    fun power(reboot: Boolean) { exec(if (reboot) "nohup sh -c 'sleep 1; reboot' >/dev/null 2>&1 &" else "nohup sh -c 'sleep 1; poweroff' >/dev/null 2>&1 &") }

    // ---------- Docker ----------
    fun containers(): List<Container> {
        val list = exec("docker ps -a --format '{{json .}}'").lines().filter { it.startsWith("{") }.map {
            val j = JSONObject(it)
            Container(j.optString("ID"), j.optString("Names"), j.optString("Image"), j.optString("State"), j.optString("Status"))
        }
        val stats = runCatching {
            exec("docker stats --no-stream --format '{{json .}}'", 20000).lines().filter { it.startsWith("{") }
                .associate { val j = JSONObject(it); j.optString("ID") to (j.optString("CPUPerc") to j.optString("MemUsage").substringBefore(" /")) }
        }.getOrDefault(emptyMap())
        return list.map { c -> stats[c.id]?.let { c.copy(cpu = it.first, mem = it.second) } ?: c }
            .sortedWith(compareByDescending<Container> { it.running }.thenBy { it.name.lowercase() })
    }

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
}
