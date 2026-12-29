package ir.opencodeapp.ui

import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ir.opencodeapp.App
import ir.opencodeapp.api.*
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

private val Pretty = Json { prettyPrint = true }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatPane(app: App, dir: String, state: ProjectState, sid: String, meta: ProjectMeta, onBack: (() -> Unit)?,
             onError: (Throwable) -> Unit, onSelect: (String) -> Unit) {
    val s = LocalStr.current
    LaunchedEffect(sid) { app.hub.loadMessages(dir, sid) }
    val session = state.sessions[sid]
    val msgs = state.messages[sid]
    val busy = state.busy(sid)
    val usage = state.usage(sid)
    var model by remember(dir) { mutableStateOf(app.prefs.model(dir)) }
    var agent by remember(dir) { mutableStateOf(app.prefs.agent(dir)) }
    val modelRef = (model ?: meta.providers.default.entries.firstOrNull()?.let { "${it.key}/${it.value}" })?.let {
        ModelRef(it.substringBefore('/'), it.substringAfter('/')) }
    var menu by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().imePadding()) {
        TopAppBar(title = { Column {
            Text(session?.title?.ifBlank { null } ?: s.chat, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            val ctx = if (usage.context > 0) "${fmtTokens(usage.context)} tok" else ""
            Text(listOf(ctx, if (usage.cost > 0) "$" + "%.4f".format(usage.cost) else "").filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } }, navigationIcon = { if (onBack != null) IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, s.back) } },
            actions = {
                if (busy) IconButton({ app.hub.run(onError) { it.abort(dir, sid) } }) { Icon(Icons.Rounded.StopCircle, s.stop, tint = MaterialTheme.colorScheme.error) }
                IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, null) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(s.compact) }, { menu = false; modelRef?.let { m -> app.hub.run(onError) { it.summarize(dir, sid, m.providerID, m.modelID) } } },
                        leadingIcon = { Icon(Icons.Rounded.Compress, null) })
                    DropdownMenuItem({ Text(s.undo) }, { menu = false
                        msgs?.lastOrNull { it.info.isUser && (session?.revert == null || it.info.id < session.revert.messageID) }?.let { m ->
                            app.hub.run(onError) { it.revert(dir, sid, m.info.id) } } }, leadingIcon = { Icon(Icons.Rounded.Undo, null) })
                    if (session?.revert != null) DropdownMenuItem({ Text(s.redo) }, { menu = false; app.hub.run(onError) { it.unrevert(dir, sid) } },
                        leadingIcon = { Icon(Icons.Rounded.Redo, null) })
                    DropdownMenuItem({ Text(s.fork) }, { menu = false; app.hub.run(onError) { c -> val f = c.fork(dir, sid); app.hub.refresh(dir); onSelect(f.id) } },
                        leadingIcon = { Icon(Icons.Rounded.CallSplit, null) })
                    DropdownMenuItem({ Text(s.share) }, { menu = false; app.hub.run(onError) { c -> c.share(dir, sid) } }, leadingIcon = { Icon(Icons.Rounded.Share, null) })
                }
            })
        if (app.hub.client?.link?.collectAsState()?.value == OpenCodeClient.Link.Reconnecting) LinearProgressIndicator(Modifier.fillMaxWidth())

        val list = rememberLazyListState()
        val tail = msgs?.lastOrNull()?.let { m -> m.parts.size * 100000 + (m.parts.lastOrNull()?.text?.length ?: 0) + (m.parts.lastOrNull()?.state?.status?.length ?: 0) } ?: 0
        LaunchedEffect(msgs?.size, tail) {
            val n = list.layoutInfo.totalItemsCount
            val lastVisible = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            if (n > 0 && (lastVisible >= n - 3 || msgs?.size == 1)) list.scrollToItem(n - 1)
        }
        Box(Modifier.weight(1f)) {
            if (msgs == null) Centered { CircularProgressIndicator() }
            else LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(msgs, key = { it.info.id }) { m ->
                    val reverted = session?.revert?.messageID?.let { m.info.id >= it } == true
                    Box(Modifier.then(if (reverted) Modifier.background(Color.Transparent) else Modifier)) {
                        Column(Modifier.fillMaxWidth().then(if (reverted) Modifier.padding(0.dp) else Modifier)) {
                            if (reverted && m.info.id == session?.revert?.messageID) RevertBanner { app.hub.run(onError) { it.unrevert(dir, sid) } }
                            Box(Modifier.fillMaxWidth().then(if (reverted) Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = 0.5f)) else Modifier)) {
                                if (m.info.isUser) UserMessage(m) else AssistantMessage(m)
                            }
                        }
                    }
                }
                if (busy) item { Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                    Text(state.status[sid]?.message ?: s.working, style = MaterialTheme.typography.labelMedium) } }
                state.errors[sid]?.let { e -> item { ErrorCard(e.message) } }
            }
        }
        val todos = state.todos[sid].orEmpty()
        if (todos.isNotEmpty() && todos.any { it.status != "completed" && it.status != "cancelled" }) TodoStrip(todos)
        state.permissions.filter { it.sessionID == sid }.forEach { p -> PermissionCard(p) { reply -> app.hub.run(onError) { it.replyPermission(dir, p.id, reply) } } }
        state.questions.filter { it.sessionID == sid }.forEach { q ->
            QuestionCard(q, onAnswer = { a -> app.hub.run(onError) { it.replyQuestion(dir, q.id, a) } }, onReject = { app.hub.run(onError) { it.rejectQuestion(dir, q.id) } })
        }
        Composer(app, dir, meta, agent, modelRef, busy,
            onAgent = { agent = it; app.prefs.setAgent(dir, it) }, onPickModel = { picker = true },
            onSend = { text, files -> send(app, dir, sid, text, files, agent, modelRef, meta, onError, onSelect) },
            onStop = { app.hub.run(onError) { it.abort(dir, sid) } })
    }
    if (picker) ModelPicker(meta.providers, modelRef, { picker = false }) { m -> model = m; app.prefs.setModel(dir, m); picker = false }
}

