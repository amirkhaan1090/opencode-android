package ir.opencodeapp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.opencodeapp.App
import ir.opencodeapp.api.FileNode
import ir.opencodeapp.api.Project
import ir.opencodeapp.engine.ServerState
import ir.opencodeapp.remote.ConnLink
import ir.opencodeapp.remote.RemoteHost
import ir.opencodeapp.remote.ServerConfig
import kotlinx.coroutines.launch

private fun Str.x(f: String, e: String) = if (fa) f else e

@Composable
fun Root(app: App) {
    val server by app.remote.state.collectAsStateWithLifecycle()
    val st = server
    if (st !is ServerState.Running) { ConnectScreen(app, st); return }
    var stack by remember(st) { mutableStateOf(listOf<Screen>(Screen.Home)) }
    val go: (Screen) -> Unit = { stack = stack + it }
    val back: () -> Unit = { if (stack.size > 1) stack = stack.dropLast(1) }
    BackHandler(stack.size > 1) { back() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (val s = stack.last()) {
            Screen.Settings -> {
                val cur by app.remote.current.collectAsStateWithLifecycle()
                SettingsScreen(app, back, go, "OpenCode Remote ${ir.opencodeapp.BuildConfig.VERSION_NAME} · OpenCode © SST/anomalyco (MIT) · Vazirmatn (OFL)") {
                    val str = LocalStr.current
                    Text(str.x("سرور", "Server"), style = MaterialTheme.typography.titleSmall)
                    Text("OpenCode ${st.version} · ${cur?.url ?: ""}", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    ListItem(headlineContent = { Text(str.x("قطع اتصال / تغییر سرور", "Disconnect / switch server")) },
                        leadingContent = { Icon(Icons.Rounded.LinkOff, null) },
                        modifier = Modifier.clickable { app.servers.setLast(null); app.remote.disconnect() })
                }
            }
            Screen.Providers -> ProvidersScreen(app, back)
            is Screen.Project -> WorkspaceScreen(app, s.dir, back, go)
            else -> RemoteHome(app, go)
        }
    }
}

// ------------------------------------------------------------------ connect

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(app: App, state: ServerState) {
    val s = LocalStr.current
    val scope = rememberCoroutineScope()
    val clip = LocalClipboardManager.current
    val saved by app.servers.list.collectAsStateWithLifecycle()
    val link by app.pendingLink.collectAsStateWithLifecycle()
    var id by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("opencode") }
    var pass by remember { mutableStateOf("") }
    var trust by remember { mutableStateOf(false) }
    var fp by remember { mutableStateOf("") }
    var dir by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<RemoteHost.Check?>(null) }
    var busy by remember { mutableStateOf(false) }
    var formError by remember { mutableStateOf<String?>(null) }

    fun fill(c: ServerConfig, p: String) {
        id = c.id; name = c.name; url = c.url; user = c.user; pass = p; trust = c.fingerprint != null; fp = c.fingerprint.orEmpty(); dir = c.dir
        result = null; formError = null
    }
    fun fillLink(l: String) = runCatching { ConnLink.parse(l) }.onSuccess { fill(it.config, it.password) }.onFailure { formError = it.message }
    LaunchedEffect(link) { link?.let { fillLink(it); app.pendingLink.value = null } }

    fun build(): ServerConfig? = runCatching {
        ServerConfig(id = id ?: java.util.UUID.randomUUID().toString(), name = name.trim(), url = ConnLink.normalizeUrl(url),
            user = user.trim().ifEmpty { "opencode" }, fingerprint = if (trust) ConnLink.normalizeFingerprint(fp) else null, dir = dir)
    }.onFailure { formError = it.message }.getOrNull()?.also { formError = null }

    Scaffold(topBar = { TopAppBar(title = { Text(s.x("اتصال به سرور OpenCode", "Connect to an OpenCode server")) }) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).widthIn(max = 640.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (state) {
                ServerState.Starting -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp)); Spacer(Modifier.width(12.dp)); Text(s.x("در حال اتصال…", "Connecting…"))
                }
                is ServerState.Failed -> ErrorCard(state.message, state.detail)
                else -> {}
            }
            if (saved.isNotEmpty()) {
                Text(s.x("سرورهای ذخیره‌شده", "Saved servers"), style = MaterialTheme.typography.titleSmall)
                saved.forEach { c ->
                    Card(Modifier.fillMaxWidth().clickable {
                        val p = app.servers.password(c.id).orEmpty(); app.servers.setLast(c.id); app.remote.connect(c, p)
                    }) {
                        ListItem(headlineContent = { Text(c.label) },
                            supportingContent = { Text(c.url + (if (c.fingerprint != null) "  🔒" else ""), fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                            leadingContent = { Icon(Icons.Rounded.Dns, null) },
                            trailingContent = { Row {
                                IconButton({ fill(c, app.servers.password(c.id).orEmpty()) }) { Icon(Icons.Rounded.Edit, s.x("ویرایش", "Edit")) }
                                IconButton({ app.servers.remove(c.id) }) { Icon(Icons.Rounded.Delete, s.delete) }
                            } })
                    }
                }
                HorizontalDivider()
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (id == null) s.x("سرور جدید", "New server") else s.x("ویرایش سرور", "Edit server"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton({ clip.getText()?.text?.let { fillLink(it) } }) { Icon(Icons.Rounded.ContentPaste, null); Spacer(Modifier.width(6.dp)); Text(s.x("چسباندن لینک اتصال", "Paste connection link")) }
            }
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(s.x("نام (اختیاری)", "Name (optional)")) }, singleLine = true)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(url, { url = it.trim() }, Modifier.fillMaxWidth(), label = { Text(s.x("آدرس سرور", "Server URL")) },
                        placeholder = { Text("https://host:8443") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    OutlinedTextField(user, { user = it.trim() }, Modifier.fillMaxWidth(), label = { Text(s.x("نام کاربری", "Username")) }, singleLine = true)
                    OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth(), label = { Text(s.x("رمز عبور", "Password")) }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                }
            }
            Row(Modifier.fillMaxWidth().clickable { trust = !trust }, verticalAlignment = Alignment.CenterVertically) {
                Text(s.x("اعتماد به گواهی خودامضا (با اثر انگشت)", "Trust self-signed certificate (pinned)"), Modifier.weight(1f)); Switch(trust, { trust = it })
            }
            if (trust) CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                OutlinedTextField(fp, { fp = it.trim() }, Modifier.fillMaxWidth(), label = { Text("SHA-256 fingerprint") },
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp))
            }
            formError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            when (val r = result) {
                is RemoteHost.Check.Ok -> Text(s.x("✔ اتصال برقرار است · OpenCode ${r.version}", "✔ Connected · OpenCode ${r.version}"), color = MaterialTheme.colorScheme.primary)
                is RemoteHost.Check.Fail -> {
                    ErrorCard(r.message, r.detail)
                    if (r.fingerprint != null && r.fingerprint != fp) {
                        Text(s.x("اثر انگشت گواهی ارائه‌شده توسط سرور:", "Certificate presented by the server:"), style = MaterialTheme.typography.labelMedium)
                        Text(r.fingerprint, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        OutlinedButton({ fp = r.fingerprint; trust = true; result = null }) {
                            Text(s.x("با خروجی نصب یکی است؛ اعتماد کن", "It matches the installer output; trust it")) }
                    }
                }
                null -> {}
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ build()?.let { c -> busy = true; scope.launch { result = app.remote.check(c, pass).first; busy = false } } }, enabled = !busy && url.isNotBlank()) {
                    if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text(s.x("آزمایش اتصال", "Test connection"))
                }
                Button({ build()?.let { c -> app.servers.save(c, pass); app.servers.setLast(c.id); app.remote.connect(c, pass) } }, enabled = url.isNotBlank()) {
                    Text(s.x("ذخیره و اتصال", "Save & connect")) }
            }
            Text(s.x("رمز عبور با کلید امن اندروید (Keystore) رمزنگاری و ذخیره می‌شود. برای سرور، اسکریپت bridge/install.sh مخزن را اجرا کن؛ در پایان لینک اتصال را چاپ می‌کند.",
                "Passwords are encrypted with the Android Keystore. On the server run the repo's bridge/install.sh; it prints a connection link."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ErrorCard(msg: String, detail: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(12.dp)) {
            Text(msg, color = MaterialTheme.colorScheme.onErrorContainer)
            Detail(detail)
        }
    }
}

