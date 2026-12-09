package it.lorenzo.unraidmanager

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private val plain = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri)

/** Un comando su tutti i container, con quelli a cui si applica. */
private data class Bulk(val action: String, val button: String, val question: String, val list: List<Container>)

/** I comandi in fondo alla pagina Docker di Unraid; qui stanno sopra la lista. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DockerCommands(vm: MainVM) {
    var ask by remember { mutableStateOf<Bulk?>(null) }
    var updateAll by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    val all = vm.containers
    val free = vm.working == null
    val outdated = all.count { it.updatable }
    val bulk = listOf(
        Bulk("start", tr("Avvia tutti", "Start all"), tr("Avviare tutti i container fermi?", "Start all stopped containers?"), all.filter { !it.running && !it.paused }),
        Bulk("stop", tr("Ferma tutti", "Stop all"), tr("Fermare tutti i container?", "Stop all containers?"), all.filter { it.running || it.paused }),
        Bulk("pause", tr("Pausa tutti", "Pause all"), tr("Mettere in pausa tutti i container?", "Pause all containers?"), all.filter { it.running }),
        Bulk("unpause", tr("Riprendi tutti", "Resume all"), tr("Riprendere i container in pausa?", "Resume paused containers?"), all.filter { it.paused }),
    )
    Column {
        // due tasti per riga, larghi uguali; "Aggiungi" da solo in fondo
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            bulk.take(2).forEach { b -> UnraidButton(b.button, Modifier.weight(1f), enabled = free && b.list.isNotEmpty(), small = true) { ask = b } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            bulk.drop(2).forEach { b -> UnraidButton(b.button, Modifier.weight(1f), enabled = free && b.list.isNotEmpty(), small = true) { ask = b } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            UnraidButton(tr("Cerca aggiornamenti", "Check updates"), Modifier.weight(1f), enabled = free, small = true) { vm.checkDockerUpdates() }
            UnraidButton(tr("Aggiorna tutto", "Update all") + if (outdated > 0) " ($outdated)" else "", Modifier.weight(1f), enabled = free && outdated > 0, small = true) { updateAll = true }
        }
        UnraidButton(tr("Aggiungi container", "Add container"), Modifier.fillMaxWidth(), enabled = free, small = true) { adding = true }
        vm.working?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("In corso: ", "Working: ") + it, Modifier.weight(1f).padding(vertical = 8.dp), fontSize = 13.sp, color = UnraidOrange)
                if (vm.progressTitle != null) TextButton({ vm.progressOpen = true }) { Text(tr("Dettagli", "Details")) }
            }
        }
    }
    ask?.let { b ->
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text(b.question) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    b.list.sortedBy { it.name.lowercase() }.forEach { Text("•  ${it.name}") }
                    if ((b.action == "stop" || b.action == "pause") && b.list.any { "tailscale" in it.image.lowercase() }) {
                        Text(tr("Attenzione: c'è Tailscale. Se sei collegato tramite lui, la connessione cade e da fuori casa non rientri.",
                            "Warning: Tailscale is included. If you are connected through it, the connection drops and you cannot get back in from outside."),
                            Modifier.padding(top = 8.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = { TextButton({ vm.dockerAll(b.action, b.list); ask = null }, enabled = free) { Text(b.button + " (${b.list.size})") } },
            dismissButton = { TextButton({ ask = null }) { Text(tr("Annulla", "Cancel")) } },
        )
    }
    if (updateAll) UpdateDialog(vm, all = true) { updateAll = false }
    if (adding) NewContainer(vm) { adding = false }
}

/** Una porta, cartella, variabile o dispositivo del nuovo container. */
private data class NewField(val type: String, val target: String = "", val value: String = "", val mode: String = "")