private fun send(app: App, dir: String, sid: String, raw: String, files: List<FilePartInput>, agent: String, model: ModelRef?, meta: ProjectMeta,
                 onError: (Throwable) -> Unit, onSelect: (String) -> Unit) {
    val text = raw.trim()
    if (text.isEmpty() && files.isEmpty()) return
    when {
        text.startsWith("!") -> app.hub.run(onError) { it.shell(dir, sid, ShellBody(text.removePrefix("!").trim(), agent, model)) }
        text.startsWith("/") -> {
            val name = text.removePrefix("/").substringBefore(' ').trim()
            val args = text.substringAfter(' ', "").trim()
            when {
                name == "new" -> app.hub.run(onError) { c -> val ses = c.createSession(dir); app.hub.refresh(dir); onSelect(ses.id) }
                name == "compact" || name == "summarize" -> model?.let { m -> app.hub.run(onError) { it.summarize(dir, sid, m.providerID, m.modelID) } }
                name == "undo" -> app.hub.state(dir).value.messages[sid]?.lastOrNull { it.info.isUser }?.let { m -> app.hub.run(onError) { it.revert(dir, sid, m.info.id) } }
                name == "redo" -> app.hub.run(onError) { it.unrevert(dir, sid) }
                name == "share" -> app.hub.run(onError) { it.share(dir, sid) }
                meta.commands.any { it.name == name } -> app.hub.run(onError) {
                    it.command(dir, sid, CommandBody(name, args, agent = agent, model = model?.let { m -> "${m.providerID}/${m.modelID}" }))
                }
                else -> prompt(app, dir, sid, text, files, agent, model, onError)
            }
        }
        else -> prompt(app, dir, sid, text, files, agent, model, onError)
    }
}

private fun prompt(app: App, dir: String, sid: String, text: String, files: List<FilePartInput>, agent: String, model: ModelRef?, onError: (Throwable) -> Unit) {
    // @path mentions become file parts, the same way the TUI attaches them
    val mentions = Regex("""(?<=^|\s)@([\w./\-]+)""").findAll(text).map { m ->
        val path = m.groupValues[1]
        FilePartInput("text/plain", "file://$dir/$path", path, FileSourceRef("file", path, SourceText(m.value, m.range.first, m.range.last + 1)))
    }.toList()
    val parts = buildList<PartInput> { if (text.isNotEmpty()) add(TextPartInput(text)); addAll(mentions); addAll(files) }
    app.hub.run(onError) { it.promptAsync(dir, sid, PromptBody(parts, model, agent)) }
}

