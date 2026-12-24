package com.archive.app.data

import com.archive.app.domain.PostDetail
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 帖子详情预取缓存 + 滑动切篇的进场衔接状态。
 *
 * - 本帖详情加载成功后预取相邻篇（沿列表顺序或作者前后篇）写入这里；
 *   滑动切过去时新页命中缓存直接渲染，全程无加载动画；
 * - 缓存带 5 分钟新鲜度：过期自动失效走正常网络加载，不会一直显示旧内容；
 * - [pendingEnterSide] 记录滑动提交的方向，新详情页据此从相反侧滑入，
 *   与旧页的滑出衔接成连续翻页效果。
 */
@Singleton
class PostDetailPrefetcher @Inject constructor() {

    private data class Entry(val detail: PostDetail, val at: Long)

    // accessOrder = true：命中即视为最近使用，容量超限淘汰最旧的
    private val cache = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private val lock = Any()

    /** 上一次滑动提交传来的进场方向（-1 = 新页从左滑入，1 = 从右滑入，0 = 无）。 */
    @Volatile
    var pendingEnterSide: Int = 0
        private set

    fun setPendingEnterSide(side: Int) {
        pendingEnterSide = side.coerceIn(-1, 1)
    }

    /** 读取并清除进场方向（新详情页创建时取走，避免影响后续导航）。 */
    fun takePendingEnterSide(): Int {
        val side = pendingEnterSide
        pendingEnterSide = 0
        return side
    }

    fun put(key: String, detail: PostDetail) {
        synchronized(lock) {
            cache.remove(key)
            cache[key] = Entry(detail, System.currentTimeMillis())
            while (cache.size > MAX_ENTRIES) {
                val eldest = cache.keys.firstOrNull() ?: break
                cache.remove(eldest)
            }
        }
    }

    /** 命中且新鲜（5 分钟内预取的）才返回；否则走正常网络加载。 */
    fun get(key: String): PostDetail? = synchronized(lock) {
        cache[key]?.takeIf { System.currentTimeMillis() - it.at <= FRESH_TTL_MS }?.detail
    }

    /** 是否已有新鲜缓存（预取去重用）。 */
    fun hasFresh(key: String): Boolean = get(key) != null

    private companion object {
        const val MAX_ENTRIES = 8
        const val FRESH_TTL_MS = 5 * 60 * 1000L
    }
}
