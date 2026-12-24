package com.archive.app

import com.archive.app.data.ApiType
import com.archive.app.data.TranslationSettings
import com.archive.app.data.buildRequest
import com.archive.app.data.parseReply
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 接口类型（`ApiType`）的回归测试：请求体关键字段、鉴权头、URL 里的 `{model}` 替换，以及响应解析。
 *
 * 这些形状写错的表现是「整条链路不可用」，而且往往只有报错信息、看不出哪里错，
 * 所以四种类型各钉一组；解析再各钉一组，避免「能用但读不出内容」。
 */
class AiProtocolTest {

    private fun settings(type: ApiType, url: String = "https://example.com/v1/x") = TranslationSettings(
        url = url,
        apiKey = "sk-test",
        model = "test-model",
        apiType = type,
    )

    private fun build(
        type: ApiType,
        url: String = "https://example.com/v1/x",
        image: String? = null,
        history: List<com.archive.app.data.AiMessage> = emptyList(),
    ): Pair<Map<String, String>, JsonObject> {
        val s = settings(type, url)
        val built = s.apiType.buildRequest(
            settings = s,
            model = "test-model",
            system = "SYS",
            history = history,
            prompt = "PROMPT",
            imageDataUrl = image,
        )
        return built.headers to Json.parseToJsonElement(built.body).jsonObject
    }

    // ── 请求拼装 ──

