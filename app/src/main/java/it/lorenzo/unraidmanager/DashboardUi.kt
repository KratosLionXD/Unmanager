package it.lorenzo.unraidmanager

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private fun space(kb: Long) = if (kb >= 1_073_741_824L) "%.1f TB".format(kb / 1073741824.0) else "${kb / 1048576} GB"

private fun uptime(sec: Long): String {
    val d = sec / 86400; val h = sec % 86400 / 3600; val m = sec % 3600 / 60
    val days = if (d > 0) "$d ${tr("g", "d")} " else ""
    return tr("Acceso da ", "Up ") + "$days$h h $m min"
}

private fun parityName(action: String): String {
    val w = action.split(' ')
    return when (w.first()) {
        "recon" -> if (w.getOrNull(1) == "P") tr("Sincronizzazione parità", "Parity sync") else tr("Ricostruzione dati", "Data rebuild")
        "clear" -> tr("Azzeramento disco", "Disk clear")
        else -> tr("Controllo parità", "Parity check")
    }
}

@Composable
private fun TileCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontWeight = FontWeight.Bold, color = UnraidOrange)
            content()
        }
    }
}

@Composable
private fun Meter(label: String, value: String, pct: Int) {
    Row(Modifier.fillMaxWidth()) { Text(label, Modifier.weight(1f)); Text(value) }
    AnimBar(pct / 100f, Modifier.fillMaxWidth())
}

