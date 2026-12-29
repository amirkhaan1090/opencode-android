package ir.opencodeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ir.opencodeapp.markdown.*
import ir.opencodeapp.ui.theme.Radius
import ir.opencodeapp.ui.theme.Space
import ir.opencodeapp.ui.theme.StudioTheme
import java.io.File

/**
 * Renders the agent's Markdown (RTL, Vazirmatn from the theme): headings, lists, task lists, quotes, tables,
 * highlighted code blocks with a copy button, links (open in the browser) and images (workspace-relative paths).
 */
@Composable
fun MarkdownView(md: String, modifier: Modifier = Modifier, baseDir: File? = null, color: Color = MaterialTheme.colorScheme.onSurface) {
    val blocks = remember(md) { runCatching { Markdown.parse(md) }.getOrElse { listOf(MdBlock.Paragraph(listOf(MdInline.Text(md)))) } }
    SelectionContainer(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) { blocks.forEach { Block(it, baseDir, color, 0) } }
    }
}

@Composable
private fun Block(b: MdBlock, baseDir: File?, color: Color, depth: Int) {
    val cs = MaterialTheme.colorScheme
    val ty = MaterialTheme.typography
    when (b) {
        is MdBlock.Heading -> Text(inlines(b.text), color = color, style = when (b.level) {
            1 -> ty.titleLarge.copy(fontWeight = FontWeight.ExtraBold); 2 -> ty.titleMedium.copy(fontWeight = FontWeight.Bold)
            else -> ty.titleSmall.copy(fontWeight = FontWeight.Bold) }, modifier = Modifier.padding(top = if (b.level <= 2) Space.xs else 0.dp))
        is MdBlock.Paragraph -> Text(inlines(b.text), style = ty.bodyMedium.copy(lineHeight = 24.sp), color = color)
        is MdBlock.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            b.items.forEachIndexed { i, item ->
                Row {
                    val mark = when {
                        item.checked != null -> null
                        b.ordered -> ir.opencodeapp.progress.Fa.num(b.start + i) + "."
                        else -> if (depth % 2 == 0) "•" else "◦"
                    }
                    Box(Modifier.widthIn(min = 22.dp).padding(end = Space.xs), contentAlignment = Alignment.TopCenter) {
                        if (mark != null) Text(mark, style = ty.bodyMedium.copy(fontWeight = FontWeight.Bold), color = cs.primary)
                        else Icon(if (item.checked == true) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank, null,
                            Modifier.size(18.dp).padding(top = 3.dp), tint = if (item.checked == true) StudioTheme.colors.success else cs.onSurfaceVariant)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        item.blocks.forEach { Block(it, baseDir, color, depth + 1) }
                    }
                }
            }
        }
        is MdBlock.Code -> CodeBlock(b.code, b.lang)
        is MdBlock.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(cs.primary.copy(alpha = 0.6f)))
            Column(Modifier.padding(start = Space.md), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                b.blocks.forEach { Block(it, baseDir, cs.onSurfaceVariant, depth) }
            }
        }
        is MdBlock.Table -> TableBlock(b, color)
        is MdBlock.Image -> ImageBlock(b.alt, b.url, baseDir)
        MdBlock.Rule -> HorizontalDivider(Modifier.padding(vertical = Space.xs), color = cs.outlineVariant)
    }
}

@Composable
private fun inlines(list: List<MdInline>): AnnotatedString {
    val cs = MaterialTheme.colorScheme
    val codeBg = cs.surfaceContainerHighest
    return remember(list, cs.primary, codeBg) {
        buildAnnotatedString {
            fun add(items: List<MdInline>) {
                items.forEach { i ->
                    when (i) {
                        is MdInline.Text -> append(i.text)
                        is MdInline.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { add(i.children) }
                        is MdInline.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { add(i.children) }
                        is MdInline.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { add(i.children) }
                        is MdInline.Code -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg, fontSize = 13.sp)) {
                            append("\u2066"); append(i.code); append("\u2069") }   // LTR isolate inside RTL text
                        is MdInline.Link -> withLink(LinkAnnotation.Url(i.url, TextLinkStyles(SpanStyle(color = cs.primary,
                            textDecoration = TextDecoration.Underline)))) { add(i.children) }
                        is MdInline.Image -> withLink(LinkAnnotation.Url(i.url, TextLinkStyles(SpanStyle(color = cs.primary)))) { append("🖼 ${i.alt.ifBlank { "تصویر" }}") }
                        MdInline.LineBreak -> append('\n')
                    }
                }
            }
            add(list)
        }
    }
}

