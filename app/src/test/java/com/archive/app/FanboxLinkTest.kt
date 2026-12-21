package com.archive.app

import com.archive.app.util.FanboxLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FanboxLinkTest {

    @Test
    fun `subdomain links yield the lowercase handle`() {
        assertEquals("maruput", FanboxLink.parse("https://maruput.fanbox.cc/")?.handle)
        assertEquals("yellowbea", FanboxLink.parse("https://YellowBea.Fanbox.cc/posts/123?utm=x")?.handle)
        assertEquals("anno-ans", FanboxLink.parse("anno-ans.fanbox.cc")?.handle)
        // 分享文案里夹着链接也能认出来（后面跟中文标点不吞字符）
        assertEquals("maruput", FanboxLink.parse("推荐这个作者 https://maruput.fanbox.cc。")?.handle)
        assertNull(FanboxLink.parse("https://maruput.fanbox.cc/")?.creatorId)
    }

    @Test
    fun `fanbox cc at-handle links yield the handle`() {
        assertEquals("yellowbea", FanboxLink.parse("https://www.fanbox.cc/@yellowbea")?.handle)
        assertEquals("yellowbea", FanboxLink.parse("https://www.fanbox.cc/@YellowBea/posts/456")?.handle)
        assertEquals("maruput", FanboxLink.parse("https://fanbox.cc/@maruput")?.handle)
        assertEquals("maruput", FanboxLink.parse("fanbox.cc/@maruput/plans/1")?.handle)
        // www + @handle 必须先按 @handle 认，不能把 www 当成 handle
        assertEquals("maruput", FanboxLink.parse("https://www.fanbox.cc/@maruput")?.handle)
    }

    @Test
    fun `legacy pixiv fanbox creator link yields the numeric id`() {
        val parsed = FanboxLink.parse("https://www.pixiv.net/fanbox/creator/119251?utm_source=share")
        assertEquals("119251", parsed?.creatorId)
        assertNull(parsed?.handle)
    }

    @Test
    fun `site subdomains and non-fanbox text are not creator links`() {
        assertNull(FanboxLink.parse("https://www.fanbox.cc/"))
        assertNull(FanboxLink.parse("https://api.fanbox.cc/creator.get?creatorId=maruput"))
        assertNull(FanboxLink.parse("https://help.fanbox.cc/hc/ja"))
        assertNull(FanboxLink.parse("https://maruput.fanbox.cc.evil.com/"))
        assertNull(FanboxLink.parse("https://example.com/"))
        assertNull(FanboxLink.parse("maruput"))
        assertNull(FanboxLink.parse(""))
        assertNull(FanboxLink.parse(null))
    }
}
