package it.lorenzo.unraidmanager

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalView
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    private val vm: MainVM by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // a tutto schermo su ogni versione di Android, così l'aspetto è identico a quello di Android 15
        enableEdgeToEdge(navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent {
            val dark = when (vm.theme) { "dark" -> true; "light" -> false; else -> androidx.compose.foundation.isSystemInDarkTheme() }
            // intestazione nera da connesso: icone di stato chiare
            val view = LocalView.current
            val darkIcons = !dark && !vm.connected // letto qui, così un cambio di stato aggiorna le icone
            SideEffect { WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = darkIcons }
            UnraidTheme(dark) { Surface(Modifier.fillMaxSize()) { Root(vm) } }
        }
    }
}

@Composable
fun Root(vm: MainVM) {
    val ctx = LocalContext.current
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(vm.message) { vm.message?.let { snack.showSnackbar(it); vm.message = null } }
    LaunchedEffect(vm.external) {
        vm.external?.let { e ->
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(e.uri, e.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try { ctx.startActivity(i) } catch (_: Exception) { vm.message = tr("Nessuna app può aprire questo file", "No app can open this file") }
            vm.external = null
        }
    }
    vm.update?.let { u ->
        AlertDialog(
            onDismissRequest = { vm.update = null },
            title = { Text(tr("Nuova versione ${u.version}", "New version ${u.version}")) },
            text = { Text(tr("È disponibile un aggiornamento di Unmanager (hai la ${vm.version}). Dopo il download Android chiede conferma per installarlo.", "An Unmanager update is available (you have ${vm.version}). After the download Android asks you to confirm the installation.")) },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton({ vm.installUpdate() }) { Text(tr("Aggiorna ora", "Update now")) }
                    TextButton({ vm.update = null }) { Text(tr("Più tardi", "Later")) }
                    TextButton({ vm.changeAutoUpdate(false); vm.update = null }) { Text(tr("Non ricordarmelo più", "Don't remind me again")) }
                }
            },
        )
    }
    // Nessun margine di sistema qui: lo applicano già le barre delle schermate interne (altrimenti si somma due volte)
    Scaffold(snackbarHost = { SnackbarHost(snack, Modifier.navigationBarsPadding()) }, contentWindowInsets = WindowInsets(0, 0, 0, 0)) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            val busy = vm.loading || vm.connecting || vm.downloading || vm.working != null
            CompositionLocalProvider(LocalBusy provides busy) { if (vm.connected) MainScreen(vm) else ConnectScreen(vm) }
            // da connessi si anima la riga dell'intestazione; nell'accesso non c'è intestazione
            if (busy && !vm.connected) LinearProgressIndicator(Modifier.fillMaxWidth().statusBarsPadding().align(Alignment.TopCenter))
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
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Spacer(Modifier.height(24.dp))
        Text("Unmanager", style = MaterialTheme.typography.headlineMedium)
        Text(
            tr("Connessione via SSH: funziona con qualsiasi versione di Unraid. Abilita SSH in Impostazioni → Management Access.",
                "Connects over SSH: works with any Unraid version. Enable SSH in Settings → Management Access."),
            style = MaterialTheme.typography.bodySmall,
        )
        // niente correzione automatica né suggerimenti: altrimenti il punto diventa uno spazio e la tastiera memorizza la password
        val plain = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri)
        var showPass by remember { mutableStateOf(false) }
        OutlinedTextField(host, { host = it.trim() }, label = { Text(tr("IP o hostname (es. 192.168.1.10)", "IP or hostname (e.g. 192.168.1.10)")) }, singleLine = true,
            keyboardOptions = plain, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(user, { user = it.trim() }, label = { Text(tr("Utente", "User")) }, singleLine = true,
                keyboardOptions = plain.copy(keyboardType = KeyboardType.Ascii), modifier = Modifier.weight(1f))
            OutlinedTextField(port, { port = it.filter(Char::isDigit) }, label = { Text(tr("Porta", "Port")) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.width(100.dp))
        }
        OutlinedTextField(pass, { pass = it }, label = { Text(tr("Password (o passphrase della chiave)", "Password (or key passphrase)")) }, singleLine = true,
            visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = plain.copy(keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton({ showPass = !showPass }) {
                    Icon(if (showPass) Icons.Default.VisibilityOff else Icons.Default.Visibility, tr("Mostra/nascondi password", "Show/hide password"))
                }
            },
            modifier = Modifier.fillMaxWidth())
        OutlinedTextField(key, { key = it }, label = { Text(tr("Chiave privata SSH PEM (opzionale)", "SSH private key PEM (optional)")) }, minLines = 3, maxLines = 5,
            keyboardOptions = plain.copy(keyboardType = KeyboardType.Ascii), modifier = Modifier.fillMaxWidth())
        Row(Modifier.clickable { vm.changeAutoLogin(!vm.autoLogin) }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(vm.autoLogin, { vm.changeAutoLogin(it) })
            Text(tr("Accedi automaticamente all'apertura", "Sign in automatically on launch"))
        }
        UnraidButton(
            if (vm.connecting) tr("Connessione...", "Connecting...") else tr("Connetti", "Connect"),
            Modifier.fillMaxWidth(), enabled = host.isNotBlank() && !vm.connecting,
        ) { vm.connect(Server(host, port.toIntOrNull() ?: 22, user.ifBlank { "root" }, pass, key)) }
    }
}

