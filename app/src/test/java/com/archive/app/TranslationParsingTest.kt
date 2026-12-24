package com.archive.app

import com.archive.app.data.parsePostTranslation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 翻译回复解析的回归测试。
 *
 * 核心场景来自线上实测（2026-10-08）：模型在 JSON 字符串里直接换行 → JSON 非法 →
 * 旧实现把整段原始 JSON 当正文贴进了帖子。契约改成哨兵分段后，这批用例钉住各条解析路径。
 */
class TranslationParsingTest {

    private val title = "Alexis Rhodes / Asuka Tenjoin | Yu-Gi-Oh [请求]"
    private val html = "套装总共包含100多张图片，尽情享受！存档密码是 [这里] (点击/轻触 '这里')"

    @Test
    fun `parses sentinel format with multiline html`() {
        val raw = "<<<TITLE\n$title\nTITLE>>>\n<<<HTML\n<p>第一段</p>\n\n<p>第二段</p>\nHTML>>>"

        val result = parsePostTranslation(raw, fallbackTitle = "原标题")

        assertEquals(title, result.title)
        assertEquals("<p>第一段</p>\n\n<p>第二段</p>", result.html)
    }

    /** 正文里出现引号、大括号、方括号都不能破坏解析 —— 这正是弃用 JSON 的原因。 */
    @Test
    fun `sentinel survives braces quotes and links in html`() {
        val raw = "<<<TITLE\n$title\nTITLE>>>\n<<<HTML\n" +
            "<p>Password is <a href=\"https://x.com/{a}\">[这里]</a> (Click/Tap on 'here')</p>\n" +
            "{\"not\":\"json\"}\nHTML>>>"

        val result = parsePostTranslation(raw, fallbackTitle = "原标题")

        assertTrue(result.html.contains("<a href=\"https://x.com/{a}\">[这里]</a>"))
        assertTrue(result.html.contains("{\"not\":\"json\"}"))
    }

    /** 线上实测的失败形状：JSON 字符串里带原始换行 → 非法 JSON，靠正则修补救回。 */
    @Test
    fun `repairs json with raw newlines inside string`() {
        val raw = "{\"title\":\"$title\",\"html\":\"\n\n$html\"}"

        val result = parsePostTranslation(raw, fallbackTitle = "原标题")

        assertEquals(title, result.title)
        assertEquals(html, result.html)
    }

    @Test
    fun `parses well formed json`() {
        val raw = "{\"title\":\"标题\",\"html\":\"<p>正文</p>\"}"

        val result = parsePostTranslation(raw, fallbackTitle = "原标题")

        assertEquals("标题", result.title)
        assertEquals("<p>正文</p>", result.html)
    }

    /**
     * 线上实测（2026-10-08）：小模型把提示词里的格式示例当成译文照抄回来，
     * 整篇帖子被替换成「译文标题 / 译文正文 HTML」。解析层必须拒绝这种情况。
     */
    @Test
    fun `placeholder echo is rejected instead of replacing the post`() {
        val raw = "<<<TITLE\n<译文标题>\nTITLE>>>\n<<<HTML\n<译文正文 HTML>\nHTML>>>"

        val error = runCatching { parsePostTranslation(raw, fallbackTitle = "原标题") }.exceptionOrNull()

        assertTrue("应该抛出明确错误，而不是把占位文字当成译文", error is IllegalStateException)
    }

    @Test
    fun `falls back to whole text as body`() {
        val result = parsePostTranslation("就是一段没有标记的译文", fallbackTitle = "原标题")

        assertEquals("原标题", result.title)
        assertEquals("就是一段没有标记的译文", result.html)
    }

    @Test
    fun `strips uppercase json code fence`() {
        val raw = "```JSON\n{\"title\":\"标题\",\"html\":\"<p>正文</p>\"}\n```"

        val result = parsePostTranslation(raw, fallbackTitle = "原标题")

        assertEquals("标题", result.title)
        assertEquals("<p>正文</p>", result.html)
    }

    /** 回归：模型用 \uXXXX 输出非 ASCII 字符且 JSON 非法走修补路径时，正文不能残留字面量转义。 */
    @Test
    fun `unicode escapes are decoded on repaired json path`() {
        val raw = "{\"title\":\"\\u6807\\u9898\",\"html\":\"<p>\\u4f60\\u597d\n第二段</p>\"}"

        val result = parsePostTranslation(raw, fallbackTitle = "原标题")

        assertEquals("标题", result.title)
        assertEquals("<p>你好\n第二段</p>", result.html)
    }

    @Test
    fun `escaped newlines do not get double transformed`() {
        // JSON 里 `\\n` 表示字面量反斜杠+n，不应被当成换行；真正的换行保持换行。
        // 故意夹一个字符串内的原始换行，让解析走正则修补 + unescape 路径。
        val raw = "{\"title\":\"T\",\"html\":\"<p>a\\\\nb\nnext</p>\"}"

        val result = parsePostTranslation(raw, fallbackTitle = "原标题")

        assertEquals("<p>a\\nb\nnext</p>", result.html)
    }

    /** 只有标题哨兵、没有 HTML 哨兵时，去掉格式标记后再把剩余内容当正文。 */
    @Test
    fun `title sentinel without html sentinel does not leak markers`() {
        val raw = "<<<TITLE\n标题\nTITLE>>>\n<p>正文</p>"

        val result = parsePostTranslation(raw, fallbackTitle = "原标题")

        assertEquals("标题", result.title)
        assertEquals("<p>正文</p>", result.html)
    }

    @Test
    fun `missing closing sentinel is rejected instead of treated as success`() {
        val missingHtmlClose = "<<<TITLE\n标题\nTITLE>>>\n<<<HTML\n<p>半截正文"
        val missingHtmlOpen = "<<<TITLE\n标题\nTITLE>>>\n<p>正文</p>\nHTML>>>"

        assertTrue(
            runCatching { parsePostTranslation(missingHtmlClose, "原标题") }.exceptionOrNull()
                is IllegalStateException,
        )
        assertTrue(
            runCatching { parsePostTranslation(missingHtmlOpen, "原标题") }.exceptionOrNull()
                is IllegalStateException,
        )
    }

    /** 模型漏转义反斜杠时（如 Windows 路径），未知转义要原样保留而不是吞掉反斜杠。 */
    @Test
    fun `unknown escapes are preserved on repaired json path`() {
        val raw = "{\"title\":\"T\",\"html\":\"<p>C:\\Users\\Name\\Data\n第二行</p>\"}"

        val result = parsePostTranslation(raw, fallbackTitle = "原标题")

        assertEquals("<p>C:\\Users\\Name\\Data\n第二行</p>", result.html)
    }

    /** 译文正文里合法的 ``` 代码块不能被外层围栏清理误删。 */
    @Test
    fun `code fence inside translated html is preserved`() {
        val raw = "<<<TITLE\n代码\nTITLE>>>\n<<<HTML\n<pre><code>```js\nconst a = 1\n```</code></pre>\nHTML>>>"

        val result = parsePostTranslation(raw, fallbackTitle = "原标题")

        assertTrue(result.html.contains("```js"))
        assertTrue(result.html.endsWith("</code></pre>"))
    }

    @Test
    fun `empty html sentinel is rejected`() {
        val raw = "<<<TITLE\n标题\nTITLE>>>\n<<<HTML\n   \nHTML>>>"

        assertTrue(
            runCatching { parsePostTranslation(raw, "原标题") }.exceptionOrNull()
                is IllegalStateException,
        )
    }
}