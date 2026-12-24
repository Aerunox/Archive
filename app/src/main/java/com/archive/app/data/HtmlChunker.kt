package com.archive.app.data

/**
 * 把较长的 HTML 正文切成若干块，供翻译接口在输出被截断时分块重试。
 *
 * 切分原则：
 * - 优先在顶层块边界切（段落、标题、列表、引用等各自完整）；
 * - 单个顶层块超过上限时递归到它内部切，并把该块的开始/结束标签补到每一片外层，
 *   保证每块自身标签成对；合并后整体仍是合法 HTML；
 * - 纯文本过长时在换行/句末/空白处切，不把一个词从中间截开（找不到边界才硬切）；
 * - HTML 结构不完整（标签未闭合、标签不匹配）或解析不了时，宁可返回整段不切，
 *   不冒破坏用户正文结构的风险。
 */
internal fun splitHtmlForTranslation(html: String, maxChars: Int): List<String> {
    if (maxChars <= 0 || html.length <= maxChars) return listOf(html)
    val nodes = parseHtmlNodes(html) ?: return listOf(html)

    val chunks = mutableListOf<String>()
    val current = StringBuilder()
    fun flush() {
        if (current.isNotEmpty()) {
            chunks += current.toString()
            current.clear()
        }
    }

    for (node in nodes) {
        val raw = node.render()
        if (raw.length <= maxChars) {
            if (current.length + raw.length > maxChars) flush()
            current.append(raw)
            continue
        }
        flush()
        when (node) {
            is ElementNode -> chunks += splitElement(node, maxChars)
            is TextNode -> chunks += splitText(node.raw, maxChars)
            is RawNode -> chunks += raw
        }
    }
    flush()
    // 极端情况（例如整段只有一个超长的属性串）可能一块都切不出来：退回原文。
    return chunks.ifEmpty { listOf(html) }
}

// ── 节点与解析 ──

private sealed interface HtmlNode {
    fun render(): String
}

private class TextNode(val raw: String) : HtmlNode {
    override fun render(): String = raw
}

private class RawNode(val raw: String) : HtmlNode {
    override fun render(): String = raw
}

private class ElementNode(
    val name: String,
    val openTag: String,
    var closeTag: String,
    val children: MutableList<HtmlNode>,
) : HtmlNode {
    override fun render(): String = buildString {
        append(openTag)
        children.forEach { append(it.render()) }
        append(closeTag)
    }
}

/** HTML 里不需要闭合标签的元素；它们出现时直接当 RawNode，不压栈。 */
private val VOID_TAGS = setOf(
    "area", "base", "br", "col", "embed", "hr", "img", "input",
    "link", "meta", "param", "source", "track", "wbr",
)

private val TAG_NAME = Regex("^<\\s*([A-Za-z][A-Za-z0-9:_-]*)")

/**
 * 把 HTML 解析成节点树。
 *
 * 只做「能正确配对才切」的最小解析：遇到未闭合标签、孤立闭合标签、残缺的 `<`
 * 等结构不完整情况返回 null，由调用方退回不切分。
 */
