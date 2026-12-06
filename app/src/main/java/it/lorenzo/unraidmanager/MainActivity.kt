package it.lorenzo.unraidmanager

import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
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
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    private val vm: MainVM by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = androidx.compose.ui.graphics.Color(0xFFFF8C2F))) {
                Surface(Modifier.fillMaxSize()) { Root(vm) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Root(vm: MainVM) {
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(vm.message) { vm.message?.let { snack.showSnackbar(it); vm.message = null } }
    Scaffold(snackbarHost = { SnackbarHost(snack) }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            if (vm.connected) MainScreen(vm) else ConnectScreen(vm)
            if (vm.loading || vm.connecting) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
        }
    }
}

@Composable
fun ConnectScreen(vm: MainVM) {
    var host by remember { mutableStateOf(vm.saved.host) }
    var port by remember { mutableStateOf(vm.saved.port.toString()) }
    var user by remember { mutableStateOf(vm.saved.user) }
    var pass by remember { mutableStateOf(vm.saved.password) }
    var key by remember { mutableStateOf(vm.saved.key) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Spacer(Modifier.height(24.dp))
        Text("Unraid Manager", style = MaterialTheme.typography.headlineMedium)
        Text("Connessione via SSH: funziona con qualsiasi versione di Unraid. Abilita SSH in Impostazioni → Management Access.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(host, { host = it.trim() }, label = { Text("IP o hostname (es. 192.168.1.10)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(user, { user = it.trim() }, label = { Text("Utente") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(port, { port = it.filter(Char::isDigit) }, label = { Text("Porta") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.width(100.dp))
        }
        OutlinedTextField(pass, { pass = it }, label = { Text("Password (o passphrase della chiave)") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(key, { key = it }, label = { Text("Chiave privata PEM (opzionale)") }, minLines = 3, maxLines = 5, modifier = Modifier.fillMaxWidth())
        Button(
            onClick = { vm.connect(Server(host, port.toIntOrNull() ?: 22, user.ifBlank { "root" }, pass, key)) },
            enabled = host.isNotBlank() && !vm.connecting, modifier = Modifier.fillMaxWidth(),
        ) { Text(if (vm.connecting) "Connessione..." else "Connetti") }
    }
}

private enum class Tab(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Home("Server", Icons.Default.Dns), Docker("Docker", Icons.Default.ViewInAr), Vm("VM", Icons.Default.Computer),
    Files("File", Icons.Default.Folder), Term("Terminale", Icons.Default.Terminal),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: MainVM) {
    var tab by remember { mutableStateOf(Tab.Home) }
    LaunchedEffect(tab) {
        when (tab) { Tab.Home -> vm.refreshInfo(); Tab.Docker -> vm.refreshDocker(); Tab.Vm -> vm.refreshVms(); Tab.Files -> vm.refreshFiles(); else -> {} }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(tab.label) },
                actions = {
                    IconButton({ when (tab) { Tab.Home -> vm.refreshInfo(); Tab.Docker -> vm.refreshDocker(); Tab.Vm -> vm.refreshVms(); Tab.Files -> vm.refreshFiles(); else -> {} } }) {
                        Icon(Icons.Default.Refresh, "Aggiorna")
                    }
                    IconButton({ vm.disconnect() }) { Icon(Icons.Default.Logout, "Esci") }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach {
                    NavigationBarItem(tab == it, { tab = it }, { Icon(it.icon, it.label) }, label = { Text(it.label, fontSize = 10.sp, maxLines = 1) })
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                Tab.Home -> HomeTab(vm); Tab.Docker -> DockerTab(vm); Tab.Vm -> VmTab(vm)
                Tab.Files -> FilesTab(vm); Tab.Term -> TermTab(vm)
            }
        }
    }
}

@Composable
fun HomeTab(vm: MainVM) {
    val i = vm.info
    var confirm by remember { mutableStateOf<Boolean?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (i == null) { item { Text("Caricamento...") }; return@LazyColumn }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(vm.saved.host, style = MaterialTheme.typography.titleLarge)
                    Text("Unraid ${i.version}")
                    Text("Array: ${i.arrayState}")
                    Text(i.uptime)
                    Text("Carico: ${i.load}")
                    Spacer(Modifier.height(8.dp))
                    Text("RAM ${i.memText}")
                    LinearProgressIndicator(progress = { i.memPct / 100f }, Modifier.fillMaxWidth())
                }
            }
        }
        items(i.disks) { d ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("${d.mount}  —  ${d.used} / ${d.size} (${d.pct}%)")
                    LinearProgressIndicator(progress = { d.pct / 100f }, Modifier.fillMaxWidth().padding(top = 6.dp))
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton({ confirm = true }) { Text("Riavvia") }
                OutlinedButton({ confirm = false }) { Text("Spegni") }
            }
        }
    }
    confirm?.let { reboot ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (reboot) "Riavviare il server?" else "Spegnere il server?") },
            text = { Text("I container e le VM verranno fermati.") },
            confirmButton = { TextButton({ vm.power(reboot); confirm = null }) { Text("Conferma") } },
            dismissButton = { TextButton({ confirm = null }) { Text("Annulla") } },
        )
    }
}

