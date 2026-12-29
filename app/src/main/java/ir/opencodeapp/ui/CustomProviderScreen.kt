package ir.opencodeapp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ir.opencodeapp.App
import ir.opencodeapp.api.ApiType
import ir.opencodeapp.api.CustomModel
import ir.opencodeapp.api.CustomProvider
import ir.opencodeapp.api.CustomProviders
import ir.opencodeapp.api.ProbeResult
import kotlinx.coroutines.launch

/** Saved custom providers (phone-side copy; the server keeps its own in the global opencode config). */
fun loadCustom(app: App) = CustomProviders.decode(app.prefs.customProviders())

@Composable
private fun Ltr(content: @Composable () -> Unit) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)

/** Add / edit / delete an OpenAI-compatible provider. [initial] null = new. */
@Composable
fun CustomProviderScreen(app: App, initial: CustomProvider?, close: () -> Unit) {
    val s = LocalStr.current
    fun tr(f: String, e: String) = if (s.fa) f else e
    BackHandler(onBack = close)
    val scope = rememberCoroutineScope()
    val isNew = initial == null
    var id by remember { mutableStateOf(initial?.id.orEmpty()) }
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var base by remember { mutableStateOf(initial?.baseURL.orEmpty()) }
    var key by remember { mutableStateOf("") }
    var api by remember { mutableStateOf(initial?.api ?: ApiType.Chat) }
    var headersText by remember { mutableStateOf(initial?.headers?.entries?.joinToString("\n") { "${it.key}: ${it.value}" }.orEmpty()) }
    val models = remember { mutableStateListOf<CustomModel>().apply { addAll(initial?.models.orEmpty()) } }
    var fetched by remember { mutableStateOf<List<String>?>(null) }
    var query by remember { mutableStateOf("") }
    var mId by remember { mutableStateOf("") }; var mName by remember { mutableStateOf("") }
    var mCtx by remember { mutableStateOf("") }; var mOut by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    val tests = remember { mutableStateMapOf<String, ProbeResult?>() }
    var confirmDelete by remember { mutableStateOf(false) }

    val savedKey = initial?.let { app.keys.providerKeys()[it.id] }.orEmpty()
    fun effKey() = key.ifBlank { savedKey }
    fun headers() = headersText.lines().mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim() to l.substring(it + 1).trim() } }
        .filter { it.first.isNotBlank() }.toMap()
    fun current() = CustomProvider(id.trim(), name.trim(), CustomProviders.normalizeBase(base), api, headers(), models.toList())
    val idOk = CustomProviders.validId(id.trim())
    val canSave = idOk && base.startsWith("http") && models.isNotEmpty() && effKey().isNotBlank() && !busy

    Scaffold(topBar = { SimpleTop(if (isNew) tr("ارائه‌دهنده سفارشی", "Custom provider") else initial!!.name.ifBlank { initial.id }, close) }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Ltr {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(id, { id = it.lowercase().trim() }, Modifier.fillMaxWidth(), enabled = isNew, singleLine = true,
                        label = { Text(tr("شناسه (مثلاً my-llm)", "ID (slug, e.g. my-llm)")) }, isError = id.isNotEmpty() && !idOk)
                    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("نام نمایشی", "Display name")) })
                    OutlinedTextField(base, { base = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Base URL") },
                        placeholder = { Text("https://api.example.com/v1") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    OutlinedTextField(key, { key = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(s.apiKey) },
                        placeholder = { if (savedKey.isNotBlank()) Text(tr("خالی = همان کلید قبلی", "empty = keep saved key")) },
                        visualTransformation = PasswordVisualTransformation())
                }
            }
            Text(tr("نوع API", "API type"), style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(api == ApiType.Chat, { api = ApiType.Chat }, { Text("OpenAI Chat Completions") })
                FilterChip(api == ApiType.Responses, { api = ApiType.Responses }, { Text("OpenAI Responses") })
            }
            Ltr {
                OutlinedTextField(headersText, { headersText = it }, Modifier.fillMaxWidth(), minLines = 1, maxLines = 4,
                    label = { Text(tr("هدرهای اضافه (اختیاری، هر خط Name: value)", "Extra headers (optional, Name: value per line)")) })
            }

            HorizontalDivider()
            Text(tr("مدل‌ها", "Models"), style = MaterialTheme.typography.titleSmall)
            Button({
                busy = true; msg = null
                scope.launch {
                    runCatching { CustomProviders.fetchModels(base, effKey(), headers()) }
                        .onSuccess { fetched = it; if (it.isEmpty()) msg = tr("فهرست مدل خالی بود", "The model list was empty") }
                        .onFailure { msg = tr("دریافت مدل‌ها ناموفق: ", "Fetching models failed: ") + it.message }
                    busy = false
                }
            }, enabled = base.startsWith("http") && !busy) { Text(tr("دریافت مدل‌ها", "Fetch models")) }
            fetched?.let { all ->
                Ltr {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(s.search) },
                        leadingIcon = { Icon(Icons.Rounded.Search, null) })
                }
                val shown = all.filter { query.isBlank() || it.contains(query, true) }
                Text(tr("${shown.size} از ${all.size}", "${shown.size} of ${all.size}"), style = MaterialTheme.typography.bodySmall)
                shown.take(150).forEach { m ->
                    val on = models.any { it.id == m }
                    Ltr {
                        Row(Modifier.fillMaxWidth().clickable { if (on) models.removeAll { it.id == m } else models.add(CustomModel(m)) },
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(on, { if (on) models.removeAll { x -> x.id == m } else models.add(CustomModel(m)) })
                            Text(m, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                        }
                    }
                }
                if (shown.size > 150) Text(tr("برای دیدن بقیه جستجو کن", "Search to see the rest"), style = MaterialTheme.typography.bodySmall)
            }

            Text(tr("افزودن دستی مدل", "Add a model by name"), style = MaterialTheme.typography.titleSmall)
            Ltr {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(mId, { mId = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("نام مدل (model id)", "Model id")) })
                    OutlinedTextField(mName, { mName = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("نام نمایشی (اختیاری)", "Display name (optional)")) })
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(mCtx, { mCtx = it.filter(Char::isDigit) }, Modifier.weight(1f), singleLine = true, label = { Text("context") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        OutlinedTextField(mOut, { mOut = it.filter(Char::isDigit) }, Modifier.weight(1f), singleLine = true, label = { Text("output") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    }
                }
            }
            OutlinedButton({
                models.removeAll { it.id == mId }
                models.add(CustomModel(mId, mName.trim(), mCtx.toIntOrNull(), mOut.toIntOrNull()))
                mId = ""; mName = ""; mCtx = ""; mOut = ""
            }, enabled = mId.isNotBlank()) { Icon(Icons.Rounded.Add, null); Text(tr("افزودن", "Add")) }

            if (models.isNotEmpty()) Text(tr("مدل‌های انتخاب‌شده", "Selected models"), style = MaterialTheme.typography.titleSmall)
            models.toList().forEach { m ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp)) {
                        Ltr {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(m.name.ifBlank { m.id }, style = MaterialTheme.typography.bodyMedium)
                                    if (m.name.isNotBlank() || m.context != null) Text(m.id + (m.context?.let { " · ctx $it" } ?: "") + (m.output?.let { " · out $it" } ?: ""),
                                        style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                                }
                                TextButton({
                                    tests[m.id] = null
                                    scope.launch { tests[m.id] = CustomProviders.testModel(current(), effKey(), m.id) }
                                }, enabled = base.startsWith("http") && tests.containsKey(m.id).let { !it || tests[m.id] != null }) {
                                    Text(tr("آزمایش", "Test"))
                                }
                                IconButton({ models.remove(m); tests.remove(m.id) }) { Icon(Icons.Rounded.Close, s.remove) }
                            }
                        }
                        if (tests.containsKey(m.id)) {
                            val r = tests[m.id]
                            if (r == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                            else {
                                Text(if (r.ok) tr("✔ کار می‌کند · ${r.millis} میلی‌ثانیه", "✔ OK · ${r.millis} ms") else tr("✖ خطا · ${r.millis} میلی‌ثانیه", "✖ Error · ${r.millis} ms"),
                                    color = if (r.ok) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error)
                                if (!r.ok) Ltr { SelectionContainer { Text(r.text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, maxLines = 12) } }
                            }
                        }
                    }
                }
            }

            HorizontalDivider()
            Text(tr("OpenCode بستهٔ npm این ارائه‌دهنده (${api.npm}) را در اولین استفاده خودش نصب می‌کند؛ سرور باید به اینترنت دسترسی داشته باشد. اگر نصب نشود، خطا در گفتگو نمایش داده می‌شود.",
                "OpenCode installs this provider's npm package (${api.npm}) on first use, so the server needs internet. If that fails, the error shows in the chat."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            msg?.let { Ltr { SelectionContainer { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) } } }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({
                    val p = current(); val k = effKey()
                    busy = true; msg = null
                    app.hub.run({ msg = tr("ذخیره روی سرور ناموفق: ", "Saving on the server failed: ") + it.message; busy = false }) { c ->
                        app.keys.setProviderKey(p.id, k)
                        app.prefs.setCustomProviders(CustomProviders.encode(loadCustom(app).filter { it.id != p.id } + p))
                        val how = CustomProviders.register(c, app.hub.engine, p, k)
                        app.hub.engine.log("✔ custom provider ${p.id} saved via $how")
                        busy = false
                        close()
                    }
                }, enabled = canSave) { Text(s.save) }
                if (!isNew) OutlinedButton({ confirmDelete = true }, enabled = !busy) { Text(s.delete) }
            }
            if (!canSave && !busy) Text(tr("برای ذخیره: شناسه معتبر، Base URL، کلید و دست‌کم یک مدل لازم است.", "To save: a valid id, Base URL, key and at least one model."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (confirmDelete) AlertDialog({ confirmDelete = false }, title = { Text(s.delete + "؟") }, text = { Text(initial?.id.orEmpty()) },
        confirmButton = { TextButton({
            confirmDelete = false
            val pid = initial!!.id
            app.keys.setProviderKey(pid, null)
            app.prefs.setCustomProviders(CustomProviders.encode(loadCustom(app).filter { it.id != pid }))
            app.hub.run({ msg = it.message }) { c -> CustomProviders.unregister(c, app.hub.engine, pid) }
            close()
        }) { Text(s.delete) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text(s.cancel) } })
}