private fun parseHtmlNodes(html: String): List<HtmlNode>? {
    val root = ElementNode("#root", "", "", mutableListOf())
    val stack = ArrayDeque<ElementNode>()
    stack.addLast(root)

    fun addText(text: String) {
        if (text.isEmpty()) return
        val current = stack.last()
        val last = current.children.lastOrNull()
        if (last is TextNode) {
            current.children[current.children.lastIndex] = TextNode(last.raw + text)
        } else {
            current.children += TextNode(text)
        }
    }

    var i = 0
    while (i < html.length) {
        val lt = html.indexOf('<', i)
        if (lt < 0) {
            addText(html.substring(i))
            break
        }
        if (lt > i) addText(html.substring(i, lt))

        if (html.startsWith("<!--", lt)) {
            val end = html.indexOf("-->", lt + 4)
            if (end < 0) return null
            stack.last().children += RawNode(html.substring(lt, end + 3))
            i = end + 3
            continue
        }
        if (html.startsWith("<!", lt) || html.startsWith("<?", lt)) {
            val end = findTagEnd(html, lt + 2)
            if (end < 0) return null
            stack.last().children += RawNode(html.substring(lt, end + 1))
            i = end + 1
            continue
        }

        val end = findTagEnd(html, lt)
        if (end < 0) return null
        val tag = html.substring(lt, end + 1)
        val trimmed = tag.trim()
        if (trimmed.startsWith("</")) {
            val name = trimmed.removePrefix("</")
                .trimStart()
                .substringBefore('>')
                .trim()
                .substringBefore(' ')
                .lowercase()
            if (name.isEmpty()) return null
            // 只接受严格后进先出的闭合：结构不完整就不切。
            if (stack.size <= 1 || stack.last().name != name) return null
            val element = stack.removeLast()
            element.closeTag = tag
            i = end + 1
            continue
        }

        val nameMatch = TAG_NAME.find(trimmed) ?: return null
        val name = nameMatch.groupValues[1].lowercase()
        val selfClosing = trimmed.endsWith("/>") || name in VOID_TAGS
        if (selfClosing) {
            stack.last().children += RawNode(tag)
        } else {
            val element = ElementNode(name, tag, "", mutableListOf())
            stack.last().children += element
            stack.addLast(element)
        }
        i = end + 1
    }

    // 还有没闭合的标签：结构不完整，不切。
    if (stack.size != 1) return null
    return root.children
}

/** 找标签的 `>`，跳过引号属性值里的 `>`。 */
private fun findTagEnd(html: String, from: Int): Int {
    var quote: Char? = null
    var j = from
    while (j < html.length) {
        val c = html[j]
        if (quote != null) {
            if (c == quote) quote = null
        } else if (c == '"' || c == '\'') {
            quote = c
        } else if (c == '>') {
            return j
        }
        j++
    }
    return -1
}

// ── 切分 ──

/** 切一个超长的元素：把子节点按预算分组，每组外面补上该元素的开始/结束标签。 */
private fun splitElement(element: ElementNode, maxChars: Int): List<String> {
    val open = element.openTag
    val close = element.closeTag
    val wrapperLen = open.length + close.length
    // 标签本身就超过上限，无法再切（例如超长 data URL 的 img）。
    if (wrapperLen >= maxChars) return listOf(element.render())
    val budget = maxChars - wrapperLen

    val parts = mutableListOf<String>()
    val current = StringBuilder()
    fun flush() {
        if (current.isNotEmpty()) {
            parts += open + current.toString() + close
            current.clear()
        }
    }

    for (child in element.children) {
        val raw = child.render()
        if (raw.length <= budget) {
            if (current.length + raw.length > budget) flush()
            current.append(raw)
            continue
        }
        flush()
        when (child) {
            is ElementNode -> splitElement(child, budget).forEach { part ->
                parts += open + part + close
            }
            is TextNode -> splitText(child.raw, budget).forEach { part ->
                parts += open + part + close
            }
            is RawNode -> parts += open + raw + close
        }
    }
    flush()
    return parts.ifEmpty { listOf(element.render()) }
}

/** 纯文本按上限切：优先换行 / 句末标点 / 空白；找不到合适边界才在硬上限处切。 */
private fun splitText(text: String, maxChars: Int): List<String> {
    if (maxChars <= 0 || text.length <= maxChars) return listOf(text)
    val parts = mutableListOf<String>()
    var start = 0
    while (start < text.length) {
        val hardEnd = minOf(start + maxChars, text.length)
        var end = hardEnd
        if (hardEnd < text.length) {
            val window = text.substring(start, hardEnd)
            val preferred = window.lastIndexOfAny(charArrayOf('\n', '。', '！', '？', '；', '.', '!', '?', ';', ' '))
            if (preferred >= maxChars / 3) end = start + preferred + 1
        }
        if (end <= start) end = hardEnd
        parts += text.substring(start, end)
        start = end
    }
    return parts
}