@Composable
fun DockerTab(vm: MainVM) {
    var rm by remember { mutableStateOf<Container?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (vm.containers.isEmpty()) item { Text(if (vm.loading) "Caricamento..." else "Nessun container (o Docker non attivo).") }
        items(vm.containers, key = { it.id }) { ct ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Circle, null, Modifier.size(12.dp),
                            tint = when { ct.paused -> androidx.compose.ui.graphics.Color(0xFFFFC107); ct.running -> androidx.compose.ui.graphics.Color(0xFF4CAF50); else -> androidx.compose.ui.graphics.Color.Gray })
                        Spacer(Modifier.width(8.dp))
                        Text(ct.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (ct.cpu.isNotEmpty()) Text("${ct.cpu} · ${ct.mem}", fontSize = 12.sp)
                    }
                    Text(ct.image, fontSize = 12.sp)
                    Text(ct.status, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                        if (ct.running || ct.paused) {
                            IconButton({ vm.docker("stop", ct) }) { Icon(Icons.Default.Stop, "Stop") }
                            IconButton({ vm.docker("restart", ct) }) { Icon(Icons.Default.RestartAlt, "Riavvia") }
                            IconButton({ vm.docker(if (ct.paused) "unpause" else "pause", ct) }) {
                                Icon(if (ct.paused) Icons.Default.PlayArrow else Icons.Default.Pause, "Pausa")
                            }
                        } else IconButton({ vm.docker("start", ct) }) { Icon(Icons.Default.PlayArrow, "Avvia") }
                        IconButton({ vm.showLogs(ct) }) { Icon(Icons.Default.Description, "Log") }
                        IconButton({ rm = ct }) { Icon(Icons.Default.Delete, "Rimuovi") }
                    }
                }
            }
        }
    }
    rm?.let { ct ->
        AlertDialog(
            onDismissRequest = { rm = null },
            title = { Text("Rimuovere ${ct.name}?") },
            text = { Text("Il container verrà fermato e rimosso (i dati in /mnt non vengono toccati).") },
            confirmButton = { TextButton({ vm.docker("rm -f", ct); rm = null }) { Text("Rimuovi") } },
            dismissButton = { TextButton({ rm = null }) { Text("Annulla") } },
        )
    }
    vm.logTitle?.let { t ->
        AlertDialog(
            onDismissRequest = { vm.closeLogs() },
            title = { Text("Log: $t") },
            text = {
                Box(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                    Text(vm.logText, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                }
            },
            confirmButton = { TextButton({ vm.closeLogs() }) { Text("Chiudi") } },
        )
    }
}

