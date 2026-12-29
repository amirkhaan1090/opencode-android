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
fun Centered(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally, content = content)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SimpleTop(title: String, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(title = { Text(title, maxLines = 1) }, navigationIcon = {
        IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, LocalStr.current.back) } }, actions = actions)
}
