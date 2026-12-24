package com.archive.app.data

import com.archive.app.domain.PostSummary
import javax.inject.Inject
import javax.inject.Singleton

/** 列表里一条帖子的定位信息（打开详情 / 沿列表切篇都用它拼路由）。 */
data class PostRef(val service: String, val creatorId: String, val postId: String)

fun PostSummary.toRef(): PostRef = PostRef(service, creatorId, postId)

/**
 * 「列表顺序快照」存储：从首页信息流 / 搜索结果打开帖子详情时，把**当前列表的
 * 帖子顺序**存进来，详情页左右滑动就沿着这个顺序切下一篇/上一篇——而不是站点
 * 返回的作者前后篇（那只在作者页打开时才是用户想要的顺序）。
 *
 * 键 = 打开来源（如 "home-feed" / "home-search" / "global-posts"），同一来源
 * 再次打开会覆盖；数量上限防止无限增长（每条只是三个 ID，几百条也很小）。
 */
@Singleton
class PostSequenceStore @Inject constructor() {

    private val contexts = LinkedHashMap<String, List<PostRef>>()
    private val lock = Any()

    fun put(key: String, refs: List<PostRef>) {
        synchronized(lock) {
            contexts.remove(key)
            contexts[key] = refs
            while (contexts.size > MAX_CONTEXTS) {
                val eldest = contexts.keys.firstOrNull() ?: break
                contexts.remove(eldest)
            }
        }
    }

    fun get(key: String): List<PostRef>? = synchronized(lock) { contexts[key] }

    private companion object {
        const val MAX_CONTEXTS = 6
    }
}
