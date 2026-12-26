package com.archive.app.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 从 FANBOX 作者主页头像下方的社交图标里，识别「p」字 pixiv 图标对应的真实 pixiv 主页。
 *
 * FANBOX 网页是纯前端 SPA（HTML 只有 `<div id="root"></div>`），图标由 JS 调用
 * `https://api.fanbox.cc/creator.get?creatorId=<handle>` 动态渲染，返回值中的
 * `body.profileLinks` 就是头像下方那排社交图标（网站 / YouTube / pixiv / X ...）的链接数组。
 * 只有其中出现指向 pixiv 作者主页的链接才算有 pixiv 页面；简介文字里的链接不作数。
 *
 * 使用独立 OkHttpClient（不带 Pawchive 站点专属 UA / 拦截器），并做进程内缓存。
 */
object FanboxPixivLink {

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    /** key = creatorId；value = pixiv 主页 URL，空串表示「确认没有」，命中缓存不再请求。 */
    private val cache = ConcurrentHashMap<String, String>()

    private val CREATOR_HOST = Regex("""(?i)^([a-z0-9][a-z0-9_-]*)\.fanbox\.cc$""")

    /** 只认 pixiv 作者主页，排除 policies.pixiv.net、fanbox/creator、作品页、request 等。 */
    private val PIXIV_USER = Regex(
        """(?i)^https?://(?:www\.)?pixiv\.net/(?:users/(\d+)|member\.php\?id=(\d+))(?:[&#/?].*)?$""",
    )

    /**
     * 检测作者的 pixiv 主页。
     * 返回 null 表示「没有 pixiv 图标」或网络/接口失败；成功时返回规范化后的 pixiv 主页 URL。
     */
    suspend fun detect(paidPageUrl: String?): String? {
        val host = runCatching {
            java.net.URI(paidPageUrl.orEmpty()).host
        }.getOrNull()?.lowercase() ?: return null
        val creatorId = CREATOR_HOST.matchEntire(host)?.groupValues?.get(1) ?: return null
        cache[creatorId]?.let { return it.ifEmpty { null } }
        // 接口失败返回 null（不缓存，下次进入可重试）；成功但无图标返回 ""（缓存）
        val result = runCatching { fetch(creatorId) }.getOrNull() ?: return null
        cache[creatorId] = result
        return result.ifEmpty { null }
    }

    private suspend fun fetch(creatorId: String): String = withContext(Dispatchers.IO) {
        val url = "https://api.fanbox.cc/creator.get?creatorId=$creatorId"
        // FANBOX 前端从作者子域调用该接口带 Origin/Referer；两种来源依次尝试
        val origins = listOf("https://$creatorId.fanbox.cc", "https://www.fanbox.cc")
        var lastError: Exception? = null
        for (origin in origins) {
            val request = Request.Builder()
                .url(url)
                .header("Origin", origin)
                .header("Referer", "$origin/")
                .header("Accept", "application/json")
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36",
                )
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        lastError = IllegalStateException("HTTP ${response.code}")
                        return@use
                    }
                    val body = response.body?.string().orEmpty()
                    return@withContext parseProfileLinks(body)
                }
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("FANBOX API failed")
    }

    /** 从 creator.get 的 JSON 里读取 body.profileLinks；空串 = 确认没有 pixiv 图标。 */
    fun parseProfileLinks(json: String): String {
        val root = JSONObject(json)
        if (root.has("error")) error("FANBOX API error: ${root.optString("error")}")
        val links = root.optJSONObject("body")?.optJSONArray("profileLinks")
            ?: error("missing profileLinks")
        for (i in 0 until links.length()) {
            val href = links.optString(i, "").trim()
            val match = PIXIV_USER.matchEntire(href) ?: continue
            val id = match.groupValues[1].ifBlank { match.groupValues[2] }
            return "https://www.pixiv.net/users/$id"
        }
        return ""
    }
}