enum class Tab(val it: String, val en: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Home("Server", "Server", Icons.Default.Dns), Docker("Docker", "Docker", Icons.Default.ViewInAr), Vm("VM", "VM", Icons.Default.Computer),
    Apps("Apps", "Apps", Icons.Default.Apps), Plugins("Plugin", "Plugins", Icons.Default.Extension),
    Files("File", "Files", Icons.Default.Folder), Term("Terminale", "Terminal", Icons.Default.Terminal);
    val label get() = tr(it, en)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: MainVM) {
    var tab by remember { mutableStateOf(Tab.Home) }
    var settings by remember { mutableStateOf(false) }
    val tabs = Tab.entries.filter { it.name !in vm.hiddenTabs }
    if (tab !in tabs) tab = Tab.Home
    LaunchedEffect(tab) {
        when (tab) {
            Tab.Home -> vm.refreshInfo(); Tab.Docker -> vm.refreshDocker(); Tab.Vm -> vm.refreshVms()
            Tab.Plugins -> vm.refreshPlugins()
            Tab.Apps -> vm.loadApps()
            Tab.Files -> vm.refreshFiles(vm.wantPath ?: vm.path); else -> {}
        }
    }
    ProgressDialog(vm)
    // Impostazioni: la pagina entra da destra (come un livello in più) ed esce tornando a destra
    AnimatedContent(
        targetState = settings,
        transitionSpec = {
            val spec = if (targetState) {
                (slideInHorizontally(tween(350, easing = EaseOutCubic)) { it } + fadeIn(tween(250))) togetherWith
                    (slideOutHorizontally(tween(350, easing = EaseOutCubic)) { -it / 4 } + fadeOut(tween(250)))
            } else {
                (slideInHorizontally(tween(350, easing = EaseOutCubic)) { -it / 4 } + fadeIn(tween(250))) togetherWith
                    (slideOutHorizontally(tween(350, easing = EaseOutCubic)) { it } + fadeOut(tween(250)))
            }
            spec.targetContentZIndex = if (targetState) 1f else 0f
            spec
        },
        label = "settings",
    ) { showSettings ->
        if (showSettings) SettingsScreen(vm) { settings = false }
        else {
            if (tab == Tab.Files && vm.path != "/mnt" && vm.path != "/") BackHandler { vm.up() }
            Scaffold(
                topBar = {
                    UnraidTopBar(tab.label, actions = { IconButton({ settings = true }) { Icon(Icons.Default.Settings, tr("Impostazioni", "Settings")) } })
                },
                bottomBar = {
                    NavigationBar(containerColor = UnraidBlack) {
                        tabs.forEach {
                            NavigationBarItem(
                                tab == it, { tab = it }, { LiveIcon(it, tab == it) }, label = { Text(it.label, fontSize = 10.sp, maxLines = 1) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = UnraidOrange, selectedTextColor = UnraidOrange, indicatorColor = Color.Transparent,
                                    unselectedIconColor = Color(0xFFB8B6B6), unselectedTextColor = Color(0xFFB8B6B6),
                                ),
                            )
                        }
                    }
                },
            ) { pad ->
                // cambio scheda: la nuova entra scorrendo dal lato verso cui ci si sposta, la vecchia esce sfumando
                AnimatedContent(
                    targetState = tab,
                    modifier = Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize(),
                    transitionSpec = {
                        val dir = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                        (slideInHorizontally(tween(300, easing = EaseOutCubic)) { (it * 0.12f * dir).toInt() } + fadeIn(tween(300, easing = EaseOutCubic))) togetherWith
                            (slideOutHorizontally(tween(300, easing = EaseInCubic)) { (-it * 0.12f * dir).toInt() } + fadeOut(tween(300, easing = EaseInCubic)))
                    },
                    label = "tabs",
                ) { t ->
                    when (t) {
                        Tab.Home -> HomeTab(vm) { mount -> if (Tab.Files in tabs) { vm.wantPath = mount; tab = Tab.Files } }
                        Tab.Docker -> DockerTab(vm); Tab.Vm -> VmTab(vm); Tab.Plugins -> PluginsTab(vm)
                        Tab.Apps -> AppsTab(vm)
                        Tab.Files -> FilesTab(vm); Tab.Term -> TermTab(vm)
                    }
                }
            }
        }
    }
}

/** Quello che sta facendo il server durante un aggiornamento, una rimozione o un'installazione. */
@Composable
fun ProgressDialog(vm: MainVM) {
    if (vm.progressOpen) {
        val scroll = rememberScrollState()
        LaunchedEffect(vm.progressText) { scroll.animateScrollTo(scroll.maxValue) }
        AlertDialog(
            onDismissRequest = { vm.progressOpen = false },
            title = { Text(vm.progressTitle.orEmpty()) },
            text = {
                Box(Modifier.fillMaxWidth().height(360.dp).verticalScroll(scroll)) {
                    Text(
                        vm.progressText.ifEmpty {
                            if (vm.working != null) tr("In attesa dei messaggi di Unraid...", "Waiting for messages from Unraid...")
                            else tr("Nessun dettaglio ricevuto dal server.", "No details received from the server.")
                        },
                        fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                    )
                }
            },
            confirmButton = { TextButton({ vm.progressOpen = false }) { Text(if (vm.working != null) tr("Nascondi", "Hide") else tr("Chiudi", "Close")) } },
        )
    }
}

