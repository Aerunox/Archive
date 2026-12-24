package com.archive.core.api

import okhttp3.Interceptor

/**
 * 会话注入拦截器（ARCH-009：SessionInterceptor 职责）。
 *
 * 为认证 API 请求附加 `session=<cookie>`，与 Cloudflare 注入的 cf_clearance
 * 等 Cookie 头合并，避免出现重复的 Cookie 头或重复的 session 段。
 */
object SessionInterceptor {

    /**
     * 把各种形态的会话输入规范化为**裸** session 值（不含 `session=` 名、不含其它 cookie）：
     * - `"xxx"`（原生登录 / 手动粘贴裸值）→ `"xxx"`；
     * - `"session=xxx"`（WebView 回传的整段 cookie 段）→ `"xxx"`；
     * - `"session=xxx; cf_clearance=...; __cf_bm=..."`（整段 Cookie 头）→ `"xxx"`。
     *
     * [com.archive.core.store.SessionManager.saveSession] 与 [forCookie] 都先走这里，
     * 保证无论调用方传哪种形态，最终 Cookie 头里都只有一段 `session=<裸值>`。
     * （此前 WebView 自动登录会把 `session=xxx` 原样存进 SessionManager，这里再拼一次
     * `session=` 就变成 `session=session=xxx`，服务端判为无效会话 → 401 → 清会话。）
     *
     * 整段 Cookie 头里没有 `session=` 段（多段 cookie）时返回空串——视为没有会话凭据，
     * 不把其它 cookie 当值（单段且无 `session=` 时仍按裸值处理，兼容含 `=` 的裸值）。
     */
    fun normalizeSessionValue(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val segments = trimmed.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        val sessionSegment = segments.firstOrNull { it.startsWith("session=", ignoreCase = true) }
        if (sessionSegment != null) {
            return sessionSegment.substringAfter('=').trim()
        }
        // 没有 session= 段：多段（整段 Cookie 头但不含会话）→ 视为无会话；单段按裸值处理。
        return if (segments.size > 1) "" else trimmed
    }

    fun forCookie(sessionCookie: String): Interceptor = Interceptor { chain ->
        val original = chain.request()
        val existing = original.header("Cookie") ?: ""
        // 解析现有 Cookie，移除已有的 session= 段，防止重复（服务端取值行为未定义）
        val cleanedExisting = existing.split(";")
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("session=", ignoreCase = true) }
            .joinToString("; ")
        // 兼容直接传 "session=xxx" / 整段 Cookie 头的调用方：先规范化为裸值，避免双前缀。
        val sessionValue = normalizeSessionValue(sessionCookie)
        val merged = when {
            sessionValue.isEmpty() -> cleanedExisting
            cleanedExisting.isEmpty() -> "session=$sessionValue"
            else -> "$cleanedExisting; session=$sessionValue"
        }
        val request = original.newBuilder().apply {
            if (merged.isEmpty()) removeHeader("Cookie") else header("Cookie", merged)
        }.build()
        chain.proceed(request)
    }
}
