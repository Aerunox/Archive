package com.archive.app.util

/**
 * 更新日志（GitHub Release 的 Markdown）→ 应用内富文本能渲染的 HTML 子集。
 *
 * 只输出 `HtmlParser` 真正认识的标签（`br` / `b` / `i` / `u` / `a`）：
 * 标题转成加粗、列表转成「• 」、行内代码转成加粗（解析器没有 `tt`）、引用转成斜体。
 * 旧实现会产出 `<small>` / `<big>` / `<tt>` / `<blockquote>`，这些标签会被解析器**直接丢弃**，
 * 结果是更新日志的层次感全没了 —— 转换规则跟着解析器的能力走，才不会白写。
 *
 * 所有文本与属性先做 HTML 转义（解析器会解码 `&amp;` 这类实体），避免日志里的 `<` `&` 被当成标签；
 * 行内代码与链接先转义并占位保护，粗体/斜体只作用于剩余纯文本（详见 [inline]）。
 */
object UpdateNotes {

    fun toHtml(markdown: String): String {
        if (markdown.isBlank()) return ""
        val out = StringBuilder()
        markdown.lines().forEach { raw ->
            val line = raw.trim()
            when {
                line.isEmpty() -> out.append("<br>")
                line.startsWith("#") ->
                    out.append("<br><b>")
                        .append(inline(line.trimStart('#').trim()))
                        .append("</b><br>")
                line.startsWith("- ") || line.startsWith("* ") ->
                    out.append("• ").append(inline(line.substring(2))).append("<br>")
                line.startsWith("> ") ->
                    out.append("<i>").append(inline(line.substring(2))).append("</i><br>")
                else -> out.append(inline(line)).append("<br>")
            }
        }
        return out.toString()
    }

    /**
     * 行内语法：`代码` / [文字](链接) / **粗体** / *斜体*。
     *
     * 代码与链接先换成占位符（其 HTML 已转义好），再对剩余纯文本做粗体/斜体替换：
     * 以前直接在已生成的 HTML 上继续替换，`ITALIC_UNDERSCORE` 会匹配到代码/链接里的
     * snake_case 下划线，把 `foo_bar_baz` 改成 `foo<i>bar</i>baz`，甚至穿进 href 属性
     * 生成交错标签。下划线斜体还要求词边界，`snake_case` 不再被当成斜体。
     */
    private fun inline(text: String): String {
        val stashed = ArrayList<String>()
        fun stash(html: String): String {
            val index = stashed.size
            stashed += html
            return "\u0000$index\u0000"
        }

        // 1) 行内代码优先保护：代码里的 `[...](...)`、`*`、`_` 不再参与后续行内语法。
        var out = CODE.replace(text) { match ->
            stash("<b>" + escapeHtml(match.groupValues[1]) + "</b>")
        }
        // 2) 链接整体保护：label 与 href 都先转义（href 里的 & → &amp;，由 HtmlParser.attrOf 解码回来）。
        out = LINK.replace(out) { match ->
            val label = escapeHtml(match.groupValues[1])
            val url = escapeAttr(match.groupValues[2])
            stash("<a href=\"$url\">$label</a>")
        }
        // 3) 剩余纯文本做 HTML 转义。
        out = escapeHtml(out)
        // 4) 粗体 / 斜体（此时只剩纯文本 + 不含 * _ ` [ ] 的占位符，不会匹配到生成的 HTML）。
        out = BOLD_STAR.replace(out) { "<b>" + it.groupValues[1] + "</b>" }
        out = BOLD_UNDERSCORE.replace(out) { "<b>" + it.groupValues[1] + "</b>" }
        out = ITALIC_STAR.replace(out) { "<i>" + it.groupValues[1] + "</i>" }
        out = ITALIC_UNDERSCORE.replace(out) { "<i>" + it.groupValues[1] + "</i>" }
        // 5) 反向恢复：链接 label 里可能嵌着更早存入的代码占位符，先恢复外层再恢复内层。
        for (i in stashed.indices.reversed()) {
            out = out.replace("\u0000$i\u0000", stashed[i])
        }
        return out
    }

    /** 文本转义（解析器会解码回来）。 */
    private fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    /** 属性值转义：在 [escapeHtml] 基础上再转义双引号，避免它从 href="…" 里逃出去。 */
    private fun escapeAttr(text: String): String =
        escapeHtml(text).replace("\"", "&quot;")

    private val LINK = Regex("""\[([^\]]+)]\(([^)]+)\)""")
    private val BOLD_STAR = Regex("""\*\*(.+?)\*\*""")
    private val BOLD_UNDERSCORE = Regex("""__(.+?)__""")
    private val CODE = Regex("""`([^`]+)`""")
    private val ITALIC_STAR = Regex("""\*(.+?)\*""")
    /** 下划线斜体必须有词边界，否则 snake_case 标识符/URL 里的下划线会被吃掉。 */
    private val ITALIC_UNDERSCORE = Regex("""(?<![A-Za-z0-9])_([^_\n]+?)_(?![A-Za-z0-9])""")
}
