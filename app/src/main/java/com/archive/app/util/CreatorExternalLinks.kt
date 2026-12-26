package com.archive.app.util

/**
 * 从作者资料拼出原站收费 / 订阅主页链接。
 *
 * - FANBOX：`https://<publicId>.fanbox.cc`（publicId 即 FANBOX handle）；
 *   缺失时兜底 `https://www.pixiv.net/fanbox/creator/<id>`。
 * - Patreon：`https://www.patreon.com/<publicId>`。
 *
 * 作者的 pixiv 主页另由 [FanboxPixivLink] 从 FANBOX 网页头像下方的 pixiv 标志识别。
 */
object CreatorExternalLinks {

    fun paidPageUrl(service: String?, id: String?, publicId: String?): String? {
        val handle = publicId?.trim()?.takeIf { it.isNotEmpty() }
        return when (service?.lowercase()) {
            "fanbox" -> handle?.let { "https://$it.fanbox.cc" }
                ?: id?.trim()?.takeIf { it.isNotEmpty() }?.let { "https://www.pixiv.net/fanbox/creator/$it" }
            "patreon" -> handle?.let { "https://www.patreon.com/$it" }
            else -> null
        }
    }
}
