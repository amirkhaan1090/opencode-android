package ir.opencodeapp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.opencodeapp.App
import ir.opencodeapp.engine.OpenCodeRelease
import ir.opencodeapp.engine.ServerService
import ir.opencodeapp.engine.ServerState
import ir.opencodeapp.linux.LinuxEnvironment.SetupState
import ir.opencodeapp.progress.Fa
import ir.opencodeapp.progress.TaskProgress
import java.io.File

sealed interface Screen {
    data object Home : Screen
    data class Project(val dir: String) : Screen
    data object Settings : Screen
    data object Providers : Screen
    data object Logs : Screen
}

@Composable
fun Root(app: App) {
    val setup by app.linux.state.collectAsStateWithLifecycle()
    if (setup !is SetupState.Ready) { SetupScreen(app, setup); return }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) { ServerService.start(ctx) }
    val server by app.engine.state.collectAsStateWithLifecycle()
    var stack by remember { mutableStateOf(listOf<Screen>(Screen.Home)) }
    val go: (Screen) -> Unit = { stack = stack + it }
    val back: () -> Unit = { if (stack.size > 1) stack = stack.dropLast(1) }
    BackHandler(stack.size > 1) { back() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (val s = stack.last()) {
            Screen.Settings -> SettingsScreen(app, back, go)
            Screen.Providers -> ProvidersScreen(app, back)
            Screen.Logs -> LogsScreen(app, back)
            else -> when (val st = server) {
                is ServerState.Running -> when (s) {
                    is Screen.Project -> WorkspaceScreen(app, s.dir, back, go)
                    else -> HomeScreen(app, go)
                }
                is ServerState.Failed -> ServerFailed(st, { app.engine.restart(); ServerService.start(ctx) }, { go(Screen.Logs) }, { go(Screen.Settings) })
                else -> Centered {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text(LocalStr.current.starting, style = MaterialTheme.typography.titleMedium)
                    TextButton({ go(Screen.Logs) }) { Text(LocalStr.current.logs) }
                }
            }
        }
    }
}

@Composable
fun Centered(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally, content = content)
}

@Composable
private fun ServerFailed(st: ServerState.Failed, retry: () -> Unit, logs: () -> Unit, settings: () -> Unit) {
    val s = LocalStr.current
    Centered {
        Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(12.dp))
        Text(st.message, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(retry) { Text(s.restart) }
            OutlinedButton(logs) { Text(s.logs) }
            OutlinedButton(settings) { Text(s.settings) }
        }
        Detail(st.detail)
    }
}

@Composable
fun Detail(text: String) {
    if (text.isBlank()) return
    var open by remember { mutableStateOf(false) }
    TextButton({ open = !open }) { Text(LocalStr.current.details) }
    if (open) SelectionContainer {
        Text(text, Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
            fontFamily = FontFamily.Monospace, fontSize = 11.sp)
    }
}

// ------------------------------------------------------------------ setup

@Composable
fun SetupScreen(app: App, st: SetupState) {
    val s = LocalStr.current
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp).widthIn(max = 640.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Spacer(Modifier.height(24.dp))
            Icon(Icons.Rounded.Terminal, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Text(s.setupTitle, style = MaterialTheme.typography.headlineSmall)
            Text(s.setupBody, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("OpenCode ${OpenCodeRelease.VERSION} · Debian 13 arm64 · proot", style = MaterialTheme.typography.labelMedium)
            when (st) {
                SetupState.NotInstalled -> Button({ app.linux.startInstall(null) }, Modifier.fillMaxWidth().height(52.dp)) { Text(s.install) }
                is SetupState.Installing -> {
                    ProgressCard(st.progress)
                    OutlinedButton({ app.linux.cancelInstall() }) { Text(s.cancel) }
                }
                is SetupState.Failed -> {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Text(st.message, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                    Button({ app.linux.startInstall(null) }, Modifier.fillMaxWidth()) { Text(s.retry) }
                    Detail(st.detail)
                }
                SetupState.Ready -> {}
            }
        }
    }
}

@Composable
fun ProgressCard(p: TaskProgress) {
    val s = LocalStr.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (p.stepCount > 0) Text((if (s.fa) "مرحله ${Fa.num(p.stepIndex)} از ${Fa.num(p.stepCount)}" else "Step ${p.stepIndex} of ${p.stepCount}"),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(p.stage, style = MaterialTheme.typography.titleMedium)
            if (p.fraction != null) LinearProgressIndicator({ p.fraction }, Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
            Row {
                if (p.bytesTotal > 0) Text(Fa.bytesOf(p.bytesDone, p.bytesTotal), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                else Spacer(Modifier.weight(1f))
                p.percent?.let { Text(s.num(it) + "٪", style = MaterialTheme.typography.bodySmall) }
            }
            if (p.bytesPerSec > 0) Text(Fa.rate(p.bytesPerSec) + (p.etaSec?.let { "، " + Fa.duration(it) } ?: ""), style = MaterialTheme.typography.bodySmall)
            if (p.detail.isNotBlank()) Text(p.detail, style = MaterialTheme.typography.bodySmall, maxLines = 2,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ------------------------------------------------------------------ home (projects)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(app: App, go: (Screen) -> Unit) {
    val s = LocalStr.current
    var projects by remember { mutableStateOf(listProjects(app)) }
    var creating by remember { mutableStateOf(false) }
    Scaffold(
        topBar = { TopAppBar(title = { Text(s.projects) }, actions = {
            IconButton({ go(Screen.Providers) }) { Icon(Icons.Rounded.Key, s.providers) }
            IconButton({ go(Screen.Settings) }) { Icon(Icons.Rounded.Settings, s.settings) }
        }) },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { creating = true }, icon = { Icon(Icons.Rounded.Add, null) }, text = { Text(s.newProject) }) },
    ) { pad ->
        if (projects.isEmpty()) Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(s.noProjects, Modifier.padding(32.dp), textAlign = TextAlign.Center) }
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(projects, key = { it.name }) { f ->
                Card(Modifier.fillMaxWidth().clickable { go(Screen.Project(app.linux.guestProject(f.name))) }) {
                    ListItem(headlineContent = { Text(f.name) }, supportingContent = { Text(app.linux.guestProject(f.name), fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                        leadingContent = { Icon(Icons.Rounded.Folder, null) })
                }
            }
        }
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        val valid = name.matches(Regex("[A-Za-z0-9._-]{1,64}")) && projects.none { it.name == name }
        AlertDialog({ creating = false }, title = { Text(s.newProject) },
            text = { OutlinedTextField(name, { name = it.trim() }, label = { Text(s.projectName) }, singleLine = true,
                supportingText = { Text("a-z 0-9 . _ -") }) },
            confirmButton = { TextButton({ File(app.linux.projects, name).mkdirs(); projects = listProjects(app); creating = false
                go(Screen.Project(app.linux.guestProject(name))) }, enabled = valid) { Text(s.create) } },
            dismissButton = { TextButton({ creating = false }) { Text(s.cancel) } })
    }
}

private fun listProjects(app: App): List<File> =
    app.linux.projects.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.lastModified() }.orEmpty()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SimpleTop(title: String, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(title = { Text(title, maxLines = 1) }, navigationIcon = {
        IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, LocalStr.current.back) } }, actions = actions)
}
