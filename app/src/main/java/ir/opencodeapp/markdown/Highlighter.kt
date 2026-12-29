package ir.opencodeapp.markdown

/**
 * Tiny lexical highlighter for code in chat messages and the file viewer: comments, strings, numbers, keywords,
 * tags/attributes (HTML/XML/SVG) and JSON keys. Not a parser; it only has to look right. Pure and unit-tested.
 */
object Highlighter {
    enum class Kind { Keyword, String, Number, Comment, Tag, Attr, Key, Punct }
    data class Span(val start: Int, val end: Int, val kind: Kind)

    private val keywords = mapOf(
        "js" to "const let var function return if else for while do switch case break continue new class extends import export from default async await try catch finally throw typeof instanceof of in this null undefined true false yield",
        "kotlin" to "val var fun class object interface data sealed enum when if else for while do return import package private public internal override suspend null true false is in as try catch finally throw this super companion lateinit",
        "python" to "def class return if elif else for while import from as with try except finally raise lambda None True False and or not in is pass break continue yield async await global",
        "bash" to "if then else elif fi for in do done while case esac function return export local set echo exit cd",
        "css" to "important media keyframes from to",
        "json" to "true false null",
    )
    private val aliases = mapOf("javascript" to "js", "ts" to "js", "typescript" to "js", "mjs" to "js", "jsx" to "js", "tsx" to "js",
        "kt" to "kotlin", "kts" to "kotlin", "java" to "kotlin", "py" to "python", "sh" to "bash", "shell" to "bash", "zsh" to "bash",
        "html" to "html", "xml" to "html", "svg" to "html", "htm" to "html", "scss" to "css")

    fun langOf(nameOrLang: String): String {
        val l = nameOrLang.substringAfterLast('.').lowercase()
        return aliases[l] ?: l
    }

    fun spans(code: String, langIn: String): List<Span> {
        val lang = langOf(langIn)
        if (lang == "html") return html(code)
        val kw = (keywords[lang] ?: keywords["js"]!!).split(' ').toSet()
        val hashComment = lang == "python" || lang == "bash"
        val out = mutableListOf<Span>()
        var i = 0
        while (i < code.length) {
            val c = code[i]
            when {
                !hashComment && c == '/' && code.startsWith("//", i) && lang != "css" -> { val e = code.indexOf('\n', i).let { if (it < 0) code.length else it }; out += Span(i, e, Kind.Comment); i = e }
                c == '/' && code.startsWith("/*", i) -> { val e = code.indexOf("*/", i + 2).let { if (it < 0) code.length else it + 2 }; out += Span(i, e, Kind.Comment); i = e }
                hashComment && c == '#' -> { val e = code.indexOf('\n', i).let { if (it < 0) code.length else it }; out += Span(i, e, Kind.Comment); i = e }
                c == '"' || c == '\'' || c == '`' -> {
                    var e = i + 1
                    while (e < code.length && code[e] != c && !(code[e] == '\n' && c != '`')) { if (code[e] == '\\') e++; e++ }
                    e = (e + 1).coerceAtMost(code.length)
                    // a JSON object key is a string followed by ':'
                    var k = e; while (k < code.length && code[k] == ' ') k++
                    out += Span(i, e, if (lang == "json" && k < code.length && code[k] == ':') Kind.Key else Kind.String); i = e
                }
                c.isDigit() && (i == 0 || !code[i - 1].isLetterOrDigit() && code[i - 1] != '_') -> {
                    var e = i; while (e < code.length && (code[e].isLetterOrDigit() || code[e] == '.')) e++
                    out += Span(i, e, Kind.Number); i = e
                }
                c.isLetter() || c == '_' || c == '$' -> {
                    var e = i; while (e < code.length && (code[e].isLetterOrDigit() || code[e] == '_' || code[e] == '$')) e++
                    if (code.substring(i, e) in kw) out += Span(i, e, Kind.Keyword)
                    i = e
                }
                else -> i++
            }
        }
        return out
    }

    private fun html(code: String): List<Span> {
        val out = mutableListOf<Span>()
        var i = 0
        while (i < code.length) {
            when {
                code.startsWith("<!--", i) -> { val e = code.indexOf("-->", i).let { if (it < 0) code.length else it + 3 }; out += Span(i, e, Kind.Comment); i = e }
                code[i] == '<' && i + 1 < code.length && (code[i + 1].isLetter() || code[i + 1] == '/' || code[i + 1] == '!') -> {
                    var e = i + 1; if (code[e] == '/' || code[e] == '!') e++
                    while (e < code.length && (code[e].isLetterOrDigit() || code[e] == '-' || code[e] == ':')) e++
                    out += Span(i, e, Kind.Tag)
                    // attributes until '>'
                    var k = e
                    while (k < code.length && code[k] != '>') {
                        when {
                            code[k] == '"' || code[k] == '\'' -> { val q = code[k]; val end = code.indexOf(q, k + 1).let { if (it < 0) code.length else it + 1 }; out += Span(k, end, Kind.String); k = end }
                            code[k].isLetter() -> { var a = k; while (a < code.length && (code[a].isLetterOrDigit() || code[a] == '-' || code[a] == ':')) a++; out += Span(k, a, Kind.Attr); k = a }
                            else -> k++
                        }
                    }
                    if (k < code.length) out += Span(k, k + 1, Kind.Tag)
                    i = k + 1
                }
                else -> i++
            }
        }
        return out
    }
}
