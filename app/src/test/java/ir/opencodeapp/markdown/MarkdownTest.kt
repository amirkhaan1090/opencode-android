package ir.opencodeapp.markdown

import org.junit.Assert.*
import org.junit.Test

class MarkdownTest {
    @Test fun headingsParagraphsAndInlines() {
        val b = Markdown.parse("# عنوان اصلی\n\nمتن **پررنگ** و *کج* و `کد` و [لینک](https://x.ir).\n\n### زیرعنوان")
        assertEquals(3, b.size)
        val h = b[0] as MdBlock.Heading
        assertEquals(1, h.level); assertEquals("عنوان اصلی", Markdown.plain(h.text))
        val p = (b[1] as MdBlock.Paragraph).text
        assertTrue(p.any { it is MdInline.Bold && Markdown.plain(it.children) == "پررنگ" })
        assertTrue(p.any { it is MdInline.Italic })
        assertTrue(p.any { it is MdInline.Code && it.code == "کد" })
        assertTrue(p.any { it is MdInline.Link && it.url == "https://x.ir" })
        assertEquals(3, (b[2] as MdBlock.Heading).level)
    }

    @Test fun nestedListsAndTasks() {
        val b = Markdown.parse("- یک\n- دو\n  - دو-الف\n  - دو-ب\n- [x] انجام شد\n\n1. اول\n2. دوم")
        val l = b[0] as MdBlock.ListBlock
        assertFalse(l.ordered); assertEquals(3, l.items.size)
        val nested = l.items[1].blocks.filterIsInstance<MdBlock.ListBlock>().single()
        assertEquals(2, nested.items.size)
        assertEquals(true, l.items[2].checked)
        val o = b[1] as MdBlock.ListBlock
        assertTrue(o.ordered); assertEquals(1, o.start); assertEquals(2, o.items.size)
    }

    @Test fun persianDigitsInOrderedList() {
        val o = Markdown.parse("۳. سوم\n۴. چهارم")[0] as MdBlock.ListBlock
        assertEquals(3, o.start)
    }

    @Test fun fencedCodeKeepsContent() {
        val b = Markdown.parse("```js\nconst tl = gsap.timeline();\n  tl.to('#a', {x: 10});\n```\nبعد")
        val c = b[0] as MdBlock.Code
        assertEquals("js", c.lang)
        assertTrue(c.code.contains("gsap.timeline()"))
        assertTrue(c.code.contains("  tl.to"))
        assertTrue(b[1] is MdBlock.Paragraph)
    }

    @Test fun unclosedFenceIsStillCode() {
        val c = Markdown.parse("```\nabc")[0] as MdBlock.Code
        assertEquals("abc", c.code)
    }

    @Test fun tableWithAlignment() {
        val t = Markdown.parse("| صحنه | زمان | توضیح |\n|:--|:-:|--:|\n| ۱ | ۰:۰۳ | قلاب |\n| ۲ | ۰:۱۰ | `fade` \\| zoom |")[0] as MdBlock.Table
        assertEquals(3, t.header.size)
        assertEquals(listOf(MdBlock.Align.Start, MdBlock.Align.Center, MdBlock.Align.End), t.align)
        assertEquals(2, t.rows.size)
        assertTrue(Markdown.plain(t.rows[1][2]).contains("| zoom"))
    }

    @Test fun quoteRuleAndImage() {
        val b = Markdown.parse("> نکته مهم\n> ادامه\n\n---\n\n![پوستر](out/poster.png)")
        assertTrue(b[0] is MdBlock.Quote)
        assertEquals(MdBlock.Rule, b[1])
        assertEquals("out/poster.png", (b[2] as MdBlock.Image).url)
    }

    @Test fun autolinkAndEscapes() {
        val p = (Markdown.parse("ببین https://hyperframes.dev/docs. و \\*نه کج\\*")[0] as MdBlock.Paragraph).text
        val link = p.filterIsInstance<MdInline.Link>().single()
        assertEquals("https://hyperframes.dev/docs", link.url)
        assertTrue(p.none { it is MdInline.Italic })
    }

    @Test fun snakeCaseIsNotItalic() {
        val p = (Markdown.parse("file_name_here and 2*3*4")[0] as MdBlock.Paragraph).text
        assertTrue(p.none { it is MdInline.Italic })
    }

    @Test fun highlighterFindsTokens() {
        val code = "const x = \"hi\"; // note\nlet n = 42;"
        val s = Highlighter.spans(code, "js")
        fun kindAt(word: String) = s.first { code.substring(it.start, it.end).contains(word) }.kind
        assertEquals(Highlighter.Kind.Keyword, kindAt("const"))
        assertEquals(Highlighter.Kind.String, kindAt("\"hi\""))
        assertEquals(Highlighter.Kind.Comment, kindAt("// note"))
        assertEquals(Highlighter.Kind.Number, kindAt("42"))
    }

    @Test fun highlighterHtmlAndJson() {
        val h = Highlighter.spans("<div id=\"a\">x</div>", "index.html")
        assertTrue(h.any { it.kind == Highlighter.Kind.Tag })
        assertTrue(h.any { it.kind == Highlighter.Kind.Attr })
        val j = "{\"width\": 1920, \"ok\": true}"
        val js = Highlighter.spans(j, "json")
        assertEquals(Highlighter.Kind.Key, js.first().kind)
        assertTrue(js.any { it.kind == Highlighter.Kind.Keyword && j.substring(it.start, it.end) == "true" })
    }
}