// ------------------------------------------------------------------ composer

@Composable
private fun Composer(app: App, dir: String, meta: ProjectMeta, agent: String, model: ModelRef?, busy: Boolean,
                     onAgent: (String) -> Unit, onPickModel: () -> Unit, onSend: (String, List<FilePartInput>) -> Unit, onStop: () -> Unit) {
    val s = LocalStr.current
    val ctx = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    var files by remember { mutableStateOf<List<FilePartInput>>(emptyList()) }
    var fileHits by remember { mutableStateOf<List<String>>(emptyList()) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris -> files = files + uris.mapNotNull { readAttachment(ctx, it) } }
    val mention = Regex("""(?:^|\s)@([\w./\-]*)$""").find(text)?.groupValues?.get(1)
    LaunchedEffect(mention) {
        fileHits = emptyList()
        if (mention != null) { delay(200); app.hub.run { c -> fileHits = c.findFiles(dir, mention, limit = 12) } }
    }
    val slash = if (text.startsWith("/") && ' ' !in text) text.removePrefix("/") else null
    val builtins = listOf("new", "compact", "undo", "redo", "share")
    val cmdHits = slash?.let { q -> (builtins.map { it to "" } + meta.commands.map { it.name to (it.description ?: "") }).filter { it.first.startsWith(q, true) }.take(12) }.orEmpty()

    Surface(tonalElevation = 3.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(8.dp)) {
            if (cmdHits.isNotEmpty()) Suggestions(cmdHits.map { "/" + it.first to it.second }) { text = it + " " }
            if (fileHits.isNotEmpty() && mention != null) Suggestions(fileHits.map { it to "" }) { path ->
                text = text.substring(0, text.length - mention.length) + path + " "; fileHits = emptyList()
            }
            if (files.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                files.forEach { f -> InputChip(true, { files = files - f }, { Text(f.filename ?: f.mime, maxLines = 1) }, trailingIcon = { Icon(Icons.Rounded.Close, null, Modifier.size(16.dp)) }) }
            }
            Row(verticalAlignment = Alignment.Bottom) {
                IconButton({ pick.launch("*/*") }) { Icon(Icons.Rounded.AttachFile, s.attach) }
                OutlinedTextField(text, { text = it }, Modifier.weight(1f).heightIn(min = 48.dp, max = 200.dp), placeholder = { Text(s.askPlaceholder, maxLines = 1) },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content), shape = RoundedCornerShape(20.dp))
                Spacer(Modifier.width(4.dp))
                if (busy && text.isBlank()) FilledIconButton(onStop, colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.error)) {
                    Icon(Icons.Rounded.Stop, s.stop) }
                else FilledIconButton({ onSend(text, files); text = ""; files = emptyList() }, enabled = text.isNotBlank() || files.isNotEmpty()) {
                    Icon(Icons.AutoMirrored.Rounded.Send, s.send) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                meta.agents.filter { it.isPrimary && it.hidden != true }.ifEmpty { listOf(Agent("build", mode = "primary"), Agent("plan", mode = "primary")) }.forEach { a ->
                    FilterChip(agent == a.name, { onAgent(a.name) }, { Text(a.name) }, leadingIcon = if (agent == a.name) { { Icon(Icons.Rounded.SmartToy, null, Modifier.size(16.dp)) } } else null)
                }
                AssistChip(onPickModel, { Text(model?.let { "${it.providerID}/${it.modelID}" } ?: s.model, maxLines = 1) }, leadingIcon = { Icon(Icons.Rounded.Memory, null, Modifier.size(16.dp)) })
            }
        }
    }
}

