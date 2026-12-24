package com.archive.app

import com.archive.app.data.normalizeBaseUrlValue
import com.archive.app.util.Fmt
import com.archive.app.util.HtmlNode
import com.archive.app.util.HtmlParser
import com.archive.app.util.UpdateNotes
import com.archive.core.api.SessionInterceptor
import com.archive.core.error.AppError
import com.archive.core.util.ContentUpdateConstants
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-12 修复批次的核心回归：cookie 规范化、错误文案、时区、Markdown/HTML、Base URL。 */
class FixRegressionTest {

    // ── Cookie 规范化 ──

    @Test
    fun `cookie normalization never leaves a session prefix`() {
        assertEquals("abc", SessionInterceptor.normalizeSessionValue("abc"))
        assertEquals("abc", SessionInterceptor.normalizeSessionValue("session=abc"))
        assertEquals("abc", SessionInterceptor.normalizeSessionValue("session=abc; cf_clearance=x; __cf_bm=y"))
        assertEquals("a=b", SessionInterceptor.normalizeSessionValue("session=a=b"))
        assertEquals("abc", SessionInterceptor.normalizeSessionValue("  session=abc  "))
        // 整段 Cookie 但没有 session：不能把别的 cookie 当会话值
        assertEquals("", SessionInterceptor.normalizeSessionValue("cf_clearance=x; __cf_bm=y"))
        assertEquals("", SessionInterceptor.normalizeSessionValue("   "))
    }

    // ── AppError.message ──

    @Test
    fun `app errors expose readable message to ui`() {
        assertEquals("用户名已存在", AppError.Business("用户名已存在").message)
        assertEquals("boom", AppError.Unknown(IllegalStateException("boom")).message)
        assertTrue(AppError.Auth(AppError.Auth.Reason.SESSION_EXPIRED).message!!.contains("登录"))
        assertTrue(AppError.Auth(AppError.Auth.Reason.NOT_LOGGED_IN).message!!.contains("登录"))
        assertTrue(AppError.Network(AppError.Network.Kind.TIMEOUT).message!!.contains("超时"))
        assertTrue(AppError.Server(429, null).message!!.contains("频繁"))
        assertTrue(AppError.Server(500, null).message!!.isNotBlank())
        assertTrue(AppError.CloudflareChallenge().message!!.isNotBlank())
    }

    // ── 时间格式 ──

    @Test
    fun `iso date converts offset to device timezone`() {
        val iso = "2026-12-21T20:00:00+05:30"
        val expected = OffsetDateTime.parse(iso)
            .atZoneSameInstant(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

        assertEquals(expected, Fmt.isoDate(iso))
        // 无时区的 API 字符串仍按本地时间展示，不能被当作 UTC 再偏移一次
        assertEquals("2026-12-21 20:00", Fmt.isoDate("2026-12-21T20:00:00"))
    }

    @Test
    fun `relative iso with an offset is just now not hours ago`() {
        val recent = OffsetDateTime.now(ZoneOffset.ofHoursMinutes(5, 30))
            .minusSeconds(30)
            .toString()

        assertEquals("刚刚", Fmt.relativeIso(recent))
    }

    // ── 更新日志 Markdown ──

    @Test
    fun `snake case inside code spans is not turned into italics`() {
        assertEquals("<b>foo_bar_baz</b><br>", UpdateNotes.toHtml("`foo_bar_baz`"))
        assertEquals(
            "<b>foo_bar</b> and <b>baz_qux</b><br>",
            UpdateNotes.toHtml("`foo_bar` and `baz_qux`"),
        )
        assertEquals("<i>note</i><br>", UpdateNotes.toHtml("_note_"))
    }

    @Test
    fun `link with underscores and ampersand stays a valid target`() {
        val html = UpdateNotes.toHtml("See [docs](https://example.com/a_b_c?x=1&y=2)")

        val spans = HtmlParser.parse(html).flatMap { (it as? HtmlNode.Paragraph)?.spans.orEmpty() }
        val link = spans.firstOrNull { it.link != null }
        assertEquals("https://example.com/a_b_c?x=1&y=2", link?.link)
        assertTrue("链接文本里不能混入斜体标签: $html", !html.contains("<i>"))
    }

    // ── HTML 解析 ──

    @Test
    fun `inline tags do not add spaces to plain text excerpts`() {
        assertEquals("Hello world!", HtmlParser.htmlToPlainText("<p>Hello <b>world</b>!</p>"))
        assertEquals("这是重点内容", HtmlParser.htmlToPlainText("这是<b>重点</b>内容"))
        assertEquals(
            "Wizard Segs Animation : link",
            HtmlParser.htmlToPlainText(
                "<p>Wizard Segs</p><p>Animation : <a href=\"https://x\">link</a></p>",
            ),
        )
    }

    @Test
    fun `attributes are boundary anchored and entity decoded`() {
        val image = HtmlParser.parse("<img data-src=\"lazy\" src=\"real.jpg?a=1&amp;b=2\">")
            .single() as HtmlNode.Image
        assertEquals("real.jpg?a=1&b=2", image.src)

        val spans = HtmlParser.parse("<p><a data-href=\"wrong\" href=\"right\">x</a></p>")
            .flatMap { (it as? HtmlNode.Paragraph)?.spans.orEmpty() }
        assertEquals("right", spans.first { it.link != null }.link)
    }

    // ── Base URL 规范化 ──

    @Test
    fun `explicit http and host port are preserved`() {
        assertEquals("http://nas:5000", normalizeBaseUrlValue("http://nas:5000"))
        assertEquals("http://archive:8080/app", normalizeBaseUrlValue("http://archive:8080/app/"))
        assertEquals(
            "https://pawchive.pw:8443/x.y",
            normalizeBaseUrlValue("pawchive.pw:8443/x.y"),
        )
        assertEquals(
            "https://192.168.1.5:8080/index.html",
            normalizeBaseUrlValue("192.168.1.5:8080/index.html"),
        )
        assertEquals("https://pawchive.pw", normalizeBaseUrlValue("pawchive.pw/"))
    }

    @Test
    fun `pseudo schemes and missing slash are corrected`() {
        assertEquals("https://pawchive.pw", normalizeBaseUrlValue("httoz://pawchive.pw"))
        assertEquals("https://pawchive.pw", normalizeBaseUrlValue("httoz:pawchive.pw"))
        assertEquals("https://pawchive.pw", normalizeBaseUrlValue("http:/pawchive.pw"))
        assertEquals("", normalizeBaseUrlValue("   "))
        assertEquals("", normalizeBaseUrlValue("http://"))
    }

    @Test
    fun `content update notification targets the real main activity`() {
        assertEquals("com.archive.app.MainActivity", ContentUpdateConstants.ACTIVITY_CLASS_NAME)
    }
}
