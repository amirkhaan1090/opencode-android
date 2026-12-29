package ir.opencodeapp.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.opencodeapp.App
import ir.opencodeapp.api.Provider
import ir.opencodeapp.engine.ServerState

@Composable
fun SettingsScreen(app: App, back: () -> Unit, go: (Screen) -> Unit) {
    val s = LocalStr.current
    val lang by app.prefs.lang.collectAsStateWithLifecycle()
    val theme by app.prefs.theme.collectAsStateWithLifecycle()
    val dynamic by app.prefs.dynamic.collectAsStateWithLifecycle()
    val server by app.engine.state.collectAsStateWithLifecycle()
    Scaffold(topBar = { SimpleTop(s.settings, back) }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(s.language, style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(lang == "fa", { app.prefs.setLang("fa") }, { Text("فارسی") })
                FilterChip(lang == "en", { app.prefs.setLang("en") }, { Text("English") })
            }
            Text(s.theme, style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("system" to s.system, "light" to s.light, "dark" to s.dark).forEach { (k, l) -> FilterChip(theme == k, { app.prefs.setTheme(k) }, { Text(l) }) }
            }
            Row(Modifier.fillMaxWidth().clickable { app.prefs.setDynamic(!dynamic) }) {
                Text(s.dynamicColor, Modifier.weight(1f).padding(top = 12.dp)); Switch(dynamic, { app.prefs.setDynamic(it) })
            }
            HorizontalDivider()
            Text(s.engine, style = MaterialTheme.typography.titleSmall)
            Text(when (val st = server) { is ServerState.Running -> "OpenCode ${st.version} · 127.0.0.1:${st.port}"
                is ServerState.Failed -> st.message; ServerState.Starting -> s.starting; ServerState.Stopped -> "—" })
            ListItem(headlineContent = { Text(s.providers) }, leadingContent = { Icon(Icons.Rounded.Key, null) }, modifier = Modifier.clickable { go(Screen.Providers) })
            ListItem(headlineContent = { Text(s.logs) }, leadingContent = { Icon(Icons.Rounded.Article, null) }, modifier = Modifier.clickable { go(Screen.Logs) })
            ListItem(headlineContent = { Text(s.restart) }, leadingContent = { Icon(Icons.Rounded.RestartAlt, null) }, modifier = Modifier.clickable { app.engine.restart() })
            ListItem(headlineContent = { Text(s.reinstall) }, leadingContent = { Icon(Icons.Rounded.Download, null) },
                modifier = Modifier.clickable { app.engine.stop(); app.linux.reinstallOpenCode() })
            HorizontalDivider()
            Text("OpenCode Android ${ir.opencodeapp.BuildConfig.VERSION_NAME} · OpenCode © SST/anomalyco (MIT) · proot (GPL-2.0) · Debian · Vazirmatn (OFL)",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun LogsScreen(app: App, back: () -> Unit) {
    val s = LocalStr.current
    val logs by app.engine.logs.collectAsStateWithLifecycle()
    val clip = LocalClipboardManager.current
    val list = rememberLazyListState()
    LaunchedEffect(logs.size) { if (logs.isNotEmpty()) list.scrollToItem(logs.size - 1) }
    Scaffold(topBar = { SimpleTop(s.logs, back) { IconButton({ clip.setText(AnnotatedString(logs.joinToString("\n"))) }) { Icon(Icons.Rounded.ContentCopy, s.copy) } } }) { pad ->
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            SelectionContainer(Modifier.padding(pad)) {
                LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp), state = list) {
                    items(logs) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp) }
                }
            }
        }
    }
}

/** Connected providers plus the full catalogue; an API key is saved encrypted on the phone and sent to `PUT /auth/{id}`. */
@Composable
fun ProvidersScreen(app: App, back: () -> Unit) {
    val s = LocalStr.current
    var connected by remember { mutableStateOf<List<Provider>>(emptyList()) }
    var catalog by remember { mutableStateOf<List<Provider>?>(null) }
    var loadingCatalog by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<Provider?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    val dir = "/root/projects"
    LaunchedEffect(tick) { app.hub.run({ msg = it.message }) { connected = it.configProviders(dir).providers } }
    Scaffold(topBar = { SimpleTop(s.providers, back) }, snackbarHost = { msg?.let { Snackbar(Modifier.padding(16.dp)) { Text(it) } } }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Text(s.freeModels, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item { Text(s.connected, style = MaterialTheme.typography.titleSmall) }
            items(connected, key = { "c" + it.id }) { p ->
                ListItem(headlineContent = { Text(p.name.ifBlank { p.id }) }, supportingContent = { Text("${p.id} · ${p.models.size} models") },
                    leadingContent = { Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.secondary) },
                    modifier = Modifier.clickable { editing = p })
            }
            item {
                Spacer(Modifier.height(8.dp))
                Text(s.addProvider, style = MaterialTheme.typography.titleSmall)
                if (catalog == null) Button({ loadingCatalog = true
                    app.hub.run({ msg = it.message; loadingCatalog = false }) { catalog = it.providerCatalog(dir).all.sortedBy { p -> p.name.lowercase() }; loadingCatalog = false }
                }, enabled = !loadingCatalog) { Text(if (loadingCatalog) s.loading else s.addProvider) }
                else OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text(s.search) }, singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, null) })
            }
            val shown = catalog.orEmpty().filter { query.isBlank() || it.name.contains(query, true) || it.id.contains(query, true) }.take(200)
            items(shown, key = { "a" + it.id }) { p ->
                ListItem(headlineContent = { Text(p.name.ifBlank { p.id }) }, supportingContent = { Text(p.env.joinToString().ifBlank { p.id }, maxLines = 1) },
                    modifier = Modifier.clickable { editing = p })
            }
        }
    }
    editing?.let { p ->
        var key by remember(p.id) { mutableStateOf("") }
        AlertDialog({ editing = null }, title = { Text(p.name.ifBlank { p.id }) },
            text = { Column {
                Text(p.env.joinToString(), style = MaterialTheme.typography.bodySmall)
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    OutlinedTextField(key, { key = it.trim() }, label = { Text(s.apiKey) }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                }
            } },
            confirmButton = { TextButton({
                val id = p.id; val k = key
                app.keys.setProviderKey(id, k)
                app.hub.run({ msg = it.message }) { it.setApiKey(id, k); it.disposeAll(); tick++ }
                editing = null
            }, enabled = key.isNotBlank()) { Text(s.save) } },
            dismissButton = { TextButton({
                val id = p.id
                app.keys.setProviderKey(id, null)
                app.hub.run({ msg = it.message }) { it.removeAuth(id); it.disposeAll(); tick++ }
                editing = null
            }) { Text(s.remove) } })
    }
}