/** Icona della barra: quando la scheda viene scelta ingrandisce con un piccolo rimbalzo e fa un gesto suo, che poi si spegne. */
@Composable
fun LiveIcon(tab: Tab, active: Boolean) {
    val t = remember { Animatable(0f) }
    LaunchedEffect(active) { if (active) { t.snapTo(0f); t.animateTo(1f, tween(900, easing = LinearEasing)) } else t.snapTo(0f) }
    val grow by animateFloatAsState(if (active) 1.28f else 1f, spring(dampingRatio = 0.45f, stiffness = 400f), label = "grow")
    if (tab == Tab.Files) {
        // la cartella si apre mostrando i fogli quando la scheda viene scelta, e si richiude quando la si lascia
        val open by animateFloatAsState(if (active) 1f else 0f, tween(if (active) 500 else 350, easing = EaseOutCubic), label = "folder")
        FolderIcon(open, LocalContentColor.current, Modifier.graphicsLayer { scaleX = grow; scaleY = grow })
        return
    }
    if (tab == Tab.Term) {
        // il trattino lampeggia finché la scheda è attiva; altrimenti resta fisso
        val inf = rememberInfiniteTransition(label = "cursor")
        val blink by inf.animateFloat(
            1f, 0f,
            infiniteRepeatable(keyframes { durationMillis = 1000; 1f at 0; 1f at 499; 0f at 500; 0f at 999 }),
            label = "blink",
        )
        TerminalIcon(if (active) blink else 1f, LocalContentColor.current, Modifier.graphicsLayer { scaleX = grow; scaleY = grow })
        return
    }
    Icon(
        tab.icon, tab.label,
        Modifier.graphicsLayer {
            val v = t.value; val fade = 1f - v
            scaleX = grow; scaleY = grow
            when (tab) {
                Tab.Home -> translationY = -4.dp.toPx() * kotlin.math.sin(v * Math.PI.toFloat() * 2) * fade // il server "pulsa"
                Tab.Docker -> if (v < .5f) translationY = -7.dp.toPx() * kotlin.math.sin(minOf(v * 2, 1f) * Math.PI.toFloat()) // il container fa un saltello
                Tab.Vm -> rotationZ = 14f * fade * kotlin.math.sin(v * Math.PI.toFloat() * 5) // lo schermo si inclina
                Tab.Apps -> { val k = 1f + .25f * kotlin.math.sin(v * Math.PI.toFloat()); scaleX = grow * k; scaleY = grow * k } // le tessere si allargano
                Tab.Plugins -> rotationZ = 360f * EaseOutCubic.transform(v) // il pezzo gira per trovare l'incastro
                Tab.Files -> {} // disegnata a parte (FolderIcon)
                Tab.Term -> {} // disegnata a parte (TerminalIcon)
            }
        },
    )
}

/** Cartella disegnata: open=0 chiusa, open=1 aperta (il fronte si abbassa e due fogli salgono). */
@Composable
fun FolderIcon(open: Float, color: Color, modifier: Modifier = Modifier) {
    val paper = UnraidBlack
    Canvas(modifier.size(24.dp)) {
        val u = size.width / 24f
        fun r(v: Float) = CornerRadius(v * u)
        // retro e linguetta
        drawRoundRect(color.copy(alpha = .55f), Offset(3 * u, 5 * u), Size(7 * u, 5 * u), r(1.5f))
        drawRoundRect(color.copy(alpha = .55f), Offset(3 * u, 7 * u), Size(18 * u, 13 * u), r(2f))
        // fogli: salgono e si aprono a ventaglio, restano nascosti dal fronte quando è chiusa
        val a = (open * 3f).coerceAtMost(1f)
        withTransform({ rotate(-7f * open, Offset(11.5f * u, 19 * u)) }) {
            val o = Offset(6 * u, (10 - 8 * open) * u)
            drawRoundRect(paper.copy(alpha = a), o, Size(11 * u, 10 * u), r(1f))
            drawRoundRect(color.copy(alpha = a), o, Size(11 * u, 10 * u), r(1f), style = Stroke(1.2f * u))
        }
        withTransform({ rotate(6f * open, Offset(13.5f * u, 19 * u)) }) {
            val o = Offset(8 * u, (10 - 5 * open) * u)
            drawRoundRect(paper.copy(alpha = a), o, Size(11 * u, 10 * u), r(1f))
            drawRoundRect(color.copy(alpha = a), o, Size(11 * u, 10 * u), r(1f), style = Stroke(1.2f * u))
        }
        // fronte: si abbassa aprendosi
        withTransform({ scale(1f, 1f - .4f * open, Offset(12 * u, 20 * u)) }) {
            drawRoundRect(color, Offset(3 * u, 10 * u), Size(18 * u, 10 * u), r(2f))
        }
    }
}