/** Conferma di "Aggiorna tutto" ([all]) oppure scelta di cosa aggiornare. I plugin solo dove richiesti. */
@Composable
fun UpdateDialog(vm: MainVM, all: Boolean, withPlugins: Boolean = false, onClose: () -> Unit) {
    val containers = vm.containers.filter { it.updatable }.sortedBy { it.name.lowercase() }
    val plugins = if (withPlugins) vm.plugins.filter { it.updatable } else emptyList()
    val picked = remember { mutableStateListOf<String>() }
    // la chiave distingue un container e un plugin con lo stesso nome
    val chosenContainers = containers.filter { all || "c:${it.name}" in picked }
    val chosenPlugins = plugins.filter { all || "p:${it.file}" in picked }
    val count = chosenContainers.size + chosenPlugins.size

    @Composable
    fun entry(key: String, name: String) {
        if (all) Text("•  $name")
        else Row(Modifier.fillMaxWidth().clickable { if (!picked.remove(key)) picked.add(key) }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(key in picked, { if (it) picked.add(key) else picked.remove(key) })
            Text(name)
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (all) tr("Aggiornare tutto?", "Update all?") else tr("Cosa aggiornare?", "What to update?")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (plugins.isNotEmpty() && containers.isNotEmpty()) Text("Container", style = MaterialTheme.typography.titleSmall)
                containers.forEach { entry("c:${it.name}", it.name) }
                if (plugins.isNotEmpty()) Text("Plugin", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
                plugins.forEach { entry("p:${it.file}", it.name) }
                if (chosenContainers.isNotEmpty()) Text(tr("Ogni container viene riavviato durante l'aggiornamento.", "Each container restarts while updating."), Modifier.padding(top = 8.dp), fontSize = 12.sp)
                if (chosenContainers.any { "tailscale" in it.image.lowercase() } || chosenPlugins.any { "tailscale" in it.file.lowercase() }) {
                    Text(tr("Attenzione: se sei collegato tramite Tailscale, aggiornandolo cade la connessione.", "Warning: if you are connected through Tailscale, updating it drops the connection."),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton({ vm.updateContainers(chosenContainers, chosenPlugins); onClose() }, enabled = count > 0 && vm.working == null) {
                Text(tr("Aggiorna", "Update") + " ($count)")
            }
        },
        dismissButton = { TextButton(onClose) { Text(tr("Annulla", "Cancel")) } },
    )
}

/** La scheda Server: riquadri scelti dall'utente, aggiornati ogni 5 secondi finché è visibile. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeTab(vm: MainVM, onOpenDisk: (String) -> Unit) {
    val i = vm.info
    var confirm by remember { mutableStateOf<Boolean?>(null) }
    var customize by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Service?>(null) }
    var choose by remember { mutableStateOf(false) }
    var updateAll by remember { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        // i due giri sono separati: un servizio lento non deve fermare il resto
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch { while (true) { delay(5000); vm.pollInfo() } }
            launch { while (true) { vm.pollServices(); delay(5000) } }
        }
    }
    val canOpen = Tab.Files.name !in vm.hiddenTabs
    PullBox(vm, { vm.refreshInfo() }) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (i == null) { item { Text(tr("Caricamento...", "Loading...")) }; return@LazyColumn }
            item(key = "head") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(i.name.ifEmpty { vm.saved.host }, style = MaterialTheme.typography.titleLarge)
                        if (vm.stale) Text(tr("Dati non aggiornati: il server non risponde", "Data is stale: the server is not responding"), color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    }
                    TextButton({ customize = true }) {
                        Icon(Icons.Default.Tune, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr("Personalizza", "Customize"))
                    }
                }
            }
            val shown = vm.tiles.filter { it !in vm.hiddenTiles && (it != Tile.Ups.name || i.ups != null) }
            items(shown, key = { it }) { key ->
                val tile = Tile.entries.firstOrNull { it.name == key }
                if (tile == null) vm.services.firstOrNull { it.key == key }?.let { s -> ServiceCard(s, vm.serviceData[s.id]) { editing = s } }
                else when (tile) {
                    Tile.System -> TileCard(tile.label) {
                        Text("Unraid ${i.version}")
                        Text(uptime(i.uptimeSec))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            UnraidButton(tr("Riavvia", "Reboot")) { confirm = true }
                            UnraidButton(tr("Spegni", "Shut down")) { confirm = false }
                        }
                    }
                    Tile.CpuRam -> TileCard(tile.label) {
                        if (i.cpuName.isNotEmpty()) Text(i.cpuName, fontSize = 12.sp)
                        Meter("CPU (${i.cores} thread)", "${i.cpuPct}%", i.cpuPct)
                        Meter("RAM", "${i.memText}  (${i.memPct}%)", i.memPct)
                        Text(tr("Carico", "Load") + ": ${i.load}", fontSize = 12.sp)
                    }
                    Tile.Network -> TileCard(tile.label) {
                        if (i.nics.isEmpty()) Text(tr("Nessun indirizzo trovato", "No address found"))
                        i.nics.forEach { n ->
                            Row(Modifier.fillMaxWidth()) { Text(n.name, Modifier.weight(1f)); Text(n.ip) }
                            Text("↓ ${speed(n.rx)}    ↑ ${speed(n.tx)}", fontSize = 13.sp)
                        }
                        i.links.forEach { l ->
                            val speed = if (!l.up) tr("scollegata", "disconnected") else if (l.mbit <= 0) tr("collegata", "connected")
                            else if (l.mbit >= 1000) "${"%.1f".format(l.mbit / 1000.0).removeSuffix(",0").removeSuffix(".0")} Gb/s" else "${l.mbit} Mb/s"
                            Text(tr("Scheda ", "Adapter ") + "${l.name}: $speed", fontSize = 12.sp)
                        }
                        if (i.gateway.isNotEmpty()) Text("Gateway: ${i.gateway}", fontSize = 12.sp)
                    }
                    Tile.Array -> TileCard(tile.label) {
                        Text("Array: ${i.arrayState}")
                        val p = i.parity
                        if (p.runningPct != null) Meter(parityName(p.action), "${p.runningPct}%", p.runningPct)
                        else if (p.lastEnd > 0 && i.arrayDisks.any { it.name.startsWith("parity") }) {
                            val date = DateFormat.getDateInstance(DateFormat.MEDIUM, Locale(L.lang)).format(Date(p.lastEnd * 1000))
                            val result = when (p.lastExit) {
                                0 -> tr("${p.lastErrors} errori", "${p.lastErrors} errors")
                                -4 -> tr("annullato", "canceled")
                                else -> tr("non riuscito (codice ${p.lastExit})", "failed (code ${p.lastExit})")
                            }
                            Text(tr("Ultimo controllo parità: ", "Last parity check: ") + "$date, $result", fontSize = 13.sp,
                                color = if (p.lastExit != 0 || p.lastErrors > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        }
                        i.arrayDisks.forEach { d ->
                            val data = d.pct != null
                            val bad = d.status != "DISK_OK" || d.errors > 0
                            Column(Modifier.fillMaxWidth().then(if (data && canOpen) Modifier.clickable { onOpenDisk("/mnt/${d.name}") } else Modifier).padding(top = 6.dp)) {
                                Row(Modifier.fillMaxWidth()) {
                                    Text(d.name, Modifier.weight(1f))
                                    Text(d.temp?.let { "$it °C" } ?: if (d.spunDown) tr("in standby", "spun down") else "—")
                                }
                                if (data) {
                                    Text("${d.pct}% " + tr("usato", "used") + ", ${space(d.freeKb)} " + tr("liberi", "free"), fontSize = 12.sp)
                                    AnimBar(d.pct!! / 100f, Modifier.fillMaxWidth())
                                }
                                if (bad) Text(listOfNotNull(d.status.takeIf { it != "DISK_OK" }, if (d.errors > 0) tr("${d.errors} errori di lettura", "${d.errors} read errors") else null).joinToString(" · "),
                                    fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    Tile.Disks -> TileCard(tile.label) {
                        i.disks.forEach { d ->
                            Column(Modifier.fillMaxWidth().then(if (canOpen) Modifier.clickable { onOpenDisk(d.mount) } else Modifier).padding(vertical = 4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(d.mount)
                                        Text("${d.used} / ${d.size} (${d.pct}%)" + (d.temp?.let { "  ·  $it °C" } ?: ""), fontSize = 12.sp)
                                    }
                                    if (canOpen) Icon(Icons.Default.ChevronRight, tr("Apri", "Open"))
                                }
                                AnimBar(d.pct / 100f, Modifier.fillMaxWidth().padding(top = 4.dp))
                            }
                        }
                    }
                    Tile.Ups -> i.ups?.let { u ->
                        TileCard(tile.label) {
                            if (u.model.isNotEmpty()) Text(u.model, fontSize = 12.sp)
                            Text(if (u.onBattery) tr("A BATTERIA", "ON BATTERY") + " (${u.status})" else tr("Stato", "Status") + ": ${u.status}",
                                color = if (u.onBattery) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                            u.charge?.let { Meter(tr("Batteria", "Battery"), "$it%", it) }
                            u.load?.let { l -> Meter(tr("Carico", "Load"), "$l%" + (u.watts?.let { w -> "  (≈ ${w * l / 100} W)" } ?: ""), l) }
                            u.minutes?.let { Text(tr("Autonomia stimata: $it min", "Estimated runtime: $it min")) }
                        }
                    }
                    Tile.Docker -> TileCard(tile.label) {
                        val c = vm.containers
                        if (c.isEmpty()) Text("—")
                        else Text(tr("${c.count { it.running }} container attivi, ${c.count { !it.running }} fermi", "${c.count { it.running }} containers running, ${c.count { !it.running }} stopped"))
                        val containers = c.count { it.updatable }
                        val plugins = vm.plugins.count { it.updatable }
                        listOf(
                            containers to tr("Container da aggiornare: $containers", "Container updates: $containers"),
                            plugins to tr("Plugin da aggiornare: $plugins", "Plugin updates: $plugins"),
                        ).forEach { (n, text) ->
                            if (n > 0) Row(Modifier.fillMaxWidth().clickable { choose = true }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(text, Modifier.weight(1f), color = UnraidOrange)
                                Icon(Icons.Default.ChevronRight, tr("Scegli", "Choose"))
                            }
                        }
                        if (containers + plugins > 0) UnraidButton(tr("Aggiorna tutto", "Update all"), enabled = vm.working == null) { updateAll = true }
                    }
                    Tile.Sensors -> TileCard(tile.label) {
                        if (i.sensors.isEmpty()) Text(tr("Nessun sensore trovato (in Unraid serve il plugin Dynamix System Temperature).", "No sensors found (on Unraid install the Dynamix System Temperature plugin)."), fontSize = 13.sp)
                        i.sensors.forEach { Row(Modifier.fillMaxWidth()) { Text(it.name, Modifier.weight(1f), fontSize = 13.sp); Text(it.value, fontSize = 13.sp) } }
                    }
                }
            }
            item(key = "add") {
                TextButton({ adding = true }, Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr("Aggiungi servizio", "Add service"))
                }
            }
        }
    }
    if (customize) AlertDialog(
        onDismissRequest = { customize = false },
        title = { Text(tr("Personalizza", "Customize")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val keys = vm.tiles
                keys.forEachIndexed { index, t ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(t !in vm.hiddenTiles, { vm.showTile(t, it) })
                        val label = Tile.entries.firstOrNull { it.name == t }?.label ?: vm.services.firstOrNull { it.key == t }?.name.orEmpty()
                        Text(label, Modifier.weight(1f), fontSize = 14.sp)
                        IconButton({ vm.moveTile(t, -1) }, Modifier.size(36.dp), enabled = index > 0) { Icon(Icons.Default.KeyboardArrowUp, tr("Su", "Up")) }
                        IconButton({ vm.moveTile(t, 1) }, Modifier.size(36.dp), enabled = index < keys.size - 1) { Icon(Icons.Default.KeyboardArrowDown, tr("Giù", "Down")) }
                    }
                }
                Text(tr("Il riquadro UPS compare solo se il server ne ha uno.", "The UPS tile only appears if the server has one."), fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton({ customize = false }) { Text(tr("Chiudi", "Close")) } },
    )
    if (choose || updateAll) UpdateDialog(vm, all = updateAll, withPlugins = true) { choose = false; updateAll = false }
    if (adding) ServiceForm(vm, null) { adding = false }
    editing?.let { s -> ServiceForm(vm, s) { editing = null } }
    confirm?.let { reboot ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (reboot) tr("Riavviare il server?", "Reboot the server?") else tr("Spegnere il server?", "Shut down the server?")) },
            text = { Text(tr("L'operazione interrompe VM, Docker e condivisioni.", "This stops VMs, Docker and shares.")) },
            confirmButton = { TextButton({ vm.power(reboot); confirm = null }) { Text(tr("Conferma", "Confirm")) } },
            dismissButton = { TextButton({ confirm = null }) { Text(tr("Annulla", "Cancel")) } },
        )
    }
}
