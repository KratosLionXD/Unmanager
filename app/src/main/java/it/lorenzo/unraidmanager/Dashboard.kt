package it.lorenzo.unraidmanager

/** I riquadri della scheda Server: si possono nascondere e riordinare. */
enum class Tile(private val it: String, private val en: String) {
    System("Sistema", "System"), CpuRam("CPU e RAM", "CPU and RAM"), Network("Rete", "Network"),
    Array("Array e parità", "Array and parity"), Disks("Dischi", "Disks"), Ups("UPS", "UPS"),
    Docker("Docker e plugin", "Docker and plugins"), Sensors("Temperature e ventole", "Temperatures and fans");

    val label get() = tr(it, en)
}

data class DiskUse(val mount: String, val size: String, val used: String, val pct: Int, val temp: Int? = null)
data class Nic(val name: String, val ip: String, val rx: Long, val tx: Long)
data class Link(val name: String, val up: Boolean, val mbit: Int)
/** Un disco dell'array (parità o dati). */
data class ArrayDisk(val name: String, val temp: Int?, val spunDown: Boolean, val status: String, val errors: Long, val pct: Int?, val freeKb: Long)
data class Parity(
    val action: String, val runningPct: Int?,
    val lastEnd: Long, val lastErrors: Long, val lastExit: Int,
)
data class Ups(val model: String, val status: String, val onBattery: Boolean, val charge: Int?, val minutes: Int?, val load: Int?, val watts: Int?)
data class Sensor(val name: String, val value: String)

data class SysInfo(
    val name: String, val version: String, val uptimeSec: Long, val load: String,
    val cpuPct: Int, val cores: Int, val cpuName: String,
    val memPct: Int, val memText: String,
    val nics: List<Nic>, val links: List<Link>, val gateway: String,
    val arrayState: String, val arrayDisks: List<ArrayDisk>, val parity: Parity,
    val disks: List<DiskUse>, val ups: Ups?, val sensors: List<Sensor>,
)

/** Un solo comando per tutto: le sezioni sono separate da righe "@@NOME". */
object SysCommand {
    fun build(sensors: Boolean) =
        "s() { echo; echo \"@@\$1\"; }; V=/var/local/emhttp/var.ini; " +
            "s VER; cat /etc/unraid-version; s UP; cat /proc/uptime; s LOAD; cat /proc/loadavg; " +
            "s CORES; nproc; s CPUNAME; grep -m1 'model name' /proc/cpuinfo; " +
            "s CPU1; head -n 1 /proc/stat; s NET1; cat /proc/net/dev; sleep 1; s CPU2; head -n 1 /proc/stat; s NET2; cat /proc/net/dev; " +
            "s MEM; grep -E 'MemTotal|MemAvailable' /proc/meminfo; " +
            "s IP; ip -o -4 addr show 2>/dev/null; s GW; ip route show default 2>/dev/null; " +
            "s LINK; for i in /sys/class/net/*; do [ -e \$i/device ] && echo \"\${i##*/} \$(cat \$i/operstate 2>/dev/null) \$(cat \$i/speed 2>/dev/null)\"; done; " +
            // solo le chiavi che servono: var.ini contiene anche dati riservati
            "s VAR; grep -E '^(NAME|mdState|fsState|mdResyncPos|mdResyncSize|mdResyncAction|sbSynced2|sbSyncErrs|sbSyncExit)=' \$V; " +
            "s DISKS; cat /var/local/emhttp/disks.ini 2>/dev/null; s DF; df -hP 2>/dev/null; " +
            "s APC; [ -f /var/run/apcupsd.pid ] && timeout 5 /sbin/apcaccess 2>/dev/null; " +
            "s NUT; command -v upsc >/dev/null 2>&1 && { u=\$(timeout 5 upsc -l 2>/dev/null | head -n 1); [ -n \"\$u\" ] && timeout 5 upsc \"\$u\" 2>/dev/null; }; " +
            (if (sensors) "s SENS; sensors -A 2>/dev/null; " else "") + "true"

    private fun sections(raw: String): Map<String, List<String>> {
        val out = HashMap<String, MutableList<String>>()
        var current: MutableList<String>? = null
        for (line in raw.lines()) {
            if (line.startsWith("@@")) current = ArrayList<String>().also { out[line.substring(2).trim()] = it }
            else if (line.isNotBlank()) current?.add(line.trimEnd())
        }
        return out
    }

