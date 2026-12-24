package com.archive.core.api

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Cloudflare 403 兜底拦截器（ARCH-009 / BACKEND-001）。
 *
 * 遇到 403 时阻塞等待过盾并重试一次。
 * - 403 → 强制刷新 cf_clearance（过盾 5-15s，最坏 30s 超时）
 * - 过盾成功 → 重建请求重试一次（重试会重新经过 ClearanceInterceptor 注入新凭据）
 * - 过盾失败/超时 → 返回 403 占位响应（不抛异常，上层按加载失败处理）
 *
 * 直接在 OkHttp 拦截线程上 `runBlocking { ensureClearance(forceRefresh = true) }`：
 * 并发 403 会同时进入 [CloudflareManager] 的 `inFlight` 单飞，全部 await 同一次 WebView
 * 挑战、共享同一结果（只起一个 WebView）。**不要**再把这次等待放进单线程 executor：
 * 那样后来的 403 要等前一次挑战完成才进入 ensureClearance，此时 inFlight 已清空，
 * 每个并发 403 都会各自再起一次 WebView 过盾（串行重复挑战，首屏被拖住数十秒）。
 */
object ClearanceRetryInterceptor {

    // 过盾最大等待时间（略大于挑战超时，避免竞态）
    private const val CLEARANCE_WAIT_TIMEOUT_MS = ApiConstants.CHALLENGE_TIMEOUT_MS + 5_000L

    fun intercept(): Interceptor = Interceptor { chain ->
        val request = chain.request()
        val response = chain.proceed(request)

        if (response.code != 403) {
            return@Interceptor response
        }

        // 先关闭原始 403 响应释放连接，再尝试强制刷新过盾
        response.close()

        // 直接在当前拦截线程阻塞等待：CloudflareManager 以 inFlight 单飞共享同一次挑战，
        // 并发 403 都会 await 同一个 CompletableDeferred（见类注释：不能用串行 executor，
        // 否则"等待"被串行化后 inFlight 已清空，每个 403 都会重复起 WebView）。
        // 超时仍用 CLEARANCE_WAIT_TIMEOUT_MS 兜底（ensureClearance 内部另有 30s 挑战超时）。
        val success = try {
            runBlocking {
                withTimeoutOrNull(CLEARANCE_WAIT_TIMEOUT_MS) {
                    CloudflareManager.ensureClearance(forceRefresh = true)
                } ?: false
            }
        } catch (e: Exception) {
            // 过盾异常/超时一律按失败处理（返回 403 占位响应），不向上抛。
            false
        }

        if (success) {
            // 重建请求；重试会重新经过 ClearanceInterceptor，自动注入新的 cf_clearance
            val rebuiltRequest = request.newBuilder().build()
            chain.proceed(rebuiltRequest)
        } else {
            // 过盾失败/超时，返回 403 占位响应（而非抛异常），
            // 让 Coil/Retrofit 能正常将其作为加载失败处理。
            // 响应体每次新建：单例 ResponseBody 只能被消费一次，第二次读取
            // 得到空/已关闭的 body，下游解析报诡异异常。
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(403)
                .message("Cloudflare clearance failed")
                .body(ByteArray(0).toResponseBody("text/plain".toMediaType()))
                .build()
        }
    }
}