/** Finestra di terminale con prompt ">" e trattino "_"; cursorAlpha comanda il lampeggio del trattino. */
@Composable
fun TerminalIcon(cursorAlpha: Float, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val u = size.width / 24f
        val w = Stroke(2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(color, Offset(3 * u, 4 * u), Size(18 * u, 16 * u), CornerRadius(2.5f * u), style = w)
        val chevron = Path().apply { moveTo(7 * u, 9 * u); lineTo(11 * u, 12 * u); lineTo(7 * u, 15 * u) }
        drawPath(chevron, color, style = w)
        drawLine(color.copy(alpha = cursorAlpha), Offset(13 * u, 15.5f * u), Offset(17 * u, 15.5f * u), 2f * u, StrokeCap.Round)
    }
}

/** Pulsante a icona che, tenendolo premuto, spiega cosa fa. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TipButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label, fontSize = 13.sp) } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick) { Icon(icon, label) }
    }
}

/** Barra di avanzamento che si riempie fino al valore quando compare e segue i cambi. */
@Composable
fun AnimBar(value: Float, modifier: Modifier = Modifier) {
    var go by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { go = true }
    val p by animateFloatAsState(if (go) value else 0f, tween(700, easing = EaseOutCubic), label = "bar")
    LinearProgressIndicator(progress = { p }, modifier)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainVM, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    Scaffold(topBar = {
        UnraidTopBar(tr("Impostazioni", "Settings"), navigationIcon = {
            IconButton(onBack) { Icon(Icons.Default.ArrowBack, tr("Indietro", "Back")) }
        })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Lingua", "Language"), style = MaterialTheme.typography.titleMedium)
            listOf("it" to "Italiano", "en" to "English").forEach { (code, name) ->
                Row(Modifier.fillMaxWidth().clickable { vm.setLang(code) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(L.lang == code, { vm.setLang(code) }); Text(name)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text(tr("Tema", "Theme"), style = MaterialTheme.typography.titleMedium)
            listOf("system" to tr("Come il sistema", "System default"), "light" to tr("Chiaro", "Light"), "dark" to tr("Scuro", "Dark")).forEach { (code, name) ->
                Row(Modifier.fillMaxWidth().clickable { vm.changeTheme(code) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(vm.theme == code, { vm.changeTheme(code) }); Text(name)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text(tr("Finestre da mostrare", "Tabs to show"), style = MaterialTheme.typography.titleMedium)
            // la scheda Server resta sempre: è il punto di partenza
            Tab.entries.filter { it != Tab.Home }.forEach { t ->
                val shown = t.name !in vm.hiddenTabs
                Row(Modifier.fillMaxWidth().clickable { vm.showTab(t.name, !shown) }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(shown, { vm.showTab(t.name, it) }); Text(t.label)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Row(Modifier.fillMaxWidth().clickable { vm.changeAutoLogin(!vm.autoLogin) }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(vm.autoLogin, { vm.changeAutoLogin(it) })
                Text(tr("Accedi automaticamente all'apertura", "Sign in automatically on launch"))
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Row(Modifier.fillMaxWidth().clickable { vm.changeAutoUpdate(!vm.autoUpdate) }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Controlla aggiornamenti all'avvio", "Check for updates on launch"))
                    Text(tr("Versione installata: ", "Installed version: ") + vm.version, fontSize = 12.sp)
                }
                Switch(vm.autoUpdate, { vm.changeAutoUpdate(it) })
            }
            UnraidButton(tr("Controlla ora", "Check now"), Modifier.fillMaxWidth()) { vm.checkUpdate(manual = true) }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text("${vm.saved.user}@${vm.saved.host}", style = MaterialTheme.typography.bodySmall)
            UnraidButton(tr("Esci (dimentica la password)", "Log out (forget password)"), Modifier.fillMaxWidth()) { vm.logout(); onBack() }
            UnraidButton(tr("Disconnetti", "Disconnect"), Modifier.fillMaxWidth()) { vm.disconnect(); onBack() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeTab(vm: MainVM, onOpenDisk: (String) -> Unit) {
    val i = vm.info
    var confirm by remember { mutableStateOf<Boolean?>(null) }
    PullToRefreshBox(vm.loading, { vm.refreshInfo() }, indicator = {}) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (i == null) { item { Text(tr("Caricamento...", "Loading...")) }; return@LazyColumn }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(vm.saved.host, style = MaterialTheme.typography.titleLarge)
                        Text("Unraid ${i.version}")
                        Text("Array: ${i.arrayState}")
                        Text(i.uptime)
                        Text(tr("Carico: ", "Load: ") + i.load)
                        Spacer(Modifier.height(8.dp))
                        Text("RAM ${i.memText}")
                        AnimBar(i.memPct / 100f, Modifier.fillMaxWidth())
                    }
                }
            }
            items(i.disks, key = { it.mount }) { d ->
                Card({ onOpenDisk(d.mount) }, Modifier.fillMaxWidth().animateItem()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${d.mount}  —  ${d.used} / ${d.size} (${d.pct}%)", Modifier.weight(1f))
                            if (Tab.Files.name !in vm.hiddenTabs) Icon(Icons.Default.ChevronRight, tr("Apri", "Open"))
                        }
                        AnimBar(d.pct / 100f, Modifier.fillMaxWidth().padding(top = 6.dp))
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    UnraidButton(tr("Riavvia", "Reboot")) { confirm = true }
                    UnraidButton(tr("Spegni", "Shut down")) { confirm = false }
                }
            }
        }
    }
    confirm?.let { reboot ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (reboot) tr("Riavviare il server?", "Reboot the server?") else tr("Spegnere il server?", "Shut down the server?")) },
            text = { Text(tr("I container e le VM verranno fermati.", "Containers and VMs will be stopped.")) },
            confirmButton = { TextButton({ vm.power(reboot); confirm = null }) { Text(tr("Conferma", "Confirm")) } },
            dismissButton = { TextButton({ confirm = null }) { Text(tr("Annulla", "Cancel")) } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DockerTab(vm: MainVM) {
    val ctx = LocalContext.current
    var rm by remember { mutableStateOf<Container?>(null) }
    var up by remember { mutableStateOf<Container?>(null) }
    PullToRefreshBox(vm.loading, { vm.refreshDocker() }, indicator = {}) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (vm.containers.isEmpty()) item { Text(if (vm.loading) tr("Caricamento...", "Loading...") else tr("Nessun container (o Docker non attivo).", "No containers (or Docker is not running).")) }
            items(vm.containers, key = { it.id }) { ct ->
                val web = vm.webUrl(ct)
                Card(Modifier.fillMaxWidth().animateItem()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(44.dp)) {
                                if (ct.icon.isNotBlank()) AsyncImage(ct.icon, ct.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                                else Icon(Icons.Default.ViewInAr, null, Modifier.fillMaxSize().padding(6.dp))
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    val dot by animateColorAsState(
                                        when { ct.paused -> Color(0xFFFFC107); ct.running -> Color(0xFF4CAF50); else -> Color.Gray }, tween(400), label = "dot")
                                    Icon(Icons.Default.Circle, null, Modifier.size(10.dp), tint = dot)
                                    Spacer(Modifier.width(6.dp))
                                    Text(ct.name, style = MaterialTheme.typography.titleMedium)
                                }
                                Text(ct.image, fontSize = 12.sp, maxLines = 1)
                                Text(ct.status + if (ct.cpu.isNotEmpty()) "  ·  ${ct.cpu}  ·  ${ct.mem}" else "", fontSize = 12.sp)
                            }
                        }
                        if (vm.working == ct.name) Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("Sto ricreando il container...", "Recreating the container..."), Modifier.weight(1f).padding(vertical = 12.dp), fontSize = 13.sp, color = UnraidOrange)
                            if (vm.progressTitle != null) TextButton({ vm.progressOpen = true }) { Text(tr("Dettagli", "Details")) }
                        }
                        else FlowRow {
                            if (ct.running || ct.paused) {
                                TipButton(Icons.Default.Stop, tr("Ferma il container", "Stop the container")) { vm.docker("stop", ct) }
                                TipButton(Icons.Default.RestartAlt, tr("Riavvia il container", "Restart the container")) { vm.docker("restart", ct) }
                                TipButton(
                                    if (ct.paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                    if (ct.paused) tr("Riprendi dalla pausa", "Resume from pause") else tr("Metti in pausa (sospende senza chiudere)", "Pause (suspend without closing)"),
                                ) { vm.docker(if (ct.paused) "unpause" else "pause", ct) }
                            } else TipButton(Icons.Default.PlayArrow, tr("Avvia il container", "Start the container")) { vm.docker("start", ct) }
                            if (web != null && ct.running) TipButton(Icons.Default.Language, tr("Apri l'interfaccia web (WebUI)", "Open the web interface (WebUI)")) {
                                try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(web))) } catch (_: Exception) { vm.message = web }
                            }
                            TipButton(Icons.Default.Description, tr("Log: registro di cosa sta facendo", "Logs: record of what it is doing")) { vm.showLogs(ct) }
                            if (ct.template) TipButton(Icons.Default.Edit, tr("Modifica porte, cartelle e variabili", "Edit ports, paths and variables")) { vm.edit(ct) }
                            TipButton(Icons.Default.Delete, tr("Rimuovi il container", "Remove the container")) { rm = ct }
                        }
                        if (ct.updatable && vm.working != ct.name) Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("Aggiornamento disponibile", "Update available"), Modifier.weight(1f), fontSize = 13.sp, color = UnraidOrange)
                            UnraidButton(tr("Aggiorna", "Update")) { up = ct }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("Avvio automatico", "Autostart"), Modifier.weight(1f), fontSize = 13.sp)
                            Switch(ct.autostart, { vm.autostart(ct, it) })
                        }
                    }
                }
            }
        }
    }
    rm?.let { ct ->
        AlertDialog(
            onDismissRequest = { rm = null },
            title = { Text(tr("Rimuovere ${ct.name}?", "Remove ${ct.name}?")) },
            text = { Text(tr("Il container verrà fermato e rimosso (i dati in /mnt non vengono toccati).", "The container will be stopped and removed (data in /mnt is not touched).")) },
            confirmButton = { TextButton({ vm.docker("rm -f", ct); rm = null }) { Text(tr("Rimuovi", "Remove")) } },
            dismissButton = { TextButton({ rm = null }) { Text(tr("Annulla", "Cancel")) } },
        )
    }
    up?.let { ct ->
        AlertDialog(
            onDismissRequest = { up = null },
            title = { Text(tr("Aggiornare ${ct.name}?", "Update ${ct.name}?")) },
            text = { Text(tr("Scarica la nuova immagine e ricrea il container: per qualche istante sarà fermo.", "Downloads the new image and recreates the container: it will be down for a moment.")) },
            confirmButton = { TextButton({ vm.updateContainer(ct); up = null }) { Text(tr("Aggiorna", "Update")) } },
            dismissButton = { TextButton({ up = null }) { Text(tr("Annulla", "Cancel")) } },
        )
    }
    vm.editing?.let { TemplateEditor(vm, it) }
    vm.logTitle?.let { t ->
        AlertDialog(
            onDismissRequest = { vm.closeLogs() },
            title = { Text("Log: $t") },
            text = {
                Box(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                    Text(vm.logText, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                }
            },
            confirmButton = { TextButton({ vm.closeLogs() }) { Text(tr("Chiudi", "Close")) } },
        )
    }
}