    private val spaces = Regex("[ \t]+")
    private fun unquote(s: String) = s.trim().removeSurrounding("\"")

    /** disks.ini: una sezione ["nome"] per disco, righe chiave="valore". */
    private fun ini(lines: List<String>): List<Map<String, String>> {
        val out = ArrayList<MutableMap<String, String>>()
        for (l in lines) {
            if (l.startsWith("[")) out.add(mutableMapOf("section" to unquote(l.trim().removeSurrounding("[", "]"))))
            else if ('=' in l) out.lastOrNull()?.put(l.substringBefore('=').trim(), unquote(l.substringAfter('=')))
        }
        return out
    }

    // "chiave: valore" (apcaccess e upsc)
    private fun pairs(lines: List<String>) = lines.filter { ':' in it }.associate { it.substringBefore(':').trim() to it.substringAfter(':').trim() }

    // il primo numero di "100.0 Percent"
    private fun number(s: String?) = s?.trim()?.substringBefore(' ')?.toDoubleOrNull()?.toInt()

    private fun ups(apc: Map<String, String>, nut: Map<String, String>): Ups? {
        if (apc.containsKey("STATUS")) {
            val st = apc.getValue("STATUS")
            return Ups(apc["MODEL"].orEmpty(), st, "ONBATT" in st, number(apc["BCHARGE"]), number(apc["TIMELEFT"]), number(apc["LOADPCT"]), number(apc["NOMPOWER"]))
        }
        val st = nut["ups.status"] ?: return null
        return Ups(
            nut["ups.model"] ?: nut["device.model"].orEmpty(), st, "OB" in st.split(' '),
            number(nut["battery.charge"]), number(nut["battery.runtime"])?.let { it / 60 }, number(nut["ups.load"]), number(nut["ups.realpower.nominal"]),
        )
    }

    private fun cpuTimes(line: String?): Pair<Long, Long> {
        val n = line.orEmpty().split(spaces).drop(1).mapNotNull { it.toLongOrNull() }
        if (n.size < 5) return 0L to 0L
        return n.take(8).sum() to n[3] + n[4] // totale, fermo (idle + iowait)
    }

    private fun traffic(lines: List<String>) = lines.filter { ':' in it }.associate {
        val n = it.substringAfter(':').trim().split(spaces)
        it.substringBefore(':').trim() to ((n.getOrNull(0)?.toLongOrNull() ?: 0L) to (n.getOrNull(8)?.toLongOrNull() ?: 0L))
    }