@Composable
private fun Suggestions(items: List<Pair<String, String>>, onPick: (String) -> Unit) {
    Card(Modifier.fillMaxWidth().heightIn(max = 220.dp).padding(bottom = 6.dp)) {
        LazyColumn { items(items) { (k, d) ->
            Row(Modifier.fillMaxWidth().clickable { onPick(k) }.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(k, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                if (d.isNotBlank()) { Spacer(Modifier.width(8.dp)); Text(d, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        } }
    }
}

private fun readAttachment(ctx: android.content.Context, uri: Uri): FilePartInput? = runCatching {
    val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
    var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) name = c.getString(0) ?: name }
    val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
    require(bytes.size < 15_000_000) { "too large" }
    FilePartInput(mime, "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP), name)
}.getOrNull()

@Composable
private fun ModelPicker(cp: ConfigProviders, current: ModelRef?, dismiss: () -> Unit, pick: (String) -> Unit) {
    val s = LocalStr.current
    var q by remember { mutableStateOf("") }
    AlertDialog(dismiss, title = { Text(s.model) }, confirmButton = { TextButton(dismiss) { Text(s.cancel) } }, text = {
        Column {
            OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), placeholder = { Text(s.search) }, singleLine = true)
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                cp.providers.forEach { p ->
                    val models = p.models.values.filter { q.isBlank() || it.name.contains(q, true) || it.id.contains(q, true) }.sortedBy { it.name }
                    if (models.isNotEmpty()) item { Text(p.name.ifBlank { p.id }, Modifier.padding(top = 10.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary) }
                    items(models, key = { p.id + "/" + it.id }) { m ->
                        val sel = current?.providerID == p.id && current.modelID == m.id
                        ListItem(headlineContent = { Text(m.name.ifBlank { m.id }) },
                            supportingContent = { Text(buildString { append(m.id); if (m.free) append(" · free"); m.limit?.context?.takeIf { it > 0 }?.let { append(" · ${fmtTokens(it)} ctx") } },
                                style = MaterialTheme.typography.labelSmall) },
                            trailingContent = { if (sel) Icon(Icons.Rounded.Check, null) },
                            modifier = Modifier.clickable { pick("${p.id}/${m.id}") })
                    }
                }
            }
        }
    })
}

// ------------------------------------------------------------------ messages

@Composable
private fun UserMessage(m: MessageView) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Column(Modifier.widthIn(max = 560.dp).clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)).background(MaterialTheme.colorScheme.primaryContainer).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            m.parts.forEach { p ->
                when {
                    p.type == "text" && p.synthetic != true -> SelectionContainer { Text(p.text.orEmpty(), color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content)) }
                    p.type == "file" -> FileChip(p)
                    p.type == "agent" -> AssistChip({}, { Text("@" + p.name) })
                }
            }
        }
    }
}

