package com.archive.data.repository

import android.net.Uri
import com.archive.core.model.Attachment
import com.archive.core.model.DownloadRuleFileType
import com.archive.core.model.DownloadType
import com.archive.core.model.Post
import java.net.URLConnection
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 下载规则引擎（ARCH-FEATURE-002：按创作者/服务/文件类型自动下载 + 批量任务编排）。
 *
 * 在帖子详情页触发"按规则下载"时：
 * 1. 读取启用中的规则（[DownloadRuleRepository.getEnabledRules]）；
 * 2. 遍历帖子的 file + attachments，按扩展名推断文件类型；
 * 3. 逐条规则匹配（创作者/服务/文件类型），命中则通过 [DownloadCenter] 入队；
 * 4. 单附件最多入队一次（命中即 break），返回入队数量供 UI 反馈。
 *
 * 附件 URL 构造与既有逻辑一致：`https://file.pawchive.pw/data{path}`。
 */
@Singleton
class DownloadRuleEngine @Inject constructor(
    private val ruleRepository: DownloadRuleRepository,
    private val downloadEnqueuer: DownloadEnqueuer
) {

    companion object {
        // 与 PostDetailFragment.isImageFile / isVideoFile 保持一致（ARCH-BUG-MINOR-18）
        private val IMAGE_EXTENSIONS = setOf(
            "jpg", "jpeg", "jpe", "png", "gif", "webp", "bmp",
            "tif", "tiff", "heic", "heif"
        )
        private val VIDEO_EXTENSIONS = setOf(
            "mp4", "webm", "mov", "m4v", "mkv",
            "ts", "flv", "wmv", "ogv"
        )

        /** 按文件名扩展名推断下载类型；无法识别返回 null（不参与规则匹配）。 */
        fun detectType(fileName: String): DownloadType? {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return when {
                ext in IMAGE_EXTENSIONS -> DownloadType.IMAGE
                ext in VIDEO_EXTENSIONS -> DownloadType.VIDEO
                ext.isEmpty() -> null
                else -> DownloadType.ATTACHMENT
            }
        }

        /** 规则是否匹配指定下载类型（ALL 匹配一切）。 */
        fun ruleMatchesFileType(ruleType: DownloadRuleFileType, downloadType: DownloadType): Boolean {
            if (ruleType == DownloadRuleFileType.ALL) return true
            return when (ruleType) {
                DownloadRuleFileType.IMAGE -> downloadType == DownloadType.IMAGE
                DownloadRuleFileType.VIDEO -> downloadType == DownloadType.VIDEO
                DownloadRuleFileType.ATTACHMENT -> downloadType == DownloadType.ATTACHMENT
                DownloadRuleFileType.ALL -> true
            }
        }

        /** 推断 MIME 类型（附件下载入参；未知时回退 octet-stream）。 */
        fun guessMimeType(fileName: String): String {
            return URLConnection.guessContentTypeFromName(fileName) ?: "application/octet-stream"
        }
    }

    /**
     * 对帖子应用启用中的规则，批量入队匹配的附件下载。
     *
     * @return 实际入队的 recordId 列表（去重后），供调用方跟踪每条下载的状态变化以弹 Toast
     */
    suspend fun enqueueMatches(post: Post): List<String> {
        val rules = ruleRepository.getEnabledRules()
        if (rules.isEmpty()) return emptyList()

        // 归一化主文件（PostFile）与附件（Attachment）为 (文件名, 路径, previewOnly) 列表
        val files = buildList<Triple<String, String, Boolean?>> {
            post.file?.let { file ->
                val name = file.name.orEmpty()
                if (name.isNotBlank()) add(Triple(name, file.path.orEmpty(), file.previewOnly))
            }
            post.attachments.orEmpty().forEach { attachment ->
                val name = attachment.name.orEmpty()
                if (name.isNotBlank()) add(Triple(name, attachment.path.orEmpty(), attachment.previewOnly))
            }
        }

        val recordIds = mutableListOf<String>()
        // 序号 = 该文件在作品内的网站排序（主文件 + 附件的既定顺序，1 起算），
        // 「文件顺序」命名格式（作品名(1)、作品名(2)……）用它编号
        files.forEachIndexed { index, (name, path, previewOnly) ->
            val type = detectType(name) ?: return@forEachIndexed
            val matched = rules.any { rule ->
                (rule.creatorId == null || rule.creatorId == post.user) &&
                    (rule.service == null || rule.service == post.service) &&
                    ruleMatchesFileType(rule.fileType, type)
            }
            if (!matched) return@forEachIndexed

            val url = buildFileUrl(path)
            // path 缺失（数据残缺帖：只有 name 没有 path）时 URL 为空串，入队后
            // Request.Builder().url("") 必抛异常，只会留下一条晦涩的失败记录——直接跳过。
            if (url.isBlank()) return@forEachIndexed
            // preview_only：站点仅收录预览、原图未导入，直接下载必 404（FEAT-PREVIEW-ONLY-SKIP）。
            // 跳过下载、落一条带原因的记录，站点补齐后在下载中心重试即可。
            if (previewOnly == true) {
                recordIds.add(
                    downloadEnqueuer.enqueuePreviewOnlySkipped(url, name, guessMimeType(name), type)
                )
                return@forEachIndexed
            }
            val postTitle = post.title?.takeIf { it.isNotBlank() }
            val orderIndex = index + 1
            val recordId = when (type) {
                DownloadType.IMAGE ->
                    downloadEnqueuer.enqueueImageDownload(url, name, subfolderName = postTitle, orderIndex = orderIndex)
                DownloadType.VIDEO ->
                    downloadEnqueuer.enqueueVideoDownload(url, name, subfolderName = postTitle, orderIndex = orderIndex)
                DownloadType.ATTACHMENT ->
                    downloadEnqueuer.enqueueAttachmentDownload(
                        url, name, guessMimeType(name),
                        subfolderName = postTitle,
                        orderIndex = orderIndex,
                    )
            }
            recordIds.add(recordId)
        }
        return recordIds
    }

    /**
     * 构造附件直链：与 PostDetailFragment.buildFileUrl 行为保持一致
     * （补前导斜杠 + 对 path 做 URL 编码、保留 "/"）。
     *
     * 此前直接拼接原始 path，文件名含空格/中文/# 等字符时 URL 非法，
     * 服务端返回 404 —— 规则匹配明明命中了，用户却只看到"下载失败"。
     */
    private fun buildFileUrl(path: String): String {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return ""
        val normalized = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        return "https://file.pawchive.pw/data${Uri.encode(normalized, "/")}"
    }
}
