package com.archive.app

import com.archive.app.data.TranslationSettings
import com.archive.app.data.MIN_OUTPUT_TOKENS
import com.archive.app.data.MIN_THINKING_BUDGET
import com.archive.app.data.advancedParams
import com.archive.app.data.appliedFeatureLabels
import com.archive.app.data.resolveReasoningBudget
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「推理与联网」开关 → 请求体字段的回归测试。
 *
 * 钉住两条约定：
 * 1. **开关全关时必须一个字段都不带**（空对象）—— 部分端点会直接拒绝不认识的参数（400），
 *    默认配置必须能在任意端点上跑通。若哪天被改成「总是下发 false」，所有没开这些功能的
 *    用户都会开始报错；
 * 2. 开着哪个开关，就必须带上对应字段 —— 连通性测试走的是同一段拼装代码，
 *    所以「测试通过」才等于「这些字段被端点接受」。
 */
class AiRequestParamsTest {

    private fun params(
        deepThinking: Boolean = false,
        thinkingLevel: Int = 1,
        webSearch: Boolean = false,
    ) = TranslationSettings(
        deepThinking = deepThinking,
        thinkingLevel = thinkingLevel,
        webSearch = webSearch,
    ).advancedParams()

    private fun TranslationSettings.labels() = appliedFeatureLabels()

    @Test
    fun `all switches off sends nothing`() {
        assertTrue("关闭时不应带任何字段", params().isEmpty())
        assertTrue("关闭时也不该有「已带」说明", TranslationSettings().labels().isEmpty())
    }

    @Test
    fun `deep thinking adds fields for both vendors`() {
        val p = params(deepThinking = true, thinkingLevel = 2)

        assertEquals(true, p["enable_thinking"]!!.jsonPrimitive.boolean)
        assertEquals("enabled", p["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("high", p["reasoning_effort"]!!.jsonPrimitive.content)
        assertEquals(16384, p["thinking_budget"]!!.jsonPrimitive.int)
        assertNull("没开联网就不该带检索字段", p["enable_search"])
    }

    @Test
    fun `thinking level maps to effort and budget`() {
        val low = params(deepThinking = true, thinkingLevel = 0)
        val middle = params(deepThinking = true, thinkingLevel = 1)

        assertEquals("low", low["reasoning_effort"]!!.jsonPrimitive.content)
        assertEquals(1024, low["thinking_budget"]!!.jsonPrimitive.int)
        assertEquals("medium", middle["reasoning_effort"]!!.jsonPrimitive.content)
        assertEquals(4096, middle["thinking_budget"]!!.jsonPrimitive.int)
    }

    @Test
    fun `web search adds search flag and builtin tool`() {
        val p = params(webSearch = true)

        assertEquals(true, p["enable_search"]!!.jsonPrimitive.boolean)
        val tool = p["tools"]!!.jsonArray.first().jsonObject
        assertEquals("web_search", tool["type"]!!.jsonPrimitive.content)
        assertEquals(true, tool["web_search"]!!.jsonObject["enable"]!!.jsonPrimitive.boolean)
        assertNull("没开思考就不该带思考字段", p["enable_thinking"])
    }

    /** 两个开关同时打开时互不干扰：一次请求里两类字段都在。 */
    @Test
    fun `both switches can be on together`() {
        val p = params(deepThinking = true, webSearch = true)

        assertEquals(true, p["enable_thinking"]!!.jsonPrimitive.boolean)
        assertEquals(true, p["enable_search"]!!.jsonPrimitive.boolean)
    }

    /** 测试结果里要能说明「本次带了哪些开关」，等级名要与用户看到的一致。 */
    @Test
    fun `labels describe enabled switches`() {
        assertEquals(
            listOf("深度思考·高（更深入）", "联网搜索"),
            TranslationSettings(deepThinking = true, thinkingLevel = 2, webSearch = true).labels(),
        )
    }

    /** 开关关闭时 max_tokens 原样保留，预算为 0。 */
    @Test
    fun `reasoning budget disabled keeps max tokens untouched`() {
        val r = TranslationSettings(maxTokens = 1200).resolveReasoningBudget()

        assertEquals(1200, r.maxTokens)
        assertEquals(0, r.budgetTokens)
    }

    /**
     * 回归：默认 max_tokens=1200 时开启深度思考，旧实现直接下发 budget_tokens=4096，
     * max_tokens 小于思考预算，Anthropic 会拒绝、其他端点也容易只剩空回复。
     * 修复后必须保证 max_tokens > budget_tokens 且正文至少留出 MIN_OUTPUT_TOKENS。
     */
    @Test
    fun `reasoning budget always leaves room for output`() {
        val levels = listOf(0, 1, 2)
        for (level in levels) {
            for (maxTokens in listOf(1200, 8000, 20000)) {
                val r = TranslationSettings(
                    deepThinking = true,
                    thinkingLevel = level,
                    maxTokens = maxTokens,
                ).resolveReasoningBudget()

                assertTrue("max_tokens 必须大于思考预算", r.maxTokens > r.budgetTokens)
                assertTrue(
                    "正文至少要留出 $MIN_OUTPUT_TOKENS token（level=$level, maxTokens=$maxTokens）",
                    r.maxTokens - r.budgetTokens >= MIN_OUTPUT_TOKENS,
                )
                assertTrue("预算不能低于 Anthropic 下限 1024", r.budgetTokens >= MIN_THINKING_BUDGET)
            }
        }
    }

    /** 用户给的 max_tokens 足够大时，完整保留思考等级对应的预算。 */
    @Test
    fun `large max tokens keeps configured thinking budget`() {
        val r = TranslationSettings(
            deepThinking = true,
            thinkingLevel = 2,
            maxTokens = 20000,
        ).resolveReasoningBudget()

        assertEquals(16384, r.budgetTokens)
        assertEquals(20000, r.maxTokens)
    }

    /** 默认配置开启思考时，拒绝把预算压到 1024 以下，并为正文留出空间。 */
    @Test
    fun `default max tokens is raised for thinking`() {
        val r = TranslationSettings(deepThinking = true).resolveReasoningBudget()

        assertTrue(r.maxTokens >= MIN_THINKING_BUDGET + MIN_OUTPUT_TOKENS)
        assertEquals(1024, r.budgetTokens)
        assertTrue(r.maxTokens > r.budgetTokens)
    }
}