    fun parse(raw: String): SysInfo {
        val s = sections(raw)
        fun part(k: String) = s[k].orEmpty()
        fun first(k: String) = part(k).firstOrNull()?.trim().orEmpty()

        val (total1, idle1) = cpuTimes(part("CPU1").firstOrNull())
        val (total2, idle2) = cpuTimes(part("CPU2").firstOrNull())
        val dt = total2 - total1
        val cpu = if (dt > 0) ((dt - (idle2 - idle1)) * 100 / dt).toInt().coerceIn(0, 100) else 0

        val mem = part("MEM").associate { it.substringBefore(':') to (it.substringAfter(':').filter(Char::isDigit).toLongOrNull() ?: 0L) }
        val memTotal = mem["MemTotal"] ?: 1L
        val memUsed = memTotal - (mem["MemAvailable"] ?: 0L)

        val before = traffic(part("NET1")); val after = traffic(part("NET2"))
        val hidden = Regex("^(lo|docker|veth|br-|virbr|shim-|vhost).*")
        val nics = part("IP").mapNotNull { l ->
            val f = l.trim().split(spaces)
            if (f.size < 4 || f[2] != "inet" || hidden.matches(f[1])) return@mapNotNull null
            val a = after[f[1]]; val b = before[f[1]]
            Nic(f[1], f[3].substringBefore('/'), if (a != null && b != null) (a.first - b.first).coerceAtLeast(0) else 0,
                if (a != null && b != null) (a.second - b.second).coerceAtLeast(0) else 0)
        }
        val links = part("LINK").map { l ->
            val f = l.trim().split(spaces)
            Link(f[0], f.getOrNull(1) == "up", f.getOrNull(2)?.toIntOrNull() ?: 0)
        }

        val vars = part("VAR").filter { '=' in it }.associate { it.substringBefore('=') to unquote(it.substringAfter('=')) }
        val size = vars["mdResyncSize"]?.toLongOrNull() ?: 0L
        val pos = vars["mdResyncPos"]?.toLongOrNull() ?: 0L
        val parity = Parity(
            vars["mdResyncAction"].orEmpty(), if (pos > 0 && size > 0) (pos * 100 / size).toInt().coerceIn(0, 100) else null,
            vars["sbSynced2"]?.toLongOrNull() ?: 0, vars["sbSyncErrs"]?.toLongOrNull() ?: 0, vars["sbSyncExit"]?.toIntOrNull() ?: 0,
        )

        val all = ini(part("DISKS"))
        fun temp(d: Map<String, String>) = d["temp"]?.toIntOrNull() // "*" = nessuna lettura
        // slot vuoti esclusi: nessun dispositivo, oppure stato che finisce per _NP
        val arrayDisks = all.filter { (it["type"] == "Parity" || it["type"] == "Data") && !it["device"].isNullOrEmpty() && it["status"]?.endsWith("_NP") != true }.map { d ->
            val fs = d["fsSize"]?.toLongOrNull() ?: 0L
            val free = d["fsFree"]?.toLongOrNull() ?: 0L
            ArrayDisk(
                d["name"] ?: d.getValue("section"), temp(d), d["spundown"] in setOf("1", "true", "yes", "on"), d["status"].orEmpty(),
                d["numErrors"]?.toLongOrNull() ?: 0, if (fs > 0) (100 - 100 * free / fs).toInt() else null, free,
            )
        }
        val pools = all.filter { it["type"] == "Cache" }.associateBy { "/mnt/" + (it["name"] ?: it.getValue("section")) }
        val flash = all.firstOrNull { it["name"] == "flash" || it["section"] == "flash" }
        val disks = part("DF").drop(1).mapNotNull {
            val c = it.trim().split(spaces)
            if (c.size < 6) return@mapNotNull null
            val m = c[5]
            DiskUse(m, c[1], c[2], c[4].trimEnd('%').toIntOrNull() ?: 0, (if (m == "/boot") flash else pools[m])?.let(::temp))
        }.filter { it.mount in setOf("/mnt/user", "/mnt/cache", "/boot") || it.mount in pools || it.mount.startsWith("/mnt/disks/") }
            .sortedWith(compareBy({ it.mount.startsWith("/mnt/disks/") }, { it.mount != "/mnt/user" }, { it.mount }))

        val temperature = Regex("^([^:]+):\\s+\\+?(-?[0-9.]+)\\s*°?\\s*C\\b.*")
        val fan = Regex("^([^:]+):\\s+([0-9]+)\\s+RPM.*")
        val sensors = part("SENS").mapNotNull { l ->
            temperature.matchEntire(l)?.let { Sensor(it.groupValues[1].trim(), "${it.groupValues[2]} °C") }
                ?: fan.matchEntire(l)?.let { Sensor(it.groupValues[1].trim(), "${it.groupValues[2]} RPM") }
        }

        return SysInfo(
            vars["NAME"].orEmpty(),
            Regex("\"([^\"]+)\"").find(first("VER"))?.groupValues?.get(1) ?: first("VER").ifEmpty { "?" },
            first("UP").substringBefore(' ').toDoubleOrNull()?.toLong() ?: 0,
            first("LOAD").split(" ").take(3).joinToString(" "),
            cpu, first("CORES").toIntOrNull() ?: 0, first("CPUNAME").substringAfter(':').trim().replace(spaces, " "),
            (memUsed * 100 / memTotal).toInt(), "%.1f / %.1f GB".format(memUsed / 1048576.0, memTotal / 1048576.0),
            nics, links, first("GW").substringAfter("via ", "").substringBefore(' '),
            vars["mdState"] ?: vars["fsState"] ?: "?", arrayDisks, parity,
            disks, ups(pairs(part("APC")), pairs(part("NUT"))), sensors,
        )
    }
}
