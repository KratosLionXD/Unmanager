package it.lorenzo.unraidmanager

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import org.json.JSONObject

/** Una cartella del plugin FolderView; [position] è il posto che ha nella pagina Docker di Unraid. */
data class Folder(val id: String, val name: String, val icon: String, val position: Int, val plugin: String)

object Folders {
    /** Etichette con cui un container può chiedere di stare in una cartella (valore = nome della cartella). */
    val LABELS = listOf("folder.view", "folder.view2", "folder.view3")

    /** Le cartelle del plugin installato (se c'è) e l'ordine della pagina Docker. */
    const val COMMAND = "echo @@FOLD; for p in /var/log/plugins/folder.view*.plg; do [ -e \"\$p\" ] || continue; d=\$(basename \"\$p\" .plg); " +
        "f=/boot/config/plugins/\$d/docker.json; [ -s \"\$f\" ] && { echo \"@@DIR|\$d\"; cat \"\$f\"; echo; }; done; " +
        "echo @@PREFS; cat /boot/config/plugins/dockerMan/userprefs.cfg 2>/dev/null"

    /**
     * Mette ogni container nella sua cartella, con le stesse regole del plugin: elenco scelto a mano,
     * espressione regolare sul nome, etichetta. Chi è già preso da una cartella non passa a un'altra.
     */
    fun assign(containers: List<Container>, labels: Map<String, Map<String, String>>, output: String): List<Container> {
        // nel file dell'ordine i valori sono nomi di container oppure "folder-<id>"
        val order = Regex("=\"(.*)\"").findAll(output.substringAfter("@@PREFS", "")).map { it.groupValues[1] }.toList()
        val blocks = output.substringAfter("@@FOLD", "").substringBefore("@@PREFS").split("@@DIR|").drop(1)
        for (block in blocks) {
            val label = block.substringBefore('\n').trim()
            val json = runCatching { JSONObject(block.substringAfter('\n').trim()) }.getOrNull() ?: continue
            // come il plugin: prima le cartelle non ancora in ordine, poi le altre al loro posto
            val ids = json.keys().asSequence().toList().sortedBy { order.indexOf("folder-$it") }
            if (ids.isEmpty()) continue
            val taken = HashMap<String, Folder>()
            ids.forEach { id ->
                val o = json.optJSONObject(id) ?: return@forEach
                val folder = Folder(id, o.optString("name"), o.optString("icon"), order.indexOf("folder-$id"), label)
                val listed = o.optJSONArray("containers")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                val regex = o.optString("regex").takeIf { it.isNotEmpty() }?.let { runCatching { Regex(it) }.getOrNull() }
                containers.forEach { ct ->
                    if (ct.name !in taken && (ct.name in listed || regex?.containsMatchIn(ct.name) == true || labels[ct.name]?.get(label) == folder.name)) taken[ct.name] = folder
                }
            }
            return containers.map { it.copy(folder = taken[it.name]) }
        }
        return containers
    }
}