@Composable
private fun AssistantMessage(m: MessageView) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(listOfNotNull(m.info.agent ?: m.info.mode, m.info.modelLabel).joinToString(" · "), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        m.parts.forEach { p -> PartView(p) }
        m.info.error?.takeIf { it.name != "MessageAbortedError" }?.let { ErrorCard(it.message) }
        if (m.info.error?.name == "MessageAbortedError") Text("⏹", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun PartView(p: Part) {
    val s = LocalStr.current
    when (p.type) {
        "text" -> if (p.synthetic != true && !p.text.isNullOrBlank()) MarkdownView(p.text)
        "reasoning" -> if (!p.text.isNullOrBlank()) Reasoning(p)
        "tool" -> ToolCard(p)
        "file" -> FileChip(p)
        "step-start", "step-finish", "snapshot" -> {}
        "patch" -> AssistChip({}, { Text("✎ " + (p.files.orEmpty().joinToString { it.substringAfterLast('/') }).take(80), maxLines = 1) })
        "agent", "subtask" -> AssistChip({}, { Text("@" + (p.name ?: p.agent ?: "") + (p.description?.let { ": $it" } ?: ""), maxLines = 1) })
        "retry" -> Text("↻ ${p.error?.message ?: ""}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        "compaction" -> Row(verticalAlignment = Alignment.CenterVertically) { HorizontalDivider(Modifier.weight(1f)); Text("  ${s.compact}  ", style = MaterialTheme.typography.labelSmall); HorizontalDivider(Modifier.weight(1f)) }
        else -> Text("[${p.type}]", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun Reasoning(p: Part) {
    val s = LocalStr.current
    val done = p.time?.end != null
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { open = !open }.background(MaterialTheme.colorScheme.surfaceContainer).padding(10.dp).animateContentSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Psychology, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp))
            Text(s.thinking + if (!done) "…" else "", style = MaterialTheme.typography.labelMedium)
        }
        val t = p.text.orEmpty()
        if (open || !done) Text(if (open) t else t.takeLast(240), style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic, textDirection = TextDirection.Content),
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = if (open) Int.MAX_VALUE else 3)
    }
}

private fun toolIcon(tool: String): ImageVector = when (tool) {
    "bash" -> Icons.Rounded.Terminal; "edit", "multiedit", "patch", "apply_patch" -> Icons.Rounded.EditNote; "write" -> Icons.Rounded.NoteAdd
    "read" -> Icons.Rounded.Description; "grep", "glob", "codesearch" -> Icons.Rounded.Search; "list" -> Icons.Rounded.FolderOpen
    "webfetch", "websearch" -> Icons.Rounded.Public; "todowrite", "todoread" -> Icons.Rounded.Checklist; "task" -> Icons.Rounded.AccountTree
    "question" -> Icons.Rounded.Help; else -> Icons.Rounded.Build
}

private fun toolSummary(p: Part): String {
    val i = p.state?.input
    return p.state?.title?.takeIf { it.isNotBlank() } ?: i.str("description") ?: i.str("command") ?: i.str("filePath") ?: i.str("path")
        ?: i.str("pattern") ?: i.str("url") ?: i.str("query") ?: ""
}

@Composable
private fun ToolCard(p: Part) {
    val s = LocalStr.current
    val st = p.state ?: ToolState()
    var open by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(1.dp, if (st.status == "error") cs.error else cs.outlineVariant, RoundedCornerShape(12.dp))
        .clickable { open = !open }.padding(10.dp).animateContentSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(toolIcon(p.tool.orEmpty()), null, Modifier.size(18.dp), tint = cs.primary); Spacer(Modifier.width(8.dp))
            Text(p.tool.orEmpty(), style = MaterialTheme.typography.labelLarge); Spacer(Modifier.width(8.dp))
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(toolSummary(p), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                    color = cs.onSurfaceVariant)
            }
            when (st.status) {
                "pending", "running" -> CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                "completed" -> Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = cs.secondary)
                "error" -> Icon(Icons.Rounded.Close, null, Modifier.size(16.dp), tint = cs.error)
            }
        }
        if (p.tool == "todowrite") st.input?.get("todos")?.let { el ->
            runCatching { OcJson.decodeFromJsonElement(kotlinx.serialization.builtins.ListSerializer(Todo.serializer()), el) }.getOrNull()?.forEach { TodoRow(it) } }
        val diff = st.metadata.str("diff")
        if (diff != null && (open || st.status == "completed")) DiffView(diff, maxLines = if (open) 400 else 12)
        if (open) {
            st.input?.takeIf { it.isNotEmpty() }?.let { Mono(s.input, if (p.tool == "bash") it.str("command") ?: it.asText() else Pretty.encodeToString(JsonElement.serializer(), it)) }
            st.output?.takeIf { it.isNotBlank() }?.let { Mono(s.output, it.take(20_000)) }
        }
        st.error?.let { Text(it, color = cs.error, style = MaterialTheme.typography.bodySmall, maxLines = if (open) 50 else 3) }
    }
}

@Composable
private fun Mono(label: String, text: String) {
    Text(label, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        SelectionContainer {
            Text(text, Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(ir.opencodeapp.ui.theme.StudioTheme.colors.terminalBg)
                .horizontalScroll(rememberScrollState()).padding(8.dp), style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, lineHeight = 16.sp,
                color = ir.opencodeapp.ui.theme.StudioTheme.colors.terminalText), softWrap = false)
        }
    }
}

@Composable
fun DiffView(patch: String, maxLines: Int = 400) {
    val lines = patch.lines().filter { !it.startsWith("Index:") && !it.startsWith("====") }.take(maxLines)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).background(ir.opencodeapp.ui.theme.StudioTheme.colors.terminalBg)
            .horizontalScroll(rememberScrollState()).padding(6.dp)) {
            lines.forEach { l ->
                val c = when { l.startsWith("+++") || l.startsWith("---") -> Color(0xFF9AA4C0); l.startsWith("+") -> Color(0xFF7EE787); l.startsWith("-") -> Color(0xFFFF7B72)
                    l.startsWith("@@") -> Color(0xFF79C0FF); else -> Color(0xFFC9D1D9) }
                Text(l, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp, color = c, softWrap = false)
            }
        }
    }
}

