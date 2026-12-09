package it.lorenzo.unraidmanager

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
fun ServiceCard(service: Service, state: ServiceState?, onEdit: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(service.name, Modifier.weight(1f), fontWeight = FontWeight.Bold, color = UnraidOrange)
                IconButton(onEdit, Modifier.size(28.dp)) { Icon(Icons.Default.Edit, tr("Configura", "Configure"), Modifier.size(18.dp)) }
            }
            if (!service.ready) {
                Text(
                    if (service.type == ServiceType.Qbittorrent) tr("Trovato sul server: manca l'accesso.", "Found on the server: sign-in needed.")
                    else tr("Trovato sul server: manca la chiave API.", "Found on the server: API key needed."),
                    fontSize = 13.sp,
                )
                UnraidButton(tr("Configura", "Configure")) { onEdit() }
                return@Column
            }
            state?.error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
            val data = state?.data
            if (data == null) { if (state?.error == null) Text(tr("Caricamento...", "Loading...")) }
            else {
                data.summary.forEach { Text(it, fontSize = 13.sp) }
                data.rows.forEach { r ->
                    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                        Text(r.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        Text(r.detail, fontSize = 12.sp)
                        r.progress?.let { AnimBar(it / 100f, Modifier.fillMaxWidth().padding(top = 3.dp)) }
                    }
                }
            }
        }
    }
}

private val plain = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri)

/** Aggiunta o modifica di un servizio. [existing] nullo = nuovo. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ServiceForm(vm: MainVM, existing: Service?, onClose: () -> Unit) {
    var type by remember { mutableStateOf(existing?.type ?: ServiceType.Jellyfin) }
    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var url by remember { mutableStateOf(existing?.url.orEmpty()) }
    var user by remember { mutableStateOf(existing?.user.orEmpty()) }
    var secret by remember { mutableStateOf(existing?.secret.orEmpty()) }
    var visible by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<List<Service>>(emptyList()) }
    var note by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun fill(s: Service) {
        url = s.url
        // il nome si propone solo se è vuoto; con più container uguali si aggiunge quello del container
        if (name.isBlank() || found.any { name == "${s.type.title} (${it.id})" }) name = if (found.size > 1) "${s.type.title} (${s.id})" else s.type.title
        if (s.user.isNotEmpty()) user = s.user
        if (s.secret.isNotEmpty()) secret = s.secret // non si cancella quello già scritto
        note = tr("Preso dal container ${s.id}: ", "Taken from container ${s.id}: ") + when {
            s.secret.isNotEmpty() -> tr("indirizzo e accesso.", "address and sign-in.")
            s.type == ServiceType.Transmission -> tr("indirizzo. Il container non indica una password.", "address. The container sets no password.")
            else -> tr("solo l'indirizzo, il resto va scritto a mano.", "address only, type the rest by hand.")
        }
    }
    fun autofill() {
        val wanted = type
        searching = true; note = ""; found = emptyList()
        scope.launch {
            try {
                val list = vm.findServices(wanted)
                if (wanted == type) {
                    found = list
                    val first = list.firstOrNull { it.id == existing?.id } ?: list.firstOrNull()
                    if (first == null) note = tr("Nessun container ${wanted.title} trovato sul server.", "No ${wanted.title} container found on the server.") else fill(first)
                }
            } catch (e: Exception) {
                note = tr("Ricerca non riuscita: ", "Search failed: ") + e.message
            }
            searching = false
        }
    }
    val apiKey = type == ServiceType.Jellyfin || type == ServiceType.Syncthing
    val valid = runCatching { java.net.URL(url.trim()).host.isNotEmpty() }.getOrDefault(false) && (!apiKey || secret.isNotBlank())
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (existing == null) tr("Aggiungi servizio", "Add service") else existing.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (existing == null) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ServiceType.entries.forEach { t ->
                        FilterChip(type == t, { type = t; name = ""; url = ""; user = ""; secret = ""; found = emptyList(); note = "" }, { Text(t.title) })
                    }
                }
                UnraidButton(if (searching) tr("Cerco...", "Searching...") else tr("Compila automatico", "Fill automatically"), enabled = !searching) { autofill() }
                if (found.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    found.forEach { s -> FilterChip(url == s.url, { fill(s) }, { Text(s.id) }) }
                }
                if (note.isNotEmpty()) Text(note, fontSize = 12.sp, color = UnraidOrange)
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("Nome", "Name")) })
                OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = plain,
                    label = { Text(tr("Indirizzo", "Address")) }, placeholder = { Text("http://localhost:${type.port}") }, supportingText = { Text(tr("localhost = il tuo server", "localhost = your server")) })
                if (!apiKey) OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = plain, label = { Text(tr("Utente", "User")) })
                OutlinedTextField(
                    secret, { secret = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(if (apiKey) tr("Chiave API", "API key") else "Password") },
                    keyboardOptions = plain.copy(keyboardType = KeyboardType.Password),
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { IconButton({ visible = !visible }) { Icon(if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility, tr("Mostra", "Show")) } },
                )
                val help = when (type) {
                    ServiceType.Jellyfin -> tr("La chiave si crea in Jellyfin: Dashboard → API Keys.", "Create the key in Jellyfin: Dashboard → API Keys.")
                    ServiceType.Syncthing -> tr("La chiave è nella GUI di Syncthing: Azioni → Impostazioni.", "The key is in the Syncthing GUI: Actions → Settings.")
                    else -> tr("Sono quelli della sua pagina web. Vuoti se non chiede accesso.", "Same as its web page. Leave empty if it needs none.")
                }
                Text(help, fontSize = 12.sp)
                if (existing != null) TextButton({ vm.removeService(existing); onClose() }) { Text(tr("Rimuovi questo riquadro", "Remove this tile"), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton({
                vm.saveService(Service(existing?.id ?: "m${System.currentTimeMillis()}", type, name.trim().ifEmpty { type.title }, url.trim(), user.trim(), secret.trim(), ready = true))
                onClose()
            }, enabled = valid) { Text(tr("Salva", "Save")) }
        },
        dismissButton = { TextButton(onClose) { Text(tr("Annulla", "Cancel")) } },
    )
}
