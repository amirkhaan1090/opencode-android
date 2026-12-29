package ir.opencodeapp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.opencodeapp.App
import ir.opencodeapp.api.*
import ir.opencodeapp.progress.Fa

/** What the composer needs from the server for one project. */
data class ProjectMeta(
    val agents: List<Agent> = emptyList(),
    val commands: List<Command> = emptyList(),
    val providers: ConfigProviders = ConfigProviders(),
)

/**
 * One project: sessions + chat. Phone = list → chat (single pane); ≥ 720dp (tablet, landscape, unfolded) = list beside
 * chat; ≥ 1100dp = a third pane with the session's to-do list and changed files.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceScreen(app: App, dir: String, back: () -> Unit, go: (Screen) -> Unit) {
    val s = LocalStr.current
    val state by app.hub.state(dir).collectAsStateWithLifecycle()
    var meta by remember { mutableStateOf(ProjectMeta()) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val onError: (Throwable) -> Unit = { e -> scope.launchSnack(snack, (e as? ApiException)?.serverMessage ?: e.message ?: e.toString()) }
    LaunchedEffect(dir) {
        app.hub.refresh(dir)
        app.hub.run(onError) { c ->
            val agents = runCatching { c.agents(dir) }.getOrDefault(emptyList())
            val cmds = runCatching { c.commands(dir) }.getOrDefault(emptyList())
            meta = ProjectMeta(agents, cmds, c.configProviders(dir))
        }
    }
    val newSession: () -> Unit = { app.hub.run(onError) { c -> val ses = c.createSession(dir); app.hub.refresh(dir); selected = ses.id } }
    val name = dir.substringAfterLast('/')

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 720.dp
        val extra = maxWidth >= 1100.dp
        val list: @Composable (Modifier) -> Unit = { m ->
            SessionList(app, dir, state, selected, m, onSelect = { selected = it }, onNew = newSession, onError = onError)
        }
        Scaffold(snackbarHost = { SnackbarHost(snack) }, topBar = {
            if (wide || selected == null) TopAppBar(title = { Column {
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(dir, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } }, navigationIcon = { IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, s.back) } },
                actions = { IconButton({ go(Screen.Providers) }) { Icon(Icons.Rounded.Key, s.providers) } })
        }, floatingActionButton = {
            if (!wide && selected == null) ExtendedFloatingActionButton(onClick = newSession, icon = { Icon(Icons.Rounded.Add, null) }, text = { Text(s.newSession) })
        }) { pad ->
            val m = Modifier.padding(pad).fillMaxSize()
            if (wide) Row(m) {
                list(Modifier.width(300.dp).fillMaxHeight())
                VerticalDivider()
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    val sid = selected
                    if (sid == null) Centered { Button(newSession) { Text(s.newSession) } }
                    else ChatPane(app, dir, state, sid, meta, onBack = null, onError = onError, onSelect = { selected = it })
                }
                if (extra && selected != null) { VerticalDivider(); SidePanel(state, selected!!, Modifier.width(300.dp).fillMaxHeight()) }
            } else {
                val sid = selected
                if (sid == null) list(m)
                else {
                    BackHandler { selected = null }
                    Box(m) { ChatPane(app, dir, state, sid, meta, onBack = { selected = null }, onError = onError, onSelect = { selected = it }) }
                }
            }
        }
    }
}

private fun kotlinx.coroutines.CoroutineScope.launchSnack(h: SnackbarHostState, msg: String) {
    launch { h.showSnackbar(msg.take(300)) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SessionList(app: App, dir: String, state: ProjectState, selected: String?, modifier: Modifier,
                        onSelect: (String) -> Unit, onNew: () -> Unit, onError: (Throwable) -> Unit) {
    val s = LocalStr.current
    var menuFor by remember { mutableStateOf<Session?>(null) }
    var renaming by remember { mutableStateOf<Session?>(null) }
    val sessions = state.sortedSessions.filter { it.parentID == null }
    LazyColumn(modifier, contentPadding = PaddingValues(8.dp, 8.dp, 8.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(s.sessions, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                IconButton(onNew) { Icon(Icons.Rounded.AddComment, s.newSession) }
            }
        }
        if (sessions.isEmpty()) item { Text(s.noSessions, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(sessions, key = { it.id }) { ses ->
            val busy = state.busy(ses.id)
            val sel = ses.id == selected
            Box {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(if (sel) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
                    .combinedClickable(onClick = { onSelect(ses.id) }, onLongClick = { menuFor = ses })
                    .padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(ses.title.ifBlank { ses.slug ?: ses.id }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        val meta = buildString {
                            append(if (s.fa) Fa.relative(ses.updatedAt) else java.text.DateFormat.getDateTimeInstance().format(java.util.Date(ses.updatedAt)))
                            ses.summary?.takeIf { it.files > 0 }?.let { append(" · +${it.additions.toInt()} −${it.deletions.toInt()}") }
                        }
                        Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    if (state.permissions.any { it.sessionID == ses.id }) Icon(Icons.Rounded.Shield, null, tint = MaterialTheme.colorScheme.error)
                    IconButton({ menuFor = ses }) { Icon(Icons.Rounded.MoreVert, null) }
                }
                DropdownMenu(menuFor?.id == ses.id, { menuFor = null }) {
                    DropdownMenuItem({ Text(s.rename) }, { renaming = ses; menuFor = null }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                    DropdownMenuItem({ Text(s.fork) }, { menuFor = null; app.hub.run(onError) { c -> val f = c.fork(dir, ses.id); app.hub.refresh(dir); onSelect(f.id) } },
                        leadingIcon = { Icon(Icons.Rounded.CallSplit, null) })
                    DropdownMenuItem({ Text(s.delete) }, { menuFor = null; app.hub.run(onError) { c -> c.deleteSession(dir, ses.id); app.hub.refresh(dir) } },
                        leadingIcon = { Icon(Icons.Rounded.Delete, null) })
                }
            }
        }
    }
    renaming?.let { ses ->
        var t by remember(ses.id) { mutableStateOf(ses.title) }
        AlertDialog({ renaming = null }, title = { Text(s.rename) }, text = { OutlinedTextField(t, { t = it }, singleLine = true) },
            confirmButton = { TextButton({ val title = t; renaming = null; app.hub.run(onError) { c -> c.renameSession(dir, ses.id, title) } }) { Text(s.save) } },
            dismissButton = { TextButton({ renaming = null }) { Text(s.cancel) } })
    }
}

@Composable
fun SidePanel(state: ProjectState, sid: String, modifier: Modifier) {
    val s = LocalStr.current
    LazyColumn(modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { Text(s.todos, style = MaterialTheme.typography.titleSmall) }
        items(state.todos[sid].orEmpty()) { TodoRow(it) }
        item { Spacer(Modifier.height(12.dp)); Text(s.files, style = MaterialTheme.typography.titleSmall) }
        items(state.diffs[sid].orEmpty()) { d ->
            Text("${d.name}  +${d.additions.toInt()} −${d.deletions.toInt()}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun TodoRow(t: Todo) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(when (t.status) { "completed" -> Icons.Rounded.CheckCircle; "in_progress" -> Icons.Rounded.Pending; "cancelled" -> Icons.Rounded.Cancel
            else -> Icons.Rounded.RadioButtonUnchecked }, null, Modifier.size(18.dp),
            tint = if (t.status == "completed") MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(t.content, style = MaterialTheme.typography.bodySmall)
    }
}
