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
fun FullSettingsScreen(app: App, back: () -> Unit, go: (Screen) -> Unit) {
    val s = LocalStr.current
    val server by app.engine.state.collectAsStateWithLifecycle()
    SettingsScreen(app, back, go, "OpenCode Android ${ir.opencodeapp.BuildConfig.VERSION_NAME} · OpenCode © SST/anomalyco (MIT) · proot (GPL-2.0) · Debian · Vazirmatn (OFL)") {
            Text(s.engine, style = MaterialTheme.typography.titleSmall)
            Text(when (val st = server) { is ServerState.Running -> "OpenCode ${st.version} · 127.0.0.1:${st.port}"
                is ServerState.Failed -> st.message; ServerState.Starting -> s.starting; ServerState.Stopped -> "—" })
            ListItem(headlineContent = { Text(s.providers) }, leadingContent = { Icon(Icons.Rounded.Key, null) }, modifier = Modifier.clickable { go(Screen.Providers) })
            ListItem(headlineContent = { Text(s.logs) }, leadingContent = { Icon(Icons.Rounded.Article, null) }, modifier = Modifier.clickable { go(Screen.Logs) })
            ListItem(headlineContent = { Text(s.restart) }, leadingContent = { Icon(Icons.Rounded.RestartAlt, null) }, modifier = Modifier.clickable { app.engine.restart() })
            ListItem(headlineContent = { Text(s.reinstall) }, leadingContent = { Icon(Icons.Rounded.Download, null) },
                modifier = Modifier.clickable { app.engine.stop(); app.linux.reinstallOpenCode() })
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

