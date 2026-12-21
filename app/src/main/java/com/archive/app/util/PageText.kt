package com.archive.app.util

import com.archive.app.domain.PostComment
import com.archive.app.domain.PostDetail

/**
 * 拼装帖子详情页的「整页纯文本」，供详情页一键复制使用。
 *
 * 有的作者会把网址写成正文或评论里的普通文字（不包 `<a>`、用 `<br>` 拆行、夹全角符号或
 * 零宽字符），站点的外链抽取识别不到，也没法点开；用户想要的是能把原样文字整段拿走、
 * 自己粘到别处再清理。这里把页面上的原文（标题 / 正文 / 评论）按阅读顺序拼成一份文本：
 * 段落之间保留换行（与 [com.archive.app.ui.components.HtmlText] 的逐段渲染一致，
 * 拆行的内容不会被压成一行粘在一起），块与块之间空一行。
 *
 * 只取原文：AI 翻译只影响阅读展示，不写进剪贴板，避免把译文当原文存走。
 */
object PageText {

    /**
     * 标题 + 正文 + 评论拼成整页纯文本；空块自动省略。
     * [comments] 传入页面上实际展示的那部分评论（详情页只渲染前 50 条）。
     */
    fun fullText(post: PostDetail, comments: List<PostComment>): String {
        val blocks = mutableListOf<String>()
        post.title.trim().takeIf { it.isNotEmpty() }?.let(blocks::add)
        plainLines(post.contentHtml).takeIf { it.isNotEmpty() }?.let(blocks::add)
        comments.forEach { comment ->
            val body = plainLines(comment.content)
            if (body.isNotEmpty()) blocks += comment.commenter.trim() + ": " + body
        }
        return blocks.joinToString("\n\n")
    }

    /**
     * HTML → 保留段落的纯文本：一段一行，丢弃图片（图片没有可复制的文字）。
     * 与 [HtmlParser.htmlToPlainText]（列表摘要用，压成单行）不同，这里必须保留换行，
     * 否则作者用 `<br>` 拆成两行的网址会被拼成一个带空格的字符串。
     */
    fun plainLines(html: String?): String {
        if (html.isNullOrBlank()) return ""
        return HtmlParser.parse(html)
            .filterIsInstance<HtmlNode.Paragraph>()
            .map { paragraph -> paragraph.spans.joinToString("") { it.text }.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }
}
