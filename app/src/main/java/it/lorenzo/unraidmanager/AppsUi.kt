package it.lorenzo.unraidmanager

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage

private val plain = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri)

@Composable
private fun AppIcon(url: String) {
    Box(Modifier.size(44.dp)) {
        if (url.isNotBlank()) AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else Icon(Icons.Default.Apps, null, Modifier.fillMaxSize().padding(6.dp))
    }
}

/** Catalogo Community Applications: ricerca, categorie, dettaglio e installazione. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppsTab(vm: MainVM) {
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<String?>(null) }
    val server = vm.info?.version.orEmpty()
    val usable = remember(vm.apps, server) { if (server.isEmpty()) vm.apps else vm.apps.filter { it.fits(server) } }
    // le categorie con pochissime voci sono errori di battitura nel catalogo
    val categories = remember(usable) { usable.flatMap { it.categories }.groupingBy { it }.eachCount().filter { it.value >= 20 }.keys.sorted() }
    val shown = remember(usable, query, category) {
        val q = query.trim().lowercase()
        usable.filter { a ->
            (category == null || category in a.categories) &&
                (q.isEmpty() || q in a.name.lowercase() || q in a.author.lowercase() || q in a.repository.lowercase() || q in a.overview.lowercase())
        }.sortedByDescending { q.isNotEmpty() && q in it.name.lowercase() }
    }
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), singleLine = true,
            placeholder = { Text(tr("Cerca tra ${usable.size} app", "Search ${usable.size} apps")) },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Default.Close, tr("Cancella", "Clear")) } },
        )
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(category == null, { category = null }, { Text(tr("Tutte", "All")) })
            categories.forEach { c -> FilterChip(category == c, { category = c }, { Text(c) }) }
        }
        PullToRefreshBox(vm.loading, { vm.loadApps(force = true) }, Modifier.fillMaxSize(), indicator = {}) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (shown.isEmpty()) item {
                    Text(
                        if (vm.loading) tr("Scarico il catalogo (circa 24 MB)...", "Downloading the catalog (about 24 MB)...")
                        else if (vm.apps.isEmpty()) tr("Catalogo non caricato: trascina in basso per riprovare.", "Catalog not loaded: pull down to retry.")
                        else tr("Nessun risultato.", "No results."),
                    )
                }
                items(shown, key = { it.key }) { a ->
                    Card(Modifier.fillMaxWidth().clickable { vm.appDetail = a }) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            AppIcon(a.icon)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(a.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOfNotNull(a.author.ifEmpty { null }, if (a.plugin) "Plugin" else null, if (a.official) tr("Immagine ufficiale", "Official image") else null).joinToString("  ·  "), fontSize = 12.sp, color = UnraidOrange, maxLines = 1)
                                Text(a.overview, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
    vm.appDetail?.let { AppInstaller(vm, it) }
}

/** Scheda dell'app a tutto schermo, con le impostazioni da controllare prima di installare. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppInstaller(vm: MainVM, app: App) {
    var name by remember(app) { mutableStateOf(Catalog.containerName(app.name)) }
    val values = remember(app) { mutableStateListOf<String>().apply { addAll(app.fields.map { f -> f.initial.ifEmpty { if (f.type == "path" && f.attr("Target") == "/config") "/mnt/user/appdata/" + Catalog.containerName(app.name) else "" } }) } }
    var advanced by remember(app) { mutableStateOf(false) }
    var more by remember(app) { mutableStateOf(false) }
    var confirm by remember(app) { mutableStateOf(false) }
    val taken = !app.plugin && vm.containers.any { it.name.equals(name, ignoreCase = true) }
    val missing = app.fields.indices.any { app.fields[it].required && values[it].isBlank() }
    val ready = app.plugin || (name.isNotEmpty() && !taken && !missing)
    Dialog({ vm.appDetail = null }, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ vm.appDetail = null }) { Icon(Icons.Default.Close, tr("Chiudi", "Close")) }
                    Text(app.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    UnraidButton(tr("Installa", "Install"), enabled = ready) { confirm = true }
                }
                HorizontalDivider()
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(app.icon)
                        Spacer(Modifier.width(10.dp))
                        Text(if (app.plugin) app.author else app.repository, fontSize = 12.sp)
                    }
                    Text(app.overview, Modifier.clickable { more = !more }, fontSize = 13.sp, maxLines = if (more) Int.MAX_VALUE else 5, overflow = TextOverflow.Ellipsis)
                    if (app.warning.isNotEmpty()) Text(app.warning, color = UnraidOrange, fontSize = 13.sp)
                    app.meta["Requires"]?.takeIf { it.isNotEmpty() }?.let { Text(tr("Richiede: ", "Requires: ") + it, color = UnraidOrange, fontSize = 13.sp) }
                    if (app.plugin) {
                        Text(tr("Un plugin ha il controllo completo del server: installa solo quelli di cui ti fidi.", "A plugin has full control of the server: only install ones you trust."), fontSize = 12.sp)
                        return@Column
                    }
                    OutlinedTextField(name, { name = Catalog.containerName(it) }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = plain,
                        label = { Text(tr("Nome del container", "Container name")) }, isError = taken,
                        supportingText = { if (taken) Text(tr("Esiste già un container con questo nome", "A container with this name already exists")) })
                    // cose che danno più potere al container: sempre in vista
                    Text(tr("Rete: ", "Network: ") + app.meta["Network"], fontSize = 12.sp)
                    if (app.meta["Privileged"] == "true") Text(tr("Attenzione: chiede la modalità privilegiata (accesso completo al server).", "Warning: asks for privileged mode (full access to the server)."), color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    app.meta["ExtraParams"]?.takeIf { it.isNotEmpty() }?.let { Text(tr("Parametri extra: ", "Extra parameters: ") + it, fontSize = 12.sp) }
                    app.meta["PostArgs"]?.takeIf { it.isNotEmpty() }?.let { Text(tr("Argomenti: ", "Arguments: ") + it, fontSize = 12.sp) }
                    if (app.fields.any { it.advanced }) Row(Modifier.fillMaxWidth().clickable { advanced = !advanced }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(advanced, { advanced = it }); Text(tr("Mostra le voci avanzate", "Show advanced entries"))
                    }
                    app.fields.forEachIndexed { i, f ->
                        if (f.type !in setOf("port", "path", "variable", "label", "device") || (f.advanced && !advanced && !f.required && f.type != "path")) return@forEachIndexed
                        val title = f.attr("Name").ifEmpty { f.attr("Target") } + if (f.required) " *" else ""
                        val hint = f.attr("Description").replace("[br]", " ").replace(Regex("<[^>]*>"), "")
                        if (f.options.isNotEmpty()) {
                            Column {
                                Text(title, fontSize = 13.sp)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    f.options.forEach { o -> FilterChip(values[i] == o, { values[i] = o }, { Text(o) }) }
                                }
                                if (hint.isNotEmpty()) Text(hint, fontSize = 12.sp)
                            }
                        } else {
                            OutlinedTextField(
                                values[i], { values[i] = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(title) },
                                supportingText = { Text((if (f.type == "port") "→ ${f.attr("Target")}/${f.attr("Mode").ifEmpty { "tcp" }}   " else if (f.type == "path") "→ ${f.attr("Target")}   " else "") + hint) },
                                visualTransformation = if (f.secret) PasswordVisualTransformation() else VisualTransformation.None,
                                keyboardOptions = if (f.secret) plain.copy(keyboardType = KeyboardType.Password) else plain,
                            )
                        }
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(tr("Installare ${app.name}?", "Install ${app.name}?")) },
        text = { Text(if (app.plugin) app.pluginUrl else tr("Scarica ${app.repository} e crea il container $name.", "Downloads ${app.repository} and creates the container $name.")) },
        confirmButton = { TextButton({ confirm = false; vm.installApp(app, name, values.toList()) }) { Text(tr("Installa", "Install")) } },
        dismissButton = { TextButton({ confirm = false }) { Text(tr("Annulla", "Cancel")) } },
    )
}