/** Modifica delle voci del template a tutto schermo. */
@Composable
fun TemplateEditor(vm: MainVM, t: Template) {
    val values = remember(t) { mutableStateMapOf<Int, String>() }
    var confirm by remember { mutableStateOf(false) }
    val changes = t.fields.mapNotNull { f -> values[f.index]?.takeIf { it != f.value }?.let { f.index to it } }.toMap()
    Dialog({ vm.editing = null }, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ vm.editing = null }) { Icon(Icons.Default.Close, tr("Chiudi", "Close")) }
                    Text(t.container, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    UnraidButton(tr("Salva", "Save"), enabled = changes.isNotEmpty() && !t.extraNetworks) { confirm = true }
                }
                HorizontalDivider()
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (t.extraNetworks) item { Text(tr("Questo container usa reti aggiuntive che andrebbero perse: modificalo dalla GUI di Unraid.", "This container uses extra networks that would be lost: edit it in the Unraid web UI."), color = UnraidOrange) }
                    if (t.fields.isEmpty()) item { Text(tr("Il template non ha voci modificabili.", "The template has no editable entries.")) }
                    items(t.fields, key = { it.index }) { f ->
                        val kind = when (f.type.lowercase()) {
                            "port" -> tr("Porta sul server → ${f.target}/${f.mode.ifBlank { "tcp" }} nel container", "Server port → ${f.target}/${f.mode.ifBlank { "tcp" }} in the container")
                            "path" -> tr("Cartella sul server → ${f.target}", "Server folder → ${f.target}")
                            "device" -> tr("Dispositivo", "Device")
                            "label" -> tr("Etichetta ${f.target}", "Label ${f.target}")
                            else -> tr("Variabile ${f.target}", "Variable ${f.target}")
                        }
                        OutlinedTextField(
                            values[f.index] ?: f.value, { values[f.index] = it }, Modifier.fillMaxWidth(), singleLine = true,
                            label = { Text(f.name.ifBlank { f.target }) },
                            placeholder = { if (f.default.isNotEmpty() && !f.secret) Text(f.default) },
                            supportingText = { Text(kind + if (f.default.isNotEmpty() && !f.secret) tr("  ·  se vuoto: ${f.default}", "  ·  if empty: ${f.default}") else "") },
                            visualTransformation = if (f.secret) PasswordVisualTransformation() else VisualTransformation.None,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = if (f.secret) KeyboardType.Password else KeyboardType.Uri),
                        )
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(tr("Applicare le modifiche?", "Apply the changes?")) },
        text = { Text(tr("${t.container} verrà ricreato. Se non riparte, torna la configurazione di prima.", "${t.container} will be recreated. If it does not start, the previous configuration is restored.")) },
        confirmButton = { TextButton({ confirm = false; vm.saveTemplate(t, changes) }) { Text(tr("Applica", "Apply")) } },
        dismissButton = { TextButton({ confirm = false }) { Text(tr("Annulla", "Cancel")) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VmTab(vm: MainVM) {
    PullToRefreshBox(vm.loading, { vm.refreshVms() }, indicator = {}) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (vm.vms.isEmpty()) item { Text(if (vm.loading) tr("Caricamento...", "Loading...") else tr("Nessuna VM (o il servizio VM è disattivato).", "No VMs (or the VM service is disabled).")) }
            items(vm.vms, key = { it.name }) { v ->
                val on = v.state.startsWith("running")
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text(v.name, style = MaterialTheme.typography.titleMedium); Text(v.state, fontSize = 12.sp) }
                        if (on) {
                            TipButton(Icons.Default.PowerSettingsNew, tr("Arresta la VM (spegnimento normale)", "Shut down the VM (normal)")) { vm.vm("shutdown", v) }
                            TipButton(Icons.Default.Stop, tr("Forza lo spegnimento (come staccare la spina)", "Force off (like pulling the plug)")) { vm.vm("destroy", v) }
                        } else TipButton(Icons.Default.PlayArrow, tr("Avvia la VM", "Start the VM")) { vm.vm("start", v) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginsTab(vm: MainVM) {
    var rm by remember { mutableStateOf<Plugin?>(null) }
    var up by remember { mutableStateOf<Plugin?>(null) }
    var install by remember { mutableStateOf(false) }
    PullToRefreshBox(vm.loading, { vm.refreshPlugins() }, indicator = {}) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    UnraidButton(tr("Cerca aggiornamenti", "Check for updates"), Modifier.fillMaxWidth(), enabled = !vm.loading) { vm.checkPlugins() }
                    UnraidButton(tr("Installa da link", "Install from link"), Modifier.fillMaxWidth()) { install = true }
                }
            }
            if (vm.plugins.isEmpty()) item { Text(if (vm.loading) tr("Caricamento...", "Loading...") else tr("Nessun plugin installato.", "No plugins installed.")) }
            items(vm.plugins, key = { it.file }) { p ->
                Card(Modifier.fillMaxWidth().animateItem()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(p.name, style = MaterialTheme.typography.titleMedium)
                                Text(listOf(p.version, p.author).filter { it.isNotEmpty() }.joinToString("  ·  "), fontSize = 12.sp)
                            }
                            TipButton(Icons.Default.Delete, tr("Rimuovi il plugin", "Remove the plugin")) { rm = p }
                        }
                        if (vm.working == p.name) TextButton({ vm.progressOpen = true }) { Text(tr("In corso... Dettagli", "Working... Details")) }
                        else if (p.updatable) Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("Disponibile la ${p.latest}", "Version ${p.latest} available"), Modifier.weight(1f), fontSize = 13.sp, color = UnraidOrange)
                            UnraidButton(tr("Aggiorna", "Update")) { up = p }
                        }
                    }
                }
            }
        }
    }
    up?.let { p ->
        AlertDialog(
            onDismissRequest = { up = null },
            title = { Text(tr("Aggiornare ${p.name}?", "Update ${p.name}?")) },
            text = { Text("${p.version} → ${p.latest}") },
            confirmButton = { TextButton({ vm.updatePlugin(p); up = null }) { Text(tr("Aggiorna", "Update")) } },
            dismissButton = { TextButton({ up = null }) { Text(tr("Annulla", "Cancel")) } },
        )
    }
    rm?.let { p ->
        AlertDialog(
            onDismissRequest = { rm = null },
            title = { Text(tr("Rimuovere ${p.name}?", "Remove ${p.name}?")) },
            text = { Text(tr("Le funzioni aggiunte da questo plugin smetteranno di funzionare. Se ti serve per collegarti (es. Tailscale), potresti perdere l'accesso.", "The features added by this plugin will stop working. If you need it to connect (e.g. Tailscale), you may lose access.")) },
            confirmButton = { TextButton({ vm.removePlugin(p); rm = null }) { Text(tr("Rimuovi", "Remove")) } },
            dismissButton = { TextButton({ rm = null }) { Text(tr("Annulla", "Cancel")) } },
        )
    }
    if (install) {
        var url by remember { mutableStateOf("") }
        val ok = url.startsWith("https://") && url.endsWith(".plg")
        AlertDialog(
            onDismissRequest = { install = false },
            title = { Text(tr("Installa un plugin", "Install a plugin")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(url, { url = it.trim() }, label = { Text("https://....plg") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri))
                    Text(tr("Un plugin ha il controllo completo del server: installa solo quelli di cui ti fidi.", "A plugin has full control of the server: only install ones you trust."), fontSize = 12.sp)
                }
            },
            confirmButton = { TextButton({ vm.installPlugin(url); install = false }, enabled = ok) { Text(tr("Installa", "Install")) } },
            dismissButton = { TextButton({ install = false }) { Text(tr("Annulla", "Cancel")) } },
        )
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
            IconButton({ vm.up() }, enabled = vm.path != "/") { Icon(Icons.Default.ArrowUpward, tr("Su", "Up")) }
            Text(vm.path, Modifier.weight(1f).horizontalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 1)
            TipButton(Icons.Default.CreateNewFolder, tr("Nuova cartella", "New folder")) { ask = "mkdir" }
            TipButton(Icons.Default.Upload, tr("Carica un file dal telefono", "Upload a file from the phone")) { pickLauncher.launch(arrayOf("*/*")) }
        }
        HorizontalDivider()
        PullToRefreshBox(vm.loading, { vm.refreshFiles() }, Modifier.fillMaxSize(), indicator = {}) {
            // entrando in una cartella la lista scorre da destra, risalendo da sinistra; a parità di cartella (aggiornamento) non si muove
            AnimatedContent(
                targetState = vm.listing,
                contentKey = { it.path },
                transitionSpec = {
                    val deeper = targetState.path.length >= initialState.path.length
                    val d = if (deeper) 1 else -1
                    (slideInHorizontally(tween(280, easing = EaseOutCubic)) { it * d / 3 } + fadeIn(tween(280))) togetherWith
                        (slideOutHorizontally(tween(280, easing = EaseInCubic)) { -it * d / 3 } + fadeOut(tween(200)))
                },
                label = "dir",
            ) { l ->
                LazyColumn(Modifier.fillMaxSize()) {
                    items(l.files, key = { it.path }) { f ->
                        ListItem(
                            headlineContent = { Text(f.name, maxLines = 1) },
                            supportingContent = {
                                Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(f.mtime)) +
                                    if (f.isDir) "" else "  ·  " + Formatter.formatShortFileSize(ctx, f.size))
                            },
                            leadingContent = { Icon(if (f.isDir) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null) },
                            trailingContent = { IconButton({ sel = f }) { Icon(Icons.Default.MoreVert, tr("Azioni", "Actions")) } },
                            modifier = Modifier.animateItem().clickable { if (f.isDir) vm.refreshFiles(f.path) else vm.open(f) },
                        )
                    }
                }
            }
        }
    }
    sel?.let { f ->
        AlertDialog(
            onDismissRequest = { sel = null },
            title = { Text(f.name) },
            text = {
                Column {
                    if (!f.isDir) {
                        TextButton({ vm.open(f); sel = null }) { Text(tr("Apri", "Open")) }
                        TextButton({ vm.open(f, forceExternal = true); sel = null }) { Text(tr("Apri con un'altra app", "Open with another app")) }
                        TextButton({ pendingDownload = f; saveLauncher.launch(f.name); sel = null }) { Text(tr("Scarica", "Download")) }
                    }
                    TextButton({ vm.startPick(f, copy = false); sel = null }) { Text(tr("Sposta in...", "Move to...")) }
                    TextButton({ vm.startPick(f, copy = true); sel = null }) { Text(tr("Copia in...", "Copy to...")) }
                    TextButton({ ask = "rename" }) { Text(tr("Rinomina", "Rename")) }
                    TextButton({ del = f; sel = null }) { Text(tr("Elimina", "Delete")) }
                }
            },
            confirmButton = { TextButton({ sel = null }) { Text(tr("Chiudi", "Close")) } },
        )
    }
    ask?.let { kind ->
        var text by remember { mutableStateOf(if (kind == "rename") sel?.name ?: "" else "") }
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text(if (kind == "mkdir") tr("Nuova cartella", "New folder") else tr("Rinomina", "Rename")) },
            text = { OutlinedTextField(text, { text = it }, singleLine = true) },
            confirmButton = {
                TextButton({
                    if (kind == "mkdir") vm.mkdir(text) else sel?.let { vm.rename(it, text) }
                    ask = null; sel = null
                }, enabled = text.isNotBlank() && '/' !in text) { Text("OK") }
            },
            dismissButton = { TextButton({ ask = null }) { Text(tr("Annulla", "Cancel")) } },
        )
    }
    del?.let { f ->
        AlertDialog(
            onDismissRequest = { del = null },
            title = { Text(tr("Eliminare ${f.name}?", "Delete ${f.name}?")) },
            text = { Text(tr("Eliminazione definitiva${if (f.isDir) " di cartella e contenuto" else ""}: non si può annullare.", "Permanent deletion${if (f.isDir) " of the folder and its contents" else ""}: this cannot be undone.")) },
            confirmButton = { TextButton({ vm.delete(f); del = null }) { Text(tr("Elimina", "Delete")) } },
            dismissButton = { TextButton({ del = null }) { Text(tr("Annulla", "Cancel")) } },
        )
    }
    vm.pick?.let { p -> FolderPicker(vm, p) }
    vm.viewImage?.let { img ->
        Dialog({ vm.viewImage = null }, DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize(), color = Color.Black) {
                Box {
                    AsyncImage(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    IconButton({ vm.viewImage = null }, Modifier.align(Alignment.TopEnd).padding(8.dp)) { Icon(Icons.Default.Close, tr("Chiudi", "Close"), tint = Color.White) }
                }
            }
        }
    }
    vm.viewText?.let { (name, text) ->
        Dialog({ vm.viewText = null }, DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        IconButton({ vm.viewText = null }) { Icon(Icons.Default.Close, tr("Chiudi", "Close")) }
                    }
                    HorizontalDivider()
                    Box(Modifier.weight(1f).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(8.dp)) {
                        Text(text, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun FolderPicker(vm: MainVM, p: Pick) {
    AlertDialog(
        onDismissRequest = { vm.pick = null },
        title = { Text(if (p.copy) tr("Copia '${p.file.name}' in:", "Copy '${p.file.name}' to:") else tr("Sposta '${p.file.name}' in:", "Move '${p.file.name}' to:")) },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ vm.pickUp() }, enabled = p.path != "/") { Icon(Icons.Default.ArrowUpward, tr("Su", "Up")) }
                    Text(p.path, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.horizontalScroll(rememberScrollState()), maxLines = 1)
                }
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    if (p.dirs.isEmpty()) item { Text(tr("Nessuna sottocartella", "No subfolders"), fontSize = 12.sp) }
                    items(p.dirs, key = { it.path }) { d ->
                        ListItem(
                            headlineContent = { Text(d.name, maxLines = 1) },
                            leadingContent = { Icon(Icons.Default.Folder, null) },
                            modifier = Modifier.clickable { vm.pickGo(d.path) },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton({ vm.pickConfirm() }) { Text(if (p.copy) tr("Copia qui", "Copy here") else tr("Sposta qui", "Move here")) } },
        dismissButton = { TextButton({ vm.pick = null }) { Text(tr("Annulla", "Cancel")) } },
    )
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
            OutlinedTextField(cmd, { cmd = it }, Modifier.weight(1f), singleLine = true, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii), placeholder = { Text(tr("comando", "command")) })
            IconButton({ if (cmd.isNotBlank()) { vm.run(cmd); cmd = "" } }) { Icon(Icons.AutoMirrored.Filled.Send, tr("Esegui", "Run")) }
        }
    }
}