@Composable
private fun FileChip(p: Part) {
    AssistChip({}, { Text(p.filename ?: p.source?.path ?: p.mime ?: "file", maxLines = 1) },
        leadingIcon = { Icon(if (p.mime?.startsWith("image/") == true) Icons.Rounded.Image else Icons.Rounded.Description, null, Modifier.size(16.dp)) })
}

@Composable
private fun ErrorCard(msg: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        SelectionContainer { Text(msg, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun RevertBanner(redo: () -> Unit) {
    val s = LocalStr.current
    Card(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Undo, null, Modifier.size(16.dp)); Spacer(Modifier.width(8.dp))
            Text(s.reverted, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(redo) { Text(s.redo) }
        }
    }
}

@Composable
private fun TodoStrip(todos: List<Todo>) {
    val s = LocalStr.current
    var open by remember { mutableStateOf(false) }
    val done = todos.count { it.status == "completed" }
    Surface(tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth().clickable { open = !open }) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp).animateContentSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Checklist, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp))
                Text("${s.todos}  ${s.num(done)}/${s.num(todos.size)}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                todos.firstOrNull { it.status == "in_progress" }?.let { Text(it.content, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(2f)) }
            }
            if (open) todos.forEach { TodoRow(it) }
        }
    }
}

@Composable
private fun PermissionCard(p: PermissionRequest, reply: (String) -> Unit) {
    val s = LocalStr.current
    Card(Modifier.fillMaxWidth().padding(8.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Shield, null); Spacer(Modifier.width(8.dp))
                Text("${s.permission}: ${p.permission}", style = MaterialTheme.typography.titleSmall)
            }
            val detail = p.metadata.str("command") ?: p.metadata.str("filepath") ?: p.patterns.joinToString("\n")
            Mono(p.permission, detail)
            p.metadata.str("diff")?.let { DiffView(it, 60) }
            if (p.always.isNotEmpty()) Text("${s.allowAlways}: " + p.always.joinToString(), style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ reply("once") }) { Text(s.allowOnce) }
                OutlinedButton({ reply("always") }) { Text(s.allowAlways) }
                TextButton({ reply("reject") }) { Text(s.reject, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@Composable
private fun QuestionCard(q: QuestionRequest, onAnswer: (List<List<String>>) -> Unit, onReject: () -> Unit) {
    val s = LocalStr.current
    val picks = remember(q.id) { mutableStateListOf<MutableList<String>>().apply { repeat(q.questions.size) { add(mutableListOf()) } } }
    val custom = remember(q.id) { mutableStateListOf<String>().apply { repeat(q.questions.size) { add("") } } }
    var tick by remember { mutableIntStateOf(0) }
    Card(Modifier.fillMaxWidth().padding(8.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(12.dp).heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(s.question, style = MaterialTheme.typography.titleSmall)
            q.questions.forEachIndexed { i, qi ->
                Text(qi.question, style = MaterialTheme.typography.bodyMedium)
                key(tick) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        qi.options.forEach { o ->
                            val sel = o.label in picks[i]
                            FilterChip(sel, { if (sel) picks[i].remove(o.label) else { if (!qi.multiple) picks[i].clear(); picks[i].add(o.label) }; tick++ }, { Text(o.label) })
                        }
                    }
                }
                if (qi.custom) OutlinedTextField(custom[i], { custom[i] = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(s.answer) })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ onAnswer(q.questions.indices.map { i -> picks[i].toList() + listOfNotNull(custom[i].trim().ifBlank { null }) }) }) { Text(s.answer) }
                TextButton(onReject) { Text(s.skip) }
            }
        }
    }
}

fun fmtTokens(t: Double): String = when { t >= 1_000_000 -> "%.1fM".format(t / 1_000_000); t >= 1000 -> "%.1fk".format(t / 1000); else -> t.toInt().toString() }

