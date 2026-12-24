package com.archive.app

import com.archive.app.data.splitHtmlForTranslation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 长文翻译分块器的回归测试：切完必须标签成对、内容不丢、坏结构不硬切。 */
class HtmlChunkerTest {

    @Test
    fun `short html is not split`() {
        val html = "<p>你好</p><p>世界</p>"

        assertEquals(listOf(html), splitHtmlForTranslation(html, 1000))
    }

    @Test
    fun `top level blocks are split on boundaries and preserve original`() {
        val html = "<h2>标题</h2><p>第一段正文</p><p>第二段正文</p><ul><li>一</li><li>二</li></ul>"

        val chunks = splitHtmlForTranslation(html, 30)

        assertTrue("应该切成多块", chunks.size > 1)
        assertTrue("每块不超过上限: ${chunks.map { it.length }}", chunks.all { it.length <= 30 })
        assertEquals("顶层块都完整放入时不应改写内容", html, chunks.joinToString(""))
        // 段落不能从中间切开
        assertTrue(chunks.any { it.endsWith("</p>") })
    }

    @Test
    fun `oversized paragraph is split inside with tags balanced`() {
        val text = "这是一段很长的正文内容，用来测试在单个段落超过上限时的切分行为。".repeat(8)
        val html = "<p>$text</p>"

        val chunks = splitHtmlForTranslation(html, 120)

        assertTrue("应该切成多块", chunks.size > 1)
        assertTrue("每块不超过上限: ${chunks.map { it.length }}", chunks.all { it.length <= 120 })
        chunks.forEach { chunk ->
            assertTrue("每块都以 p 开始", chunk.startsWith("<p>"))
            assertTrue("每块都以 p 结束", chunk.endsWith("</p>"))
            assertEquals("p 标签必须成对", 1, Regex("<p>").findAll(chunk).count())
            assertEquals("p 标签必须成对", 1, Regex("</p>").findAll(chunk).count())
        }
        val mergedText = chunks.joinToString("") { it.removePrefix("<p>").removeSuffix("</p>") }
        assertEquals("切分不能丢字", text, mergedText)
    }

    @Test
    fun `oversized nested block repeats wrapper for every part`() {
        val para = "嵌套块里的长正文段落内容，需要确保外层 div 在每块里都闭合。".repeat(4)
        val html = "<div class=\"box\"><h3>小标题</h3><p>$para</p><p>$para</p></div>"

        val chunks = splitHtmlForTranslation(html, 150)

        assertTrue("应该切成多块", chunks.size > 1)
        assertTrue("每块不超过上限: ${chunks.map { it.length }}", chunks.all { it.length <= 150 })
        chunks.forEach { chunk ->
            assertTrue("每块都以外层 div 开头: ${chunk.take(30)}", chunk.startsWith("<div class=\"box\">"))
            assertTrue("每块都闭合外层 div", chunk.endsWith("</div>"))
            assertEquals("div 成对", 1, Regex("<div class=\"box\">").findAll(chunk).count())
            assertEquals("div 成对", 1, Regex("</div>").findAll(chunk).count())
        }
    }

    @Test
    fun `void elements and quoted angle brackets do not confuse splitter`() {
        val html = "<p title=\"a > b\">第一段文字</p><p>第二段文字</p><img src=\"https://x/y.png\"><p>第三段</p>"

        val chunks = splitHtmlForTranslation(html, 30)

        assertTrue(chunks.size > 1)
        assertEquals(html, chunks.joinToString(""))
    }

    @Test
    fun `structurally incomplete html is returned unsplit`() {
        val missingClose = "<p>没有闭合的段落<div><p>内层</p>"
        val unmatchedClose = "<p>段落</p></div>"
        val brokenTag = "<p>正文<"

        assertEquals(listOf(missingClose), splitHtmlForTranslation(missingClose, 5))
        assertEquals(listOf(unmatchedClose), splitHtmlForTranslation(unmatchedClose, 5))
        assertEquals(listOf(brokenTag), splitHtmlForTranslation(brokenTag, 5))
    }

    @Test
    fun `plain long text splits without losing characters`() {
        val text = "这是一个没有标签的长文本段落，用来测试纯文本切分。".repeat(10)

        val chunks = splitHtmlForTranslation(text, 60)

        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 60 })
        assertEquals(text, chunks.joinToString(""))
    }
}
