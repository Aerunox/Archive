package com.archive.app.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * 一次 AI 请求的公共出口：按接口类型拼请求（[buildRequest]）→ 发送 → 解响应（[parseReply]）。
 *
 * 翻译与图片理解共用它，所以「接口类型」在两边同时生效，不会出现一边支持一边不支持。
 * 用独立的 OkHttpClient：目标端点通常是第三方，不能带站点的 UA / Cloudflare 拦截器。
 */
private val aiHttpClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS)
    // 大模型整篇翻译、带图问答都比较慢，读超时给足
    .readTimeout(180, TimeUnit.SECONDS)
    .build()

private val aiJson = Json { ignoreUnknownKeys = true }

/** 模型输出达到 max_tokens / 输出上限被截断：半截内容不能当完整结果返回。 */
class AiOutputTruncatedException(message: String) : IllegalStateException(message)

/**
 * 可取消的异步请求：协程取消时同时 cancel 掉 OkHttp Call，
 * 避免用户关闭面板/离开页面后连接还在后台跑到读超时并继续计费。
 */
internal suspend fun OkHttpClient.await(request: Request): Response =
    suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) continuation.resume(response) else response.close()
            }
        })
    }

suspend fun callAi(
    settings: TranslationSettings,
    /** 本次要用的模型：翻译用文字模型，图片理解用视觉模型。 */
    model: String,
    system: String,
    prompt: String,
    history: List<AiMessage> = emptyList(),
    imageDataUrl: String? = null,
    /**
     * 测试用：把 max_tokens 压到该上限以内以控制成本。
     * 注意开了深度思考时思考预算会占输出上限，[resolveReasoningBudget] 会保证
     * max_tokens 始终大于思考预算并留出正文空间（必要时抬高到合法下限）。
     */
    maxTokensCap: Int? = null,
): AiReply = withContext(Dispatchers.IO) {
    val capped = maxTokensCap?.let {
        settings.copy(maxTokens = settings.maxTokens.coerceAtMost(it))
    } ?: settings
    // 把 max_tokens 与思考预算收敛成合法组合后再拼请求，四种协议行为一致。
    val effective = capped.copy(
        maxTokens = capped.resolveReasoningBudget().maxTokens,
    )

    val built = effective.apiType.buildRequest(
        settings = effective,
        model = model,
        system = system,
        history = history,
        prompt = prompt,
        imageDataUrl = imageDataUrl,
    )

    val builder = Request.Builder()
        .url(built.url)
        .header("Content-Type", "application/json")
    built.headers.forEach { (name, value) -> builder.header(name, value) }

    aiHttpClient
        .await(builder.post(built.body.toRequestBody("application/json".toMediaType())).build())
        .use { response ->
            val raw = response.body.string()
            if (!response.isSuccessful) {
                // 带上接口类型与模型名：换过类型/模型后，这句话本身就是排查结论
                error(
                    "接口返回 ${response.code} · ${effective.apiType.label} · $model：" +
                        raw.take(200),
                )
            }
            // 200 + 非 JSON（反代错误页、Cloudflare 挑战页）也要给出可读报错，
            // 不能让 kotlinx 的裸 IllegalArgumentException 直接透给用户
            val element = runCatching { aiJson.parseToJsonElement(raw) }.getOrElse {
                error("响应不是 JSON · ${effective.apiType.label} · $model：" + raw.take(200))
            }
            val reply = effective.apiType.parseReply(element.jsonObject)
            if (reply.truncated) {
                // 半截译文/半截回答不能当成功结果返回；翻译层会捕获它自动分块重试。
                throw AiOutputTruncatedException(
                    "模型输出达到上限被截断 · ${effective.apiType.label} · $model" +
                        (reply.finishReason?.let { "（$it）" } ?: "") +
                        "：请调大「最大输出 token」，或降低思考等级/关闭深度思考后重试",
                )
            }
            reply
        }
}
