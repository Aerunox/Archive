package com.archive.app.util

import java.time.Duration
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Formatting helpers. java.time is available on minSdk 24 via core desugaring. */
object Fmt {

    fun relative(unixSeconds: Long?): String {
        if (unixSeconds == null || unixSeconds <= 0) return "未知"
        // 一步构造目标时间，避免 now() 两次取值不一致带来的偏差
        val time = java.time.Instant.ofEpochSecond(unixSeconds)
            .atZone(java.time.ZoneId.systemDefault())
            .toLocalDateTime()
        return relative(LocalDateTime.now(), time)
    }

    fun relative(now: LocalDateTime, time: LocalDateTime): String {
        val d = Duration.between(time, now)
        val seconds = d.seconds
        return when {
            // 未来时间（定时发布/时钟偏差）不应显示"刚刚"
            seconds < -60 -> "即将"
            seconds < 60 -> "刚刚"
            seconds < 3600 -> "${seconds / 60} 分钟前"
            seconds < 86400 -> "${seconds / 3600} 小时前"
            seconds < 86400 * 30 -> "${seconds / 86400} 天前"
            seconds < 86400L * 365 -> "${seconds / 86400 / 30} 个月前"
            else -> "${seconds / 86400 / 365} 年前"
        }
    }

    /**
     * 相对时间。API 的 ISO 字符串可能不带时区（"2026-10-06T07:00:00"，视为本地时间）；
     * 带 `Z` / 偏移的绝对时间（GitHub 发布时间、epochMillis→Instant 字符串）换算到设备时区后再比较。
     */
    fun relativeIso(iso: String?): String {
        if (iso.isNullOrBlank()) return "未知"
        val time = isoToLocalDateTime(iso) ?: return iso.take(10)
        return relative(LocalDateTime.now(), time)
    }

    fun isoDate(iso: String?): String {
        if (iso.isNullOrBlank()) return "未知"
        val time = isoToLocalDateTime(iso) ?: return iso.take(10)
        return time.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
    }

    /**
     * 收藏作者网格卡片用的短时间格式：`MM-dd HH:mm`（如 `12-24 18:35`）。
     * 解析失败或为空时返回 null（调用方不显示该行）。
     */
    fun shortDateTime(iso: String?): String? {
        if (iso.isNullOrBlank()) return null
        val time = isoToLocalDateTime(iso) ?: return null
        return time.format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
    }

    /**
     * ISO 时间 → 设备本地时间。
     *
     * 带 `Z` / `±hh:mm` 的绝对时间必须换算到设备时区（`atZoneSameInstant`），
     * 不能直接 `toLocalDateTime()` 丢掉偏移——否则 UTC+8 下会差 8 小时
     * （刚发现的通知显示成「8 小时前」，UTC-5 下甚至出现「即将」）。
     * 不带时区的字符串沿用 API 约定，视为本地时间。
     */
    private fun isoToLocalDateTime(iso: String): LocalDateTime? {
        runCatching { OffsetDateTime.parse(iso) }.getOrNull()?.let { offset ->
            return offset.atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime()
        }
        return runCatching { LocalDateTime.parse(iso) }.getOrNull()
    }

    fun bytes(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
        else -> "%.2f GB".format(bytes / 1024.0 / 1024.0 / 1024.0)
    }

    fun count(n: Int): String = when {
        n >= 10000 -> "%.1f 万".format(n / 10000.0)
        else -> n.toString()
    }
}