// ------------------------------------------------------------------ projects on the server

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteHome(app: App, go: (Screen) -> Unit) {
    val s = LocalStr.current
    val cur by app.remote.current.collectAsStateWithLifecycle()
    var projects by remember { mutableStateOf<List<Project>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { app.hub.run({ error = RemoteHost.message(it) }) { c ->
        projects = c.projects().filter { it.worktree.isNotBlank() && it.worktree != "/" }.sortedByDescending { it.time.updated ?: it.time.created ?: 0.0 } } }
    Scaffold(
        topBar = { TopAppBar(title = { Column { Text(s.projects); Text(cur?.label.orEmpty(), style = MaterialTheme.typography.labelSmall) } }, actions = {
            IconButton({ go(Screen.Providers) }) { Icon(Icons.Rounded.Key, s.providers) }
            IconButton({ go(Screen.Settings) }) { Icon(Icons.Rounded.Settings, s.settings) }
        }) },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { picking = true }, icon = { Icon(Icons.Rounded.FolderOpen, null) },
            text = { Text(s.x("باز کردن پوشه", "Open folder")) }) },
    ) { pad ->
        val list = projects
        when {
            error != null -> Text(error!!, Modifier.padding(pad).padding(24.dp), color = MaterialTheme.colorScheme.error)
            list == null -> Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(s.x("هنوز پروژه‌ای روی سرور باز نشده. «باز کردن پوشه» را بزن.", "No projects yet. Tap “Open folder”."), Modifier.padding(32.dp), textAlign = TextAlign.Center) }
            else -> LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(list, key = { it.id }) { p ->
                    Card(Modifier.fillMaxWidth().clickable { go(Screen.Project(p.worktree)) }) {
                        ListItem(headlineContent = { Text(p.name ?: p.worktree.substringAfterLast('/')) },
                            supportingContent = { Text(p.worktree, fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                            leadingContent = { Icon(Icons.Rounded.Folder, null) })
                    }
                }
            }
        }
    }
    if (picking) DirPicker(app, cur?.dir ?: projects?.firstOrNull()?.worktree?.substringBeforeLast('/')?.ifEmpty { "/" } ?: "/",
        { picking = false }) { picking = false; go(Screen.Project(it)) }
}

