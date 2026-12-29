package ir.opencodeapp.markdown

/**
 * A small CommonMark-ish parser for the agent's chat messages (pure Kotlin, unit-tested).
 * Blocks: ATX headings, paragraphs, bullet / ordered / task lists (nested by indent), fenced code, block quotes,
 * GFM tables, horizontal rules, standalone images. Inlines: **bold**, *italic*, ~~strike~~, `code`, [links](url),
 * ![images](url), autolinks. Persian text is untouched; the renderer handles RTL.
 */
sealed interface MdBlock {
    data class Heading(val level: Int, val text: List<MdInline>) : MdBlock
    data class Paragraph(val text: List<MdInline>) : MdBlock
    data class ListBlock(val ordered: Boolean, val start: Int, val items: List<MdListItem>) : MdBlock
    data class Code(val lang: String, val code: String) : MdBlock
    data class Quote(val blocks: List<MdBlock>) : MdBlock
    data class Table(val header: List<List<MdInline>>, val align: List<Align>, val rows: List<List<List<MdInline>>>) : MdBlock
    data class Image(val alt: String, val url: String) : MdBlock
    data object Rule : MdBlock
    enum class Align { Start, Center, End }
}

data class MdListItem(val blocks: List<MdBlock>, val checked: Boolean? = null)

sealed interface MdInline {
    data class Text(val text: String) : MdInline
    data class Bold(val children: List<MdInline>) : MdInline
    data class Italic(val children: List<MdInline>) : MdInline
    data class Strike(val children: List<MdInline>) : MdInline
    data class Code(val code: String) : MdInline
    data class Link(val children: List<MdInline>, val url: String) : MdInline
    data class Image(val alt: String, val url: String) : MdInline
    data object LineBreak : MdInline
}

object Markdown {
    private val heading = Regex("""^(#{1,6})\s+(.*?)\s*#*\s*$""")
    private val fence = Regex("""^(\s*)(```|~~~)\s*([\w+#.-]*).*$""")
    private val bullet = Regex("""^(\s*)([-*+•])\s+(.*)$""")
    private val ordered = Regex("""^(\s*)(\d{1,9}|[۰-۹]{1,9})[.)]\s+(.*)$""")
    private val rule = Regex("""^\s{0,3}([-*_])(\s*\1){2,}\s*$""")
    private val tableSep = Regex("""^\s*\|?\s*:?-+:?\s*(\|\s*:?-+:?\s*)*\|?\s*$""")
    private val imageLine = Regex("""^\s*!\[([^\]]*)]\(([^)\s]+)(?:\s+"[^"]*")?\)\s*$""")
    private val task = Regex("""^\[([ xX])]\s+(.*)$""")

    fun parse(src: String): List<MdBlock> = blocks(src.replace("\r\n", "\n").replace('\t', ' ').lines())