/** LTR, monospace, scrollable, lexical highlighting and a copy button. Also used by the file viewer. */
@Composable
fun CodeBlock(code: String, lang: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    val sc = StudioTheme.colors; val cs = MaterialTheme.colorScheme
    val clip = LocalClipboardManager.current
    val colors = mapOf(
        Highlighter.Kind.Keyword to Color(0xFFC792EA), Highlighter.Kind.String to Color(0xFFC3E88D), Highlighter.Kind.Number to Color(0xFFF78C6C),
        Highlighter.Kind.Comment to Color(0xFF7F8AA8), Highlighter.Kind.Tag to Color(0xFF82AAFF), Highlighter.Kind.Attr to Color(0xFFFFCB6B),
        Highlighter.Kind.Key to Color(0xFF89DDFF), Highlighter.Kind.Punct to sc.terminalText)
    val text = remember(code, lang) {
        val shown = if (maxLines == Int.MAX_VALUE) code else code.lines().take(maxLines).joinToString("\n")
        buildAnnotatedString {
            append(shown)
            runCatching { Highlighter.spans(shown, lang) }.getOrDefault(emptyList()).forEach { s ->
                addStyle(SpanStyle(color = colors[s.kind] ?: sc.terminalText, fontStyle = if (s.kind == Highlighter.Kind.Comment) FontStyle.Italic else null), s.start, s.end)
            }
        }
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.sm)).background(sc.terminalBg)) {
            Row(Modifier.fillMaxWidth().padding(start = Space.md, end = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                Text(lang.ifBlank { "code" }, style = MaterialTheme.typography.labelSmall, color = sc.terminalText.copy(alpha = 0.6f), modifier = Modifier.weight(1f))
                IconButton({ clip.setText(AnnotatedString(code)) }, Modifier.size(36.dp)) {
                    Icon(Icons.Rounded.ContentCopy, "کپی کد", Modifier.size(16.dp), tint = sc.terminalText.copy(alpha = 0.7f))
                }
            }
            Text(text, Modifier.horizontalScroll(rememberScrollState()).padding(start = Space.md, end = Space.md, bottom = Space.md),
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp, color = sc.terminalText), softWrap = false)
        }
    }
}

@Composable
private fun TableBlock(t: MdBlock.Table, color: Color) {
    val cs = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Column(Modifier.clip(RoundedCornerShape(Radius.sm)).border(1.dp, cs.outlineVariant, RoundedCornerShape(Radius.sm))) {
            val all = listOf(t.header) + t.rows
            // one width per column (from its longest cell) so header and rows line up
            val widths = remember(t) { List(t.header.size) { c -> (all.maxOf { row -> Markdown.plain(row.getOrElse(c) { emptyList() }).length } * 8.5f + 32f)
                .coerceIn(64f, 240f).dp } }
            all.forEachIndexed { r, row ->
                Row(Modifier.background(if (r == 0) cs.surfaceContainerHighest else if (r % 2 == 0) cs.surfaceContainerHigh else Color.Transparent)) {
                    row.forEachIndexed { c, cell ->
                        Text(inlines(cell), Modifier.width(widths.getOrElse(c) { 96.dp }).padding(horizontal = Space.md, vertical = Space.sm),
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = if (r == 0) FontWeight.Bold else FontWeight.Normal),
                            color = color, textAlign = when (t.align.getOrNull(c)) { MdBlock.Align.Center -> TextAlign.Center; MdBlock.Align.End -> TextAlign.End; else -> TextAlign.Start })
                    }
                }
                if (r < all.size - 1) HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
            }
        }
    }
}

@Composable
private fun ImageBlock(alt: String, url: String, @Suppress("UNUSED_PARAMETER") baseDir: File?) {
    Text(inlines(listOf(MdInline.Link(listOf(MdInline.Text("🖼 ${alt.ifBlank { url }}")), url))), style = MaterialTheme.typography.bodySmall)
}