@Composable
fun VmTab(vm: MainVM) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (vm.vms.isEmpty()) item { Text(if (vm.loading) "Caricamento..." else "Nessuna VM (o il servizio VM è disattivato).") }
        items(vm.vms, key = { it.name }) { v ->
            val on = v.state.startsWith("running")
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text(v.name, style = MaterialTheme.typography.titleMedium); Text(v.state, fontSize = 12.sp) }
                    if (on) {
                        IconButton({ vm.vm("shutdown", v) }) { Icon(Icons.Default.PowerSettingsNew, "Arresta") }
                        IconButton({ vm.vm("destroy", v) }) { Icon(Icons.Default.Stop, "Forza spegnimento") }
                    } else IconButton({ vm.vm("start", v) }) { Icon(Icons.Default.PlayArrow, "Avvia") }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesTab(vm: MainVM) {
    val ctx = LocalContext.current
    var sel by remember { mutableStateOf<RemoteFile?>(null) }
    var ask by remember { mutableStateOf<String?>(null) } // "mkdir" | "rename"
    var del by remember { mutableStateOf<RemoteFile?>(null) }
    var pendingDownload by remember { mutableStateOf<RemoteFile?>(null) }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        uri?.let { u -> pendingDownload?.let { vm.download(it, u) } }
    }
    val pickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            val name = ctx.contentResolver.query(it, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(android.provider.OpenableColumns.DISPLAY_NAME)) else null
            } ?: "upload"
            vm.upload(it, name)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ vm.up() }, enabled = vm.path != "/") { Icon(Icons.Default.ArrowUpward, "Su") }
            Text(vm.path, Modifier.weight(1f).horizontalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 1)
            IconButton({ ask = "mkdir" }) { Icon(Icons.Default.CreateNewFolder, "Nuova cartella") }
            IconButton({ pickLauncher.launch(arrayOf("*/*")) }) { Icon(Icons.Default.Upload, "Carica") }
        }
        HorizontalDivider()
        LazyColumn(Modifier.fillMaxSize()) {
            items(vm.files, key = { it.path }) { f ->
                ListItem(
                    headlineContent = { Text(f.name, maxLines = 1) },
                    supportingContent = {
                        Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(f.mtime)) +
                            if (f.isDir) "" else "  ·  " + Formatter.formatShortFileSize(ctx, f.size))
                    },
                    leadingContent = { Icon(if (f.isDir) Icons.Default.Folder else Icons.Default.InsertDriveFile, null) },
                    trailingContent = { IconButton({ sel = f }) { Icon(Icons.Default.MoreVert, "Azioni") } },
                    modifier = Modifier.clickable { if (f.isDir) vm.refreshFiles(f.path) else sel = f },
                )
            }
        }
    }
    sel?.let { f ->
        AlertDialog(
            onDismissRequest = { sel = null },
            title = { Text(f.name) },
            text = {
                Column {
                    if (!f.isDir) TextButton({ pendingDownload = f; saveLauncher.launch(f.name); sel = null }) { Text("Scarica") }
                    TextButton({ ask = "rename" }) { Text("Rinomina") }
                    TextButton({ del = f; sel = null }) { Text("Elimina") }
                }
            },
            confirmButton = { TextButton({ sel = null }) { Text("Chiudi") } },
        )
    }
    ask?.let { kind ->
        var text by remember { mutableStateOf(if (kind == "rename") sel?.name ?: "" else "") }
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text(if (kind == "mkdir") "Nuova cartella" else "Rinomina") },
            text = { OutlinedTextField(text, { text = it }, singleLine = true) },
            confirmButton = {
                TextButton({
                    if (kind == "mkdir") vm.mkdir(text) else sel?.let { vm.rename(it, text) }
                    ask = null; sel = null
                }, enabled = text.isNotBlank() && '/' !in text) { Text("OK") }
            },
            dismissButton = { TextButton({ ask = null }) { Text("Annulla") } },
        )
    }
    del?.let { f ->
        AlertDialog(
            onDismissRequest = { del = null },
            title = { Text("Eliminare ${f.name}?") },
            text = { Text("Eliminazione definitiva${if (f.isDir) " di cartella e contenuto" else ""}: non si può annullare.") },
            confirmButton = { TextButton({ vm.delete(f); del = null }) { Text("Elimina") } },
            dismissButton = { TextButton({ del = null }) { Text("Annulla") } },
        )
    }
}

@Composable
fun TermTab(vm: MainVM) {
    var cmd by remember { mutableStateOf("") }
    val scroll = rememberScrollState()
    LaunchedEffect(vm.term.size) { scroll.animateScrollTo(scroll.maxValue) }
    Column(Modifier.fillMaxSize().padding(8.dp)) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
            vm.term.forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(cmd, { cmd = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("comando") })
            IconButton({ if (cmd.isNotBlank()) { vm.run(cmd); cmd = "" } }) { Icon(Icons.Default.Send, "Esegui") }
        }
    }
}