    private fun blocks(lines: List<String>): List<MdBlock> {
        val out = mutableListOf<MdBlock>()
        var i = 0
        val para = mutableListOf<String>()
        fun flush() { if (para.isNotEmpty()) { out += MdBlock.Paragraph(inline(para.joinToString("\n"))); para.clear() } }
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> { flush(); i++ }
                fence.matches(line) -> {
                    flush()
                    val m = fence.find(line)!!; val marker = m.groupValues[2]; val lang = m.groupValues[3]
                    val code = mutableListOf<String>(); i++
                    while (i < lines.size && !lines[i].trim().startsWith(marker)) { code += lines[i]; i++ }
                    i++ // closing fence (or end of text: an unclosed fence still renders as code)
                    out += MdBlock.Code(lang.lowercase(), code.joinToString("\n").trimIndent())
                }
                heading.matches(trimmed) -> { flush(); val m = heading.find(trimmed)!!
                    out += MdBlock.Heading(m.groupValues[1].length, inline(m.groupValues[2])); i++ }
                rule.matches(line) && para.isEmpty() -> { out += MdBlock.Rule; i++ }
                rule.matches(line) -> { flush(); out += MdBlock.Rule; i++ }
                imageLine.matches(line) -> { flush(); val m = imageLine.find(line)!!; out += MdBlock.Image(m.groupValues[1], m.groupValues[2]); i++ }
                trimmed.startsWith(">") -> {
                    flush()
                    val q = mutableListOf<String>()
                    while (i < lines.size && lines[i].trim().startsWith(">")) { q += lines[i].trim().removePrefix(">").removePrefix(" "); i++ }
                    out += MdBlock.Quote(blocks(q))
                }
                '|' in trimmed && i + 1 < lines.size && '|' in lines[i + 1] && tableSep.matches(lines[i + 1]) -> {
                    flush()
                    val header = cells(trimmed)
                    val align = cells(lines[i + 1]).map { c -> when {
                        c.startsWith(":") && c.endsWith(":") -> MdBlock.Align.Center
                        c.endsWith(":") -> MdBlock.Align.End
                        else -> MdBlock.Align.Start } }
                    i += 2
                    val rows = mutableListOf<List<List<MdInline>>>()
                    while (i < lines.size && '|' in lines[i] && lines[i].isNotBlank()) {
                        val c = cells(lines[i]); rows += List(header.size) { k -> inline(c.getOrElse(k) { "" }) }; i++
                    }
                    out += MdBlock.Table(header.map { inline(it) }, List(header.size) { align.getOrElse(it) { MdBlock.Align.Start } }, rows)
                }
                bullet.matches(line) || ordered.matches(line) -> {
                    flush()
                    val (block, next) = list(lines, i); out += block; i = next
                }
                else -> { para += trimmed; i++ }
            }
        }
        flush()
        return out
    }

    private fun indentOf(s: String) = s.length - s.trimStart().length

    /** A list starting at [from]: items at the same indent; deeper lines belong to the current item. */
    private fun list(lines: List<String>, from: Int): Pair<MdBlock, Int> {
        val first = lines[from]
        val isOrdered = !bullet.matches(first)
        val base = indentOf(first)
        val start = if (isOrdered) toInt(ordered.find(first)!!.groupValues[2]) else 1
        val items = mutableListOf<MdListItem>()
        var i = from
        while (i < lines.size) {
            val line = lines[i]
            val m = (if (isOrdered) ordered else bullet).find(line)
            if (m == null || indentOf(line) != base) break
            val body = mutableListOf(m.groupValues[3])
            i++
            while (i < lines.size) {
                val l = lines[i]
                if (l.isBlank()) {
                    // a blank line ends the item unless the next line is indented under it
                    if (i + 1 < lines.size && lines[i + 1].isNotBlank() && indentOf(lines[i + 1]) > base) { body += ""; i++; continue }
                    break
                }
                if (indentOf(l) > base) { body += l.drop(minOf(indentOf(l), base + 2)); i++; continue }
                if ((bullet.matches(l) || ordered.matches(l))) break
                if (indentOf(l) <= base && body.last().isNotBlank()) { body += l.trim(); i++; continue } // lazy continuation
                break
            }
            var checked: Boolean? = null
            task.find(body[0])?.let { t -> checked = t.groupValues[1].isNotBlank(); body[0] = t.groupValues[2] }
            items += MdListItem(blocks(body), checked)
            while (i < lines.size && lines[i].isBlank() && i + 1 < lines.size &&
                ((if (isOrdered) ordered else bullet).find(lines[i + 1])?.let { indentOf(lines[i + 1]) == base } == true)) i++
        }
        return MdBlock.ListBlock(isOrdered, start, items) to i
    }

    private fun toInt(s: String) = s.map { c -> if (c in '۰'..'۹') '0' + (c - '۰') else c }.joinToString("").toIntOrNull() ?: 1

    private fun cells(row: String): List<String> {
        var r = row.trim()
        if (r.startsWith("|")) r = r.drop(1)
        if (r.endsWith("|") && !r.endsWith("\\|")) r = r.dropLast(1)
        val out = mutableListOf<String>(); val cur = StringBuilder(); var code = false
        var k = 0
        while (k < r.length) {
            val c = r[k]
            when {
                c == '\\' && k + 1 < r.length && r[k + 1] == '|' -> { cur.append('|'); k++ }
                c == '`' -> { code = !code; cur.append(c) }
                c == '|' && !code -> { out += cur.toString().trim(); cur.clear() }
                else -> cur.append(c)
            }
            k++
        }
        out += cur.toString().trim()
        return out
    }

    // ------------------------------------------------------------------ inlines

    fun inline(s: String): List<MdInline> {
        val out = mutableListOf<MdInline>()
        val buf = StringBuilder()
        fun text() { if (buf.isNotEmpty()) { out += MdInline.Text(buf.toString()); buf.clear() } }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' && i + 1 < s.length && s[i + 1] in "\\`*_{}[]()#+-.!|~>" -> { buf.append(s[i + 1]); i += 2 }
                c == '\n' -> {
                    // two trailing spaces or a backslash = hard break; otherwise soft break kept as a line break for chat
                    text(); out += MdInline.LineBreak; i++
                }
                c == '`' -> {
                    val ticks = s.drop(i).takeWhile { it == '`' }.length
                    val end = s.indexOf("`".repeat(ticks), i + ticks)
                    if (end < 0) { buf.append(s, i, i + ticks); i += ticks }
                    else { text(); out += MdInline.Code(s.substring(i + ticks, end).trim()); i = end + ticks }
                }
                c == '!' && i + 1 < s.length && s[i + 1] == '[' -> {
                    val r = link(s, i + 1)
                    if (r == null) { buf.append(c); i++ } else { text(); out += MdInline.Image(r.first, r.second); i = r.third }
                }
                c == '[' -> {
                    val r = link(s, i)
                    if (r == null) { buf.append(c); i++ } else { text(); out += MdInline.Link(inline(r.first), r.second); i = r.third }
                }
                (c == '*' || c == '_') && i + 1 < s.length && s[i + 1] == c -> {
                    val end = s.indexOf("$c$c", i + 2)
                    if (end > i + 2) { text(); out += MdInline.Bold(inline(s.substring(i + 2, end))); i = end + 2 } else { buf.append(c).append(c); i += 2 }
                }
                c == '~' && i + 1 < s.length && s[i + 1] == '~' -> {
                    val end = s.indexOf("~~", i + 2)
                    if (end > i + 2) { text(); out += MdInline.Strike(inline(s.substring(i + 2, end))); i = end + 2 } else { buf.append("~~"); i += 2 }
                }
                (c == '*' || c == '_') && i + 1 < s.length && !s[i + 1].isWhitespace() && (i == 0 || !s[i - 1].isDigit() && (c == '*' || !s[i - 1].isLetter())) -> {
                    val end = findClose(s, c, i + 1)
                    if (end > i + 1) { text(); out += MdInline.Italic(inline(s.substring(i + 1, end))); i = end + 1 } else { buf.append(c); i++ }
                }
                (s.startsWith("https://", i) || s.startsWith("http://", i)) && (i == 0 || s[i - 1].isWhitespace() || s[i - 1] == '(') -> {
                    var end = i
                    while (end < s.length && !s[end].isWhitespace() && s[end] != ')' && s[end] != '<') end++
                    while (end > i && s[end - 1] in ".,;:!?،") end--
                    text(); val url = s.substring(i, end); out += MdInline.Link(listOf(MdInline.Text(url)), url); i = end
                }
                else -> { buf.append(c); i++ }
            }
        }
        text()
        return out
    }

    private fun findClose(s: String, c: Char, from: Int): Int {
        var k = from
        while (k < s.length) {
            if (s[k] == c && !s[k - 1].isWhitespace() && (k + 1 >= s.length || s[k + 1] != c)) return k
            if (s[k] == '\n') return -1
            k++
        }
        return -1
    }

    /** [label](url) starting at the '[' at [at]: returns label, url, index after ')'. */
    private fun link(s: String, at: Int): Triple<String, String, Int>? {
        var depth = 0; var k = at
        while (k < s.length) {
            when (s[k]) { '[' -> depth++; ']' -> { depth--; if (depth == 0) break } }
            k++
        }
        if (k >= s.length || k + 1 >= s.length || s[k + 1] != '(') return null
        val close = s.indexOf(')', k + 2)
        if (close < 0) return null
        val url = s.substring(k + 2, close).trim().substringBefore(' ').removeSurrounding("<", ">")
        if (url.isEmpty()) return null
        return Triple(s.substring(at + 1, k), url, close + 1)
    }

    /** Plain text of inlines (for accessibility and copy). */
    fun plain(inl: List<MdInline>): String = inl.joinToString("") { when (it) {
        is MdInline.Text -> it.text; is MdInline.Code -> it.code; is MdInline.Bold -> plain(it.children)
        is MdInline.Italic -> plain(it.children); is MdInline.Strike -> plain(it.children); is MdInline.Link -> plain(it.children)
        is MdInline.Image -> it.alt; MdInline.LineBreak -> "\n" } }
}
