package com.archive.app.data

import javax.inject.Inject
import javax.inject.Singleton

/** 作者列表里一位作者的定位信息（作者页左右滑动切换时用）。 */
data class CreatorRef(val service: String, val id: String)

/**
 * 「作者顺序快照」存储：仅从发现页 / 收藏页 / 相似·关联作者列表进入作者页时注册，
 * 作者页左右滑动就沿这份列表顺序切上一位 / 下一位作者。
 * 没有快照的入口（首页、通知、帖子详情、全局搜索等）不启用滑动，保持原版行为。
 */
@Singleton
class CreatorSequenceStore @Inject constructor() {

    private val contexts = LinkedHashMap<String, List<CreatorRef>>()
    private val lock = Any()

    fun put(key: String, refs: List<CreatorRef>) {
        synchronized(lock) {
            contexts.remove(key)
            contexts[key] = refs
            while (contexts.size > MAX_CONTEXTS) {
                val eldest = contexts.keys.firstOrNull() ?: break
                contexts.remove(eldest)
            }
        }
    }

    fun get(key: String): List<CreatorRef>? = synchronized(lock) { contexts[key] }

    private companion object {
        const val MAX_CONTEXTS = 6
    }
}
