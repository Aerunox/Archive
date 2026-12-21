package com.archive.app.util

import android.content.ClipboardManager
import android.content.Context

/**
 * 读取剪贴板首条文本（空/非文本/系统拒绝一律返回 null）。
 * 仅由用户主动点击「识别剪贴板链接」时调用，不在进页面时自动读，
 * 避免 Android 13+ 反复弹出系统的「已粘贴剪贴板内容」提示。
 */
fun readClipboardText(context: Context): String? = runCatching {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    val clip = clipboard?.takeIf { it.hasPrimaryClip() }?.primaryClip
    if (clip != null && clip.itemCount > 0) {
        clip.getItemAt(0).coerceToText(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    } else {
        null
    }
}.getOrNull()