/** Intestazione di una cartella: si tocca per aprirla; il menu ha i comandi del tasto destro della versione web. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FolderCard(vm: MainVM, folder: Folder) {
    val inside = vm.containers.filter { it.folder?.id == folder.id }
    val open = folder.id in vm.openFolders
    var menu by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<Command?>(null) }
    var edit by remember { mutableStateOf<List<String>?>(null) }
    var remove by remember { mutableStateOf(false) }
    val outdated = inside.filter { it.updatable }
    val commands = listOf(
        Command("start", tr("Avvia", "Start"), Icons.Default.PlayArrow, inside.filter { !it.running && !it.paused }),
        Command("stop", tr("Ferma", "Stop"), Icons.Default.Stop, inside.filter { it.running || it.paused }),
        Command("pause", tr("Metti in pausa", "Pause"), Icons.Default.Pause, inside.filter { it.running }),
        Command("unpause", tr("Riprendi", "Resume"), Icons.Default.PlayCircle, inside.filter { it.paused }),
        Command("restart", tr("Riavvia", "Restart"), Icons.Default.RestartAlt, inside),
        Command("update", tr("Aggiorna", "Update"), Icons.Default.SystemUpdateAlt, outdated),
        Command("force", tr("Forza aggiornamento", "Force update"), Icons.Default.CloudDownload, inside.filter { it.template }),
    )
    Card(Modifier.fillMaxWidth().clickable { vm.toggleFolder(folder.id) }) {
        Column(Modifier.padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp)) {
                if (folder.icon.startsWith("http")) AsyncImage(folder.icon, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                else Icon(Icons.Default.Folder, null, Modifier.fillMaxSize().padding(4.dp), tint = UnraidOrange)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(folder.name, style = MaterialTheme.typography.titleMedium)
                Text(tr("${inside.count { it.running }} di ${inside.size} attivi", "${inside.count { it.running }} of ${inside.size} running"), fontSize = 12.sp)
                if (outdated.isNotEmpty()) Text(tr("Da aggiornare: ${outdated.size}", "Updates: ${outdated.size}"), fontSize = 12.sp, color = UnraidOrange)
            }
            Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, if (open) tr("Chiudi", "Close") else tr("Apri", "Open"))
            Box {
                IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, tr("Comandi della cartella", "Folder commands")) }
                DropdownMenu(menu, { menu = false }) {
                    commands.filter { it.list.isNotEmpty() }.forEach { c ->
                        DropdownMenuItem({ Text(c.label) }, { menu = false; ask = c }, leadingIcon = { Icon(c.icon, null) }, enabled = vm.working == null)
                    }
                    HorizontalDivider()
                    DropdownMenuItem({ Text(tr("Modifica cartella", "Edit folder")) }, { menu = false; vm.folderMembers(folder) { edit = it } }, leadingIcon = { Icon(Icons.Default.Edit, null) })
                    DropdownMenuItem({ Text(tr("Rimuovi cartella", "Remove folder")) }, { menu = false; remove = true }, leadingIcon = { Icon(Icons.Default.Delete, null) })
                }
            }
        }
        // anteprima a cartella chiusa: solo le icone, col pallino di stato su ognuna
        if (!open) FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            inside.sortedBy { it.name.lowercase() }.forEach { ct ->
                Box(Modifier.size(32.dp)) {
                    if (ct.icon.isNotBlank()) AsyncImage(ct.icon, ct.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    else Icon(Icons.Default.ViewInAr, ct.name, Modifier.fillMaxSize().padding(3.dp))
                    // verde attivo, giallo in pausa, grigio fermo
                    val dot = when { ct.paused -> Color(0xFFFFC107); ct.running -> Color(0xFF4CAF50); else -> Color.Gray }
                    Box(Modifier.align(Alignment.BottomEnd).offset(3.dp, 3.dp).size(11.dp)
                        .background(MaterialTheme.colorScheme.surface, CircleShape).padding(1.5.dp).background(dot, CircleShape))
                }
            }
        }
        }
    }
    ask?.let { c ->
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text("${c.label}: ${folder.name}?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    c.list.sortedBy { it.name.lowercase() }.forEach { Text("•  ${it.name}") }
                    if (c.action !in listOf("start", "unpause") && c.list.any { "tailscale" in it.image.lowercase() }) {
                        Text(tr("Attenzione: se sei collegato tramite Tailscale cade la connessione.", "Warning: if you are connected through Tailscale the connection drops."),
                            Modifier.padding(top = 8.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton({ if (c.action == "update" || c.action == "force") vm.updateContainers(c.list) else vm.dockerAll(c.action, c.list); ask = null }, enabled = vm.working == null) {
                    Text("${c.label} (${c.list.size})")
                }
            },
            dismissButton = { TextButton({ ask = null }) { Text(tr("Annulla", "Cancel")) } },
        )
    }
    edit?.let { listed -> EditFolder(vm, folder, listed) { edit = null } }
    if (remove) AlertDialog(
        onDismissRequest = { remove = false },
        title = { Text(tr("Rimuovere la cartella ${folder.name}?", "Remove the folder ${folder.name}?")) },
        text = { Text(tr("Si toglie solo la cartella: i container restano. Vale anche per la GUI di Unraid.", "Only the folder is removed: containers stay. This applies to the Unraid web UI too.")) },
        confirmButton = { TextButton({ vm.removeFolder(folder); remove = false }) { Text(tr("Rimuovi", "Remove")) } },
        dismissButton = { TextButton({ remove = false }) { Text(tr("Annulla", "Cancel")) } },
    )
}

private data class Command(val action: String, val label: String, val icon: ImageVector, val list: List<Container>)

/** Nome e container della cartella. [listed] sono quelli scelti a mano, gli unici che si possono togliere. */
@Composable
private fun EditFolder(vm: MainVM, folder: Folder, listed: List<String>, onClose: () -> Unit) {
    var name by remember { mutableStateOf(folder.name) }
    val picked = remember { mutableStateListOf<String>().apply { addAll(listed) } }
    // come la GUI: quelli già in un'altra cartella non si possono scegliere
    val choices = vm.containers.filter { it.folder == null || it.folder.id == folder.id }.sortedBy { it.name.lowercase() }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(tr("Modifica cartella", "Edit folder")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("Nome", "Name")) })
                choices.forEach { ct ->
                    // dentro senza essere in elenco = ci sta per una regola (nome o etichetta) impostata nel plugin
                    val rule = ct.folder?.id == folder.id && ct.name !in listed
                    Row(Modifier.fillMaxWidth().clickable(enabled = !rule) { if (!picked.remove(ct.name)) picked.add(ct.name) }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(rule || ct.name in picked, { if (it) picked.add(ct.name) else picked.remove(ct.name) }, enabled = !rule)
                        Text(if (rule) ct.name + tr(" (da regola)", " (by rule)") else ct.name)
                    }
                }
            }
        },
        confirmButton = { TextButton({ vm.saveFolder(folder, name.trim(), picked.toList()); onClose() }, enabled = name.isNotBlank()) { Text(tr("Salva", "Save")) } },
        dismissButton = { TextButton(onClose) { Text(tr("Annulla", "Cancel")) } },
    )
}