    @Test
    fun `chat completion uses messages with bearer auth`() {
        val (headers, body) = build(ApiType.CHAT_COMPLETION)

        assertEquals("Bearer sk-test", headers["Authorization"])
        val messages = body["messages"]!!.jsonArray
        assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("SYS", messages[0].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("user", messages[1].jsonObject["role"]!!.jsonPrimitive.content)
        // 纯文本时不发 content 数组，兼容性最好
        assertEquals("PROMPT", messages[1].jsonObject["content"]!!.jsonPrimitive.content)
        assertNotNull(body["max_tokens"])
    }

    @Test
    fun `chat completion carries image as image_url part`() {
        val (_, body) = build(ApiType.CHAT_COMPLETION, image = "data:image/jpeg;base64,QUJD")

        val content = body["messages"]!!.jsonArray.last().jsonObject["content"]!!.jsonArray
        assertEquals("text", content[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("image_url", content[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(
            "data:image/jpeg;base64,QUJD",
            content[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `responses uses instructions and input`() {
        val (headers, body) = build(ApiType.RESPONSES)

        assertEquals("Bearer sk-test", headers["Authorization"])
        assertEquals("SYS", body["instructions"]!!.jsonPrimitive.content)
        val input = body["input"]!!.jsonArray
        val part = input.last().jsonObject["content"]!!.jsonArray.first().jsonObject
        assertEquals("input_text", part["type"]!!.jsonPrimitive.content)
        assertEquals("PROMPT", part["text"]!!.jsonPrimitive.content)
        assertNotNull(body["max_output_tokens"])
        assertNull("Responses 没有 messages", body["messages"])
    }

    @Test
    fun `anthropic uses x-api-key and base64 source`() {
        val (headers, body) = build(ApiType.ANTHROPIC, image = "data:image/jpeg;base64,QUJD")

        assertEquals("sk-test", headers["x-api-key"])
        assertEquals("2023-06-01", headers["anthropic-version"])
        assertNull(headers["Authorization"])
        assertEquals("SYS", body["system"]!!.jsonPrimitive.content)
        // Anthropic 规定 temperature 与 top_p 互斥，同时传必 400；只允许带 temperature
        assertNotNull(body["temperature"])
        assertNull("top_p 不能与 temperature 同时出现", body["top_p"])
        val source = body["messages"]!!.jsonArray.last().jsonObject["content"]!!.jsonArray
            .last().jsonObject["source"]!!.jsonObject
        assertEquals("base64", source["type"]!!.jsonPrimitive.content)
        assertEquals("image/jpeg", source["media_type"]!!.jsonPrimitive.content)
        assertEquals("QUJD", source["data"]!!.jsonPrimitive.content)
    }

    @Test
    fun `gemini substitutes model into url and uses inline_data`() {
        val url = "https://example.com/v1beta/models/{model}:generateContent"
        val s = settings(ApiType.GEMINI, url)
        val built = s.apiType.buildRequest(
            settings = s,
            model = "gemini-2.0-flash",
            system = "SYS",
            history = emptyList(),
            prompt = "PROMPT",
            imageDataUrl = "data:image/jpeg;base64,QUJD",
        )

        assertEquals("https://example.com/v1beta/models/gemini-2.0-flash:generateContent", built.url)
        assertEquals("sk-test", built.headers["x-goog-api-key"])
        val body = Json.parseToJsonElement(built.body).jsonObject
        val parts = body["contents"]!!.jsonArray.last().jsonObject["parts"]!!.jsonArray
        assertEquals("PROMPT", parts[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(
            "QUJD",
            parts[1].jsonObject["inline_data"]!!.jsonObject["data"]!!.jsonPrimitive.content,
        )
        assertNotNull(body["generationConfig"]!!.jsonObject["maxOutputTokens"])
    }

    @Test
    fun `history is replayed per protocol`() {
        val history = listOf(
            com.archive.app.data.AiMessage(fromUser = true, text = "Q1"),
            com.archive.app.data.AiMessage(fromUser = false, text = "A1"),
        )

        val chat = build(ApiType.CHAT_COMPLETION, history = history).second["messages"]!!.jsonArray
        assertEquals("Q1", chat[1].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("A1", chat[2].jsonObject["content"]!!.jsonPrimitive.content)

        val gemini = build(ApiType.GEMINI, history = history).second["contents"]!!.jsonArray
        assertEquals("user", gemini[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("model", gemini[1].jsonObject["role"]!!.jsonPrimitive.content)
    }

    // ── 响应解析 ──

    private fun replyOf(type: ApiType, json: String) =
        type.parseReply(Json.parseToJsonElement(json).jsonObject)

    @Test
    fun `parses chat completion reply with reasoning and search signals`() {
        val reply = replyOf(
            ApiType.CHAT_COMPLETION,
            """
                {"choices":[{"message":{"role":"assistant","content":"pong",
                 "reasoning_content":"想了一下"}}],"search_info":{"count":2}}
            """.trimIndent(),
        )

        assertEquals("pong", reply.text)
        assertEquals(4, reply.reasoningChars)
        assertEquals(true, reply.searchSignal)
    }

    @Test
    fun `parses responses reply from output array`() {
        val reply = replyOf(
            ApiType.RESPONSES,
            """
                {"output":[
                  {"type":"reasoning","summary":[{"type":"summary_text","text":"想一想"}]},
                  {"type":"message","content":[{"type":"output_text","text":"pong"}]},
                  {"type":"web_search_call","id":"ws_1"}]}
            """.trimIndent(),
        )

        assertEquals("pong", reply.text)
        assertEquals(3, reply.reasoningChars)
        assertEquals(true, reply.searchSignal)
    }

    @Test
    fun `parses anthropic reply with thinking block`() {
        val reply = replyOf(
            ApiType.ANTHROPIC,
            """
                {"content":[
                  {"type":"thinking","thinking":"想了两下"},
                  {"type":"text","text":"pong"}]}
            """.trimIndent(),
        )

        assertEquals("pong", reply.text)
        assertEquals(4, reply.reasoningChars)
    }

    @Test
    fun `parses gemini reply skipping thought parts`() {
        val reply = replyOf(
            ApiType.GEMINI,
            """
                {"candidates":[{"content":{"parts":[
                   {"text":"内部思考","thought":true},
                   {"text":"pong"}]},"groundingMetadata":{"webSearchQueries":["x"]}}]}
            """.trimIndent(),
        )

        assertEquals("pong", reply.text)
        assertEquals(4, reply.reasoningChars)
        assertEquals(true, reply.searchSignal)
    }

    /** 没有正文时返回 null，由调用方决定报什么错（而不是抛在这里）。 */
    @Test
    fun `missing text yields null instead of throwing`() {
        assertNull(replyOf(ApiType.CHAT_COMPLETION, """{"choices":[{"message":{"content":""}}]}""").text)
        assertNull(replyOf(ApiType.ANTHROPIC, """{"content":[]}""").text)
    }

    // ── 输出截断识别 ──

    private fun thinkingSettings(type: ApiType, maxTokens: Int = 1200) = TranslationSettings(
        url = if (type == ApiType.GEMINI) {
            "https://example.com/v1beta/models/{model}:generateContent"
        } else {
            "https://example.com/v1/x"
        },
        apiKey = "sk-test",
        model = "test-model",
        apiType = type,
        deepThinking = true,
        maxTokens = maxTokens,
    )

    private fun deepBody(type: ApiType, maxTokens: Int = 1200): JsonObject {
        val s = thinkingSettings(type, maxTokens)
        return Json.parseToJsonElement(
            type.buildRequest(
                settings = s,
                model = "test-model",
                system = "SYS",
                history = emptyList(),
                prompt = "PROMPT",
            ).body,
        ).jsonObject
    }

    /**
     * 回归：默认 max_tokens=1200 开深度思考时，旧实现发出 budget_tokens=4096，
     * max_tokens 反而小于思考预算。四种协议都必须给出 max_tokens > 思考预算。
     */
    @Test
    fun `all protocols keep max tokens above thinking budget`() {
        val chat = deepBody(ApiType.CHAT_COMPLETION)
        assertTrue(chat["max_tokens"]!!.jsonPrimitive.int > chat["thinking_budget"]!!.jsonPrimitive.int)

        val anthropic = deepBody(ApiType.ANTHROPIC)
        val thinking = anthropic["thinking"]!!.jsonObject
        assertTrue(anthropic["max_tokens"]!!.jsonPrimitive.int > thinking["budget_tokens"]!!.jsonPrimitive.int)
        assertTrue(thinking["budget_tokens"]!!.jsonPrimitive.int >= 1024)

        val gemini = deepBody(ApiType.GEMINI)
        val gen = gemini["generationConfig"]!!.jsonObject
        assertTrue(
            gen["maxOutputTokens"]!!.jsonPrimitive.int >
                gen["thinkingConfig"]!!.jsonObject["thinkingBudget"]!!.jsonPrimitive.int,
        )

        val responses = deepBody(ApiType.RESPONSES)
        assertTrue(responses["max_output_tokens"]!!.jsonPrimitive.int > 0)
        assertEquals("medium", responses["reasoning"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
    }

    @Test
    fun `finish reasons mark truncated replies per protocol`() {
        val chat = replyOf(
            ApiType.CHAT_COMPLETION,
            """{"choices":[{"finish_reason":"length","message":{"content":"半截"}}]}""",
        )
        assertTrue(chat.truncated)
        assertEquals("length", chat.finishReason)

        val responses = replyOf(
            ApiType.RESPONSES,
            """{"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"},"output":[]}""",
        )
        assertTrue(responses.truncated)

        val anthropic = replyOf(
            ApiType.ANTHROPIC,
            """{"stop_reason":"max_tokens","content":[{"type":"text","text":"半截"}]}""",
        )
        assertTrue(anthropic.truncated)
        assertEquals("max_tokens", anthropic.finishReason)

        val gemini = replyOf(
            ApiType.GEMINI,
            """{"candidates":[{"finishReason":"MAX_TOKENS","content":{"parts":[{"text":"半截"}]}}]}""",
        )
        assertTrue(gemini.truncated)
        assertEquals("MAX_TOKENS", gemini.finishReason)
    }

    @Test
    fun `normal stop is not treated as truncated`() {
        assertTrue(
            !replyOf(
                ApiType.CHAT_COMPLETION,
                """{"choices":[{"finish_reason":"stop","message":{"content":"pong"}}]}""",
            ).truncated,
        )
        assertTrue(
            !replyOf(
                ApiType.RESPONSES,
                """{"status":"completed","output":[]}""",
            ).truncated,
        )
        assertTrue(
            !replyOf(
                ApiType.ANTHROPIC,
                """{"stop_reason":"end_turn","content":[{"type":"text","text":"pong"}]}""",
            ).truncated,
        )
        assertTrue(
            !replyOf(
                ApiType.GEMINI,
                """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"pong"}]}}]}""",
            ).truncated,
        )
    }

    @Test
    fun `gemini url encodes unsafe model characters but keeps slash`() {
        val s = settings(ApiType.GEMINI, "https://example.com/v1beta/models/{model}:generateContent")
        val built = s.apiType.buildRequest(
            settings = s,
            model = "openai/gpt 4o",
            system = "SYS",
            history = emptyList(),
            prompt = "PROMPT",
        )

        assertEquals(
            "https://example.com/v1beta/models/openai/gpt%204o:generateContent",
            built.url,
        )
    }
}