/** Come "Add Container" di Unraid: si scrive tutto a mano e Unraid crea template e container. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewContainer(vm: MainVM, onClose: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var image by remember { mutableStateOf("") }
    var network by remember { mutableStateOf("bridge") }
    var ip by remember { mutableStateOf("") }
    var privileged by remember { mutableStateOf(false) }
    var webui by remember { mutableStateOf("") }
    var icon by remember { mutableStateOf("") }
    var extra by remember { mutableStateOf("") }
    var post by remember { mutableStateOf("") }
    val fields = remember { mutableStateListOf<NewField>() }
    var networks by remember { mutableStateOf(listOf("bridge", "host", "none")) }
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.dockerNetworks { if (it.isNotEmpty()) networks = it } }
    val custom = network !in listOf("bridge", "host", "none") && !network.startsWith("container:")
    val taken = vm.containers.any { it.name.equals(name, ignoreCase = true) }
    // un dispositivo ha solo il percorso sul server, il resto vuole anche il nome dentro al container
    val incomplete = fields.any { if (it.type == "Device") it.value.isBlank() else it.target.isBlank() }
    val ready = name.isNotEmpty() && image.isNotBlank() && !taken && !incomplete && vm.working == null

    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClose) { Icon(Icons.Default.Close, tr("Chiudi", "Close")) }
                    Text(tr("Nuovo container", "New container"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    UnraidButton(tr("Crea", "Create"), enabled = ready) { confirm = true }
                }
                HorizontalDivider()
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).imePadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = Catalog.containerName(it) }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = plain,
                        label = { Text(tr("Nome", "Name")) }, isError = taken,
                        supportingText = { if (taken) Text(tr("Esiste già un container con questo nome", "A container with this name already exists")) })
                    OutlinedTextField(image, { image = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = plain,
                        label = { Text(tr("Immagine (repository)", "Image (repository)")) }, placeholder = { Text("lscr.io/linuxserver/nginx:latest") })
                    Text(tr("Rete", "Network"), fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        networks.forEach { n -> FilterChip(network == n, { network = n }, { Text(n) }) }
                    }
                    if (custom) OutlinedTextField(ip, { ip = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = plain,
                        label = { Text(tr("IP fisso (facoltativo)", "Fixed IP (optional)")) })

                    fields.forEachIndexed { i, f -> FieldCard(f, { fields[i] = it }, { fields.removeAt(i) }) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        UnraidButton("+ " + tr("Porta", "Port")) { fields.add(NewField("Port", mode = "tcp")) }
                        UnraidButton("+ " + tr("Cartella", "Path")) { fields.add(NewField("Path", value = "/mnt/user/appdata/$name", mode = "rw")) }
                        UnraidButton("+ " + tr("Variabile", "Variable")) { fields.add(NewField("Variable")) }
                        UnraidButton("+ " + tr("Dispositivo", "Device")) { fields.add(NewField("Device")) }
                    }

                    OutlinedTextField(webui, { webui = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = plain,
                        label = { Text(tr("Indirizzo WebUI (facoltativo)", "WebUI address (optional)")) }, placeholder = { Text("http://[IP]:[PORT:80]/") })
                    OutlinedTextField(icon, { icon = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = plain,
                        label = { Text(tr("Indirizzo dell'icona (facoltativo)", "Icon address (optional)")) })
                    OutlinedTextField(extra, { extra = it }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = plain,
                        label = { Text(tr("Parametri extra (facoltativo)", "Extra parameters (optional)")) }, placeholder = { Text("--restart=unless-stopped") })
                    OutlinedTextField(post, { post = it }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = plain,
                        label = { Text(tr("Argomenti dopo l'immagine (facoltativo)", "Post arguments (optional)")) })
                    Row(Modifier.fillMaxWidth().clickable { privileged = !privileged }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(privileged, { privileged = it }); Text(tr("Modalità privilegiata", "Privileged mode"))
                    }
                    if (privileged) Text(tr("Il container avrà accesso completo al server.", "The container will have full access to the server."), color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(tr("Creare $name?", "Create $name?")) },
        text = { Text(tr("Scarica $image e crea il container $name.", "Downloads $image and creates the container $name.")) },
        confirmButton = {
            TextButton({
                confirm = false
                val meta = buildMap {
                    put("Repository", image); put("Network", network); put("Shell", "sh"); put("Privileged", privileged.toString())
                    put("WebUI", webui); put("ExtraParams", extra.trim()); put("PostArgs", post.trim())
                    if (custom && ip.isNotEmpty()) put("MyIP", ip)
                }
                val configs = fields.map { f ->
                    val label = f.target.ifEmpty { f.value }
                    AppField(mapOf("Name" to label, "Target" to f.target.trim(), "Default" to "", "Mode" to f.mode, "Description" to "",
                        "Type" to f.type, "Display" to "always", "Required" to "false", "Mask" to "false"), f.value)
                }
                val app = App(name, "", "", icon, emptyList(), 0, false, "", "", "", "", meta, configs)
                vm.installApp(app, name, fields.map { it.value.trim() })
                onClose()
            }) { Text(tr("Crea", "Create")) }
        },
        dismissButton = { TextButton({ confirm = false }) { Text(tr("Annulla", "Cancel")) } },
    )
}

@Composable
private fun FieldCard(f: NewField, change: (NewField) -> Unit, remove: () -> Unit) {
    val title = when (f.type) {
        "Port" -> tr("Porta", "Port")
        "Path" -> tr("Cartella", "Path")
        "Variable" -> tr("Variabile", "Variable")
        else -> tr("Dispositivo", "Device")
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                IconButton(remove) { Icon(Icons.Default.Delete, tr("Togli", "Remove")) }
            }
            if (f.type != "Device") OutlinedTextField(f.target, { change(f.copy(target = it.trim())) }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = plain,
                label = { Text(when (f.type) {
                    "Port" -> tr("Porta nel container", "Container port")
                    "Path" -> tr("Percorso nel container", "Container path")
                    else -> tr("Nome della variabile", "Variable name")
                }) })
            OutlinedTextField(f.value, { change(f.copy(value = it)) }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = plain,
                label = { Text(when (f.type) {
                    "Port" -> tr("Porta sul server", "Server port")
                    "Path" -> tr("Percorso sul server", "Server path")
                    "Variable" -> tr("Valore", "Value")
                    else -> tr("Dispositivo (es. /dev/dri)", "Device (e.g. /dev/dri)")
                }) })
            val modes = when (f.type) { "Port" -> listOf("tcp", "udp"); "Path" -> listOf("rw", "ro"); else -> emptyList() }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                modes.forEach { m -> FilterChip(f.mode == m, { change(f.copy(mode = m)) }, { Text(m) }) }
            }
        }
    }
}