/** Browses directories on the server (GET /file with ?directory=) or takes a typed absolute path. */
@Composable
private fun DirPicker(app: App, start: String, dismiss: () -> Unit, open: (String) -> Unit) {
    val s = LocalStr.current
    var path by remember { mutableStateOf(start) }
    var typed by remember { mutableStateOf(start) }
    var dirs by remember { mutableStateOf<List<FileNode>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(path) {
        dirs = null; err = null; typed = path
        app.hub.run({ err = RemoteHost.message(it) }) { c -> dirs = c.listFiles(path, ".").filter { it.type == "directory" }.sortedBy { it.name.lowercase() } }
    }
    fun child(n: FileNode) = n.absolute.ifBlank { path.trimEnd('/') + "/" + n.name }
    AlertDialog(dismiss, title = { Text(s.x("انتخاب پوشه روی سرور", "Pick a server folder")) },
        text = {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(typed, { typed = it.trim() }, Modifier.fillMaxWidth(), singleLine = true,
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                        trailingIcon = { IconButton({ if (typed.startsWith("/")) path = typed.trimEnd('/').ifEmpty { "/" } }) { Icon(Icons.Rounded.ArrowForward, null) } })
                    err?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        if (path != "/") item { ListItem(headlineContent = { Text("..") }, leadingContent = { Icon(Icons.Rounded.ArrowUpward, null) },
                            modifier = Modifier.clickable { path = path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" } }) }
                        val d = dirs
                        if (d == null && err == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        items(d.orEmpty(), key = { it.path }) { n ->
                            ListItem(headlineContent = { Text(n.name) }, leadingContent = { Icon(Icons.Rounded.Folder, null) }, modifier = Modifier.clickable { path = child(n) })
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ open(typed.trimEnd('/').ifEmpty { "/" }) }, enabled = typed.startsWith("/")) { Text(s.x("باز کن", "Open")) } },
        dismissButton = { TextButton(dismiss) { Text(s.cancel) } })
}
