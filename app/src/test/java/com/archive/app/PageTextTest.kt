package com.archive.app

import com.archive.app.domain.PostComment
import com.archive.app.domain.PostDetail
import com.archive.app.util.PageText
import org.junit.Assert.assertEquals
import org.junit.Test

class PageTextTest {

    private fun post(title: String = "Title", html: String = "<p>hello</p>") = PostDetail(
        service = "fanbox",
        creatorId = "c1",
        postId = "p1",
        title = title,
        contentHtml = html,
        added = null,
        published = null,
        edited = null,
        file = null,
        attachments = emptyList(),
        tags = emptyList(),
        prev = null,
        next = null,
        previewOnly = false,
    )

    private fun comment(commenter: String, content: String) = PostComment(
        id = "1",
        parentId = null,
        commenter = commenter,
        content = content,
        published = null,
    )

    @Test
    fun `plain lines keeps paragraph breaks for links split across lines`() {
        assertEquals(
            "https://\nexample.com/abc",
            PageText.plainLines("<p>https://</p><p>example.com/abc</p>"),
        )
        assertEquals(
            "https://\nexample.com/abc",
            PageText.plainLines("https://<br>example.com/abc"),
        )
        // 行内标签不打断同一行
        assertEquals(
            "see https://example.com/abc",
            PageText.plainLines("<p>see <b>https://</b>example.com/abc</p>"),
        )
    }

    @Test
    fun `plain lines decodes entities and drops images`() {
        assertEquals(
            "a & b",
            PageText.plainLines("<p>a &amp; b</p><p><img src=\"/data/x.jpg\"/></p>"),
        )
        assertEquals("", PageText.plainLines(""))
        assertEquals("", PageText.plainLines("   "))
    }

    @Test
    fun `full text joins title body and comments with blank lines`() {
        val text = PageText.fullText(
            post(title = "  Title  ", html = "<p>line one</p><p>line two</p>"),
            listOf(
                comment("alice", "<p>check https://example.com/a?b=1</p>"),
                comment("bob", "<p>first</p><p>second</p>"),
            ),
        )
        assertEquals(
            "Title\n\nline one\nline two\n\nalice: check https://example.com/a?b=1\n\nbob: first\nsecond",
            text,
        )
    }

    @Test
    fun `full text skips empty blocks`() {
        assertEquals(
            "Body only",
            PageText.fullText(
                post(title = "   ", html = "<p>Body only</p>"),
                listOf(comment("alice", "<p><img src=\"/data/x.jpg\"/></p>")),
            ),
        )
    }
}
