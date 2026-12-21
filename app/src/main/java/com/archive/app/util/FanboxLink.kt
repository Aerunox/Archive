package com.archive.app.util

/**
 * 从粘贴文本里识别 FANBOX 作者链接 → (fanbox handle / 旧版数字 creator id)。
 *
 * Pawchive 的 fanbox 作者记录里两个身份字段各有用处：
 * - `id`：数字 creator id，profile / 帖子等接口路径只认它；
 * - `publicId`：就是 FANBOX 的 handle —— 子域名 `maruput.fanbox.cc` 与 `fanbox.cc/@maruput`
 *   里的那一段（实测对应关系：handle `maruput` ↔ `id=119251`、`public_id=maruput`）。
 *
 * 所以用户粘贴常见作者链接时：handle 可以按 `public_id` 在本地作者库精确反查（作者库需已同步）；
 * 旧版 `pixiv.net/fanbox/creator/<数字 id>` 链接另带数字 id，本地未命中还能在线 profile 兜底。
 */
object FanboxLink {

    data class Parsed(
        /** fanbox handle（统一小写）；来自 `<handle>.fanbox.cc` 或 `fanbox.cc/@<handle>`。 */
        val handle: String? = null,
        /** 数字 creator id；来自旧版 `pixiv.net/fanbox/creator/<id>` 链接。 */
        val creatorId: String? = null,
    )

    /** `fanbox.cc/@handle`（可带 www./m. 前缀，可省略协议；后面可跟 /posts/123 等路径）。 */
    private val AT_HANDLE = Regex(
        """(?i)(?:https?://)?(?:www\.|m\.)?fanbox\.cc/@([A-Za-z0-9_-]+)""",
    )

    /** `<handle>.fanbox.cc/...`（可省略协议）；handle 不能是站点自有子域。 */
    private val SUBDOMAIN = Regex(
        """(?i)(?:https?://)?([A-Za-z0-9_-]+)\.fanbox\.cc(?![A-Za-z0-9.-])""",
    )

    /** 旧版 pixiv 站内 FANBOX 作者页：`pixiv.net/fanbox/creator/<数字 id>`。 */
    private val LEGACY_CREATOR = Regex(
        """(?i)pixiv\.net/fanbox/creator/(\d+)""",
    )

    /**
     * fanbox.cc 的自有子域，不是作者 handle。
     * 注意顺序：`www.fanbox.cc/@handle` 必须先由 [AT_HANDLE] 认出 handle，
     * 否则子域规则会把 `www` 误当作者；`www.fanbox.cc/`（无 @）则靠这张表排除。
     */
    private val RESERVED_SUBDOMAINS = setOf(
        "www", "api", "help", "blog", "about", "support", "assets", "static",
        "login", "signup", "register", "m", "en", "ja", "zh", "ko", "tw",
        "pixiv", "creator", "creators", "post", "posts", "account", "auth",
    )

    /**
     * 解析粘贴内容里的 FANBOX 作者链接。
     * 不是 Fanbox 作者链接（含站点自身子域、无 handle 的首页等）返回 null。
     */
    fun parse(text: String?): Parsed? {
        val raw = text?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val handle = AT_HANDLE.find(raw)?.groupValues?.get(1)?.lowercase()
            ?: SUBDOMAIN.find(raw)?.groupValues?.get(1)?.lowercase()
                ?.takeIf { it !in RESERVED_SUBDOMAINS }
        val creatorId = LEGACY_CREATOR.find(raw)?.groupValues?.get(1)
        if (handle == null && creatorId == null) return null
        return Parsed(handle = handle, creatorId = creatorId)
    }
}
