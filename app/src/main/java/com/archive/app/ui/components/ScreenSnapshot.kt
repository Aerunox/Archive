package com.archive.app.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window

/**
 * 上一界面的截图缓存。
 *
 * 下载中心是独立路由：进入后上一页（「我」）已从组合树移除，手动跟手右滑返回时
 * 底下只剩窗口底色。进入下载中心前先截一张窗口快照，跟手滑动时把它铺在当前页
 * 下方，左侧就能看到真实的上一界面。
 */
object ScreenSnapshot {
    var current: Bitmap? = null
}

/** 从（可能被包装的）Context 取宿主 Activity。 */
tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

/** 用 PixelCopy 抓取窗口当前画面（回调在主线程）。 */
fun captureWindowSnapshot(window: Window?, onDone: (Bitmap?) -> Unit) {
    if (window == null) {
        onDone(null)
        return
    }
    val decor = window.decorView
    val w = decor.width
    val h = decor.height
    if (w <= 0 || h <= 0) {
        onDone(null)
        return
    }
    val bmp = try {
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    } catch (_: Throwable) {
        onDone(null)
        return
    }
    try {
        PixelCopy.request(
            window,
            bmp,
            { result ->
                if (result == PixelCopy.SUCCESS) {
                    onDone(bmp)
                } else {
                    runCatching { bmp.recycle() }
                    onDone(null)
                }
            },
            Handler(Looper.getMainLooper()),
        )
    } catch (_: Throwable) {
        runCatching { bmp.recycle() }
        onDone(null)
    }
}

/** 截下当前界面后立刻执行跳转（截图失败也照常跳转）。 */
fun Context.captureThenNavigate(navigate: () -> Unit) {
    captureWindowSnapshot(findHostActivity()?.window) { bmp ->
        if (bmp != null) ScreenSnapshot.current = bmp
        navigate()
    }
}
