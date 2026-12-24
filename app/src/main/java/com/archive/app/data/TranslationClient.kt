package com.archive.app.data

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** 结构化译文：标题与正文 HTML，结构必须与原文一致。 */
data class PostTranslation(
    val title: String?,
    val html: String,
)

private const val TITLE_OPEN = "<<<TITLE"
private const val TITLE_CLOSE = "TITLE>>>"
private const val HTML_OPEN = "<<<HTML"
private const val HTML_CLOSE = "HTML>>>"

/**
 * 提示词里的占位说明。
 *
 * 用尖括号包起来是刻意为之：早先这里写的是「译文标题」「译文正文 HTML」这种**看起来像正文**
 * 的文字，小模型（实测 GLM-4-Flash）会把它当成译文照抄回来 —— 表现就是整篇帖子被替换成
 * 这两句示例。加括号 + 明确要求「替换掉」能显著降低误抄，解析层再有护栏兜底。
 */
private const val PLACEHOLDER_TITLE = "<译文标题>"
private const val PLACEHOLDER_HTML = "<译文正文 HTML>"

/**
 * 解析翻译回复。
 *
 * 契约是**哨兵分段**（`<<<TITLE` / `<<<HTML`），而不是 JSON —— 实测模型经常在 JSON 字符串里
 * 直接换行或漏转义引号，导致整个 JSON 非法（表现为译文区显示一整段原始 JSON）。
 * 哨兵之间的内容原样保留，正文里出现任何字符（引号、大括号、换行）都破坏不了解析。
 *
 * 解析按可靠性降级：
 * 1. 哨兵分段（当前契约）；
 * 2. JSON：正常解析 + 「字符串里带原始换行 / 漏转义」的正则修补（兼容模型自作主张输出 JSON）；
 * 3. 兜底：整段当正文（宁可标题不翻，也不要整篇翻不出来）。
 */
internal fun parsePostTranslation(raw: String, fallbackTitle: String): PostTranslation {
    val cleaned = stripCodeFence(raw)

    // 护栏：模型把格式里的占位说明当成译文照抄回来了。这时它没有产出任何译文，
    // 宁可抛出明确错误让用户重试 / 换模型，也不要悄悄把整篇帖子换成占位文字。
    if (cleaned.contains(PLACEHOLDER_TITLE) || cleaned.contains(PLACEHOLDER_HTML)) {
        error("模型把输出格式的占位说明当成了译文，请换用更强的模型或重试")
    }

    // 1) 哨兵分段：最稳的一条路。
    // 只要出现任一标记就按哨兵格式处理，避免缺一个标记时把 <<<TITLE… 之类的格式文字
    // 漏进最终正文。起止标记缺一半基本意味着输出被截断/不完整，直接报错让用户重试。
    val hasTitleOpen = TITLE_OPEN in cleaned
    val hasTitleClose = TITLE_CLOSE in cleaned
    val hasHtmlOpen = HTML_OPEN in cleaned
    val hasHtmlClose = HTML_CLOSE in cleaned
    if (hasTitleOpen || hasTitleClose || hasHtmlOpen || hasHtmlClose) {
        val titleIncomplete = hasTitleOpen != hasTitleClose
        val htmlIncomplete = hasHtmlOpen != hasHtmlClose
        if (titleIncomplete || htmlIncomplete) {
            error("模型输出格式不完整（缺少起止标记），可能被截断，请重试或调大「最大输出 token」")
        }
        val title = if (hasTitleOpen) {
            cleaned.substringAfter(TITLE_OPEN).substringBefore(TITLE_CLOSE).trim()
                .ifBlank { fallbackTitle }
        } else {
            fallbackTitle
        }
        if (hasHtmlOpen) {
            val html = cleaned.substringAfter(HTML_OPEN).substringBefore(HTML_CLOSE).trim()
            if (html.isEmpty()) error("模型返回的译文正文为空，请重试或换用更强的模型")
            return PostTranslation(title = title, html = html)
        }
        // 只有标题段没有 HTML 段：拆掉标题段，把剩余内容当正文（不把格式标记留在正文里）。
        val remaining = cleaned.substringBefore(TITLE_OPEN) + cleaned.substringAfter(TITLE_CLOSE)
        val html = remaining.trim()
        if (html.isEmpty()) error("模型只返回了标题，译文正文为空，请重试或调大「最大输出 token」")
        return PostTranslation(title = title, html = html)
    }

    // 2) JSON（正常 / 修补）
    val start = cleaned.indexOf('{')
    val end = cleaned.lastIndexOf('}')
    if (start >= 0 && end > start) {
        val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }
        val parsed = runCatching {
            lenientJson.parseToJsonElement(cleaned.substring(start, end + 1)).jsonObject
        }.getOrNull()
        val jsonHtml = parsed?.get("html")?.jsonPrimitive?.contentOrNull
        val jsonTitle = parsed?.get("title")?.jsonPrimitive?.contentOrNull
        if (!jsonHtml.isNullOrBlank()) {
            return PostTranslation(
                title = jsonTitle?.takeIf { it.isNotBlank() } ?: fallbackTitle,
                // 模型常在值的首尾多出换行，裁掉（正文内部的结构不受影响）
                html = jsonHtml.trim(),
            )
        }

        // 修补：模型在字符串里直接换行 / 漏转义引号 → JSON 非法。
        // 用正则把两个字段的值抠出来：值只匹配到未转义引号（贪婪 .* 会把
        // html 字段之后的其它 JSON 字段整个吞进译文）；title/html 顺序无关，
        // 各自在全文找第一个出现的位置。
        val htmlValue = Regex("\"html\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"", RegexOption.DOT_MATCHES_ALL)
            .find(cleaned)
            ?.groupValues?.get(1)
            ?.let(::unescapeJsonString)
            ?.trim()
        if (!htmlValue.isNullOrBlank()) {
            val repairedTitle = Regex("\"title\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"", RegexOption.DOT_MATCHES_ALL)
                .find(cleaned)
                ?.groupValues?.get(1)
                ?.let(::unescapeJsonString)
                ?.trim()
            return PostTranslation(
                title = repairedTitle?.takeIf { it.isNotBlank() } ?: fallbackTitle,
                html = htmlValue,
            )
        }
    }

    // 3) 兜底：整段当正文
    return PostTranslation(title = fallbackTitle, html = cleaned)
}

/**
 * 去掉模型偶尔加上的 Markdown 代码围栏（```json / ```JSON / ``` 等，大小写不敏感），
 * 有完整围栏时优先取围栏里的内容；还在流式输出里只有一个开头围栏时也把它剥掉。
 */
private fun stripCodeFence(raw: String): String {
    val trimmed = raw.trim()
    val fence = Regex("```[A-Za-z0-9_-]*\\s*").find(trimmed) ?: return trimmed
    // 围栏只可能在最外层：它必须出现在第一个哨兵/JSON 起始之前。
    // 否则那是译文正文里的代码块（HTML 的 <pre><code> 反引号），不能把整段裁掉。
    val firstSentinel = listOf(TITLE_OPEN, HTML_OPEN).map { trimmed.indexOf(it) }.filter { it >= 0 }.minOrNull()
    val firstJson = trimmed.indexOf('{').takeIf { it >= 0 }
    val boundary = listOfNotNull(firstSentinel, firstJson).minOrNull()
    if (boundary != null && fence.range.first > boundary) return trimmed
    if (boundary == null && fence.range.first != 0) return trimmed

    val contentStart = fence.range.last + 1
    val close = trimmed.lastIndexOf("```")
    if (close >= contentStart) return trimmed.substring(contentStart, close).trim()
    // 只有开头围栏（可能输出被截断）：剥掉围栏标记，内容留给后续校验报错。
    return trimmed.substring(contentStart).trim()
}

/**
 * 反转义模型输出里的 JSON 字符串转义。
 *
 * 逐字符扫描（不能用连续 replace：`\\n` 是字面量反斜杠 + n，顺序替换会把它误变成换行），
 * 覆盖 `\n`/`\r`/`\t`/`\b`/`\f`/`\"`/`\\`/`\/` 以及 `\uXXXX`（含代理对，两个转义各解一个
 * UTF-16 code unit 即可拼回正确字符），避免模型输出 `\u4f60` 这类转义时正文里残留字面量。
 */
private fun unescapeJsonString(value: String): String {
    val out = StringBuilder(value.length)
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (c != '\\' || i + 1 >= value.length) {
            out.append(c)
            i++
            continue
        }
        when (val escaped = value[i + 1]) {
            'u' -> {
                if (i + 6 <= value.length) {
                    val code = value.substring(i + 2, i + 6).toIntOrNull(16)
                    if (code != null) {
                        out.append(code.toChar())
                        i += 6
                        continue
                    }
                }
                // 不是合法 \uXXXX：原样保留反斜杠，后面按普通字符处理，避免吞字符。
                out.append(c)
                i++
            }
            'n' -> { out.append('\n'); i += 2 }
            'r' -> { out.append('\r'); i += 2 }
            't' -> { out.append('\t'); i += 2 }
            'b' -> { out.append('\b'); i += 2 }
            'f' -> { out.append('\u000C'); i += 2 }
            '"' -> { out.append('"'); i += 2 }
            '\\' -> { out.append('\\'); i += 2 }
            '/' -> { out.append('/'); i += 2 }
            // 模型漏转义反斜杠（如 Windows 路径）时，未知转义原样保留，不能把反斜杠吞掉。
            else -> { out.append(c); out.append(escaped); i += 2 }
        }
    }
    return out.toString()
}

/**
 * 帖子翻译：把内容交给用户自填的 AI 接口。
 *
 * 请求怎么拼、响应怎么解、鉴权用哪个头都交给 `AiProtocol` + [callAi]（按
 * [TranslationSettings.apiType] 选择），这里只负责：
 * 「正文 HTML → 同结构 HTML 译文」这层提示词契约与结果解析。
 */
@Singleton
class TranslationClient @Inject constructor() {

    /**
     * 帖子正文的**结构保真**翻译：输入标题 + 正文 HTML，输出同结构的标题 + HTML。
     *
     * 之所以传 HTML 而不是纯文本：帖子的段落、标题层级、列表符号、编号都存在标签里，
     * 一旦转成纯文本再翻，这些结构就丢了，回来也无法「原地替换」。
     */
    suspend fun translatePost(
        title: String,
        contentHtml: String,
        settings: TranslationSettings,
    ): Result<PostTranslation> = runCatching {
        require(settings.url.isNotBlank()) { "还没填接口地址" }
        require(settings.model.isNotBlank()) { "还没填模型名" }
        // 截断时自动把正文拆成更小的块分别翻译，再按原顺序拼回；正常长度一次完成。
        translateChunked(title, contentHtml, settings, depth = 0, attempts = intArrayOf(MAX_TRANSLATE_ATTEMPTS))
    }

    /** 发一次翻译请求并解析；输出被截断时抛 [AiOutputTruncatedException] 交给上层分块。 */
    private suspend fun translateRaw(
        title: String,
        contentHtml: String,
        settings: TranslationSettings,
    ): PostTranslation {
        val payload = buildJsonObject {
            put("title", title)
            put("html", contentHtml)
        }.toString()

        val reply = callAi(
            settings = settings,
            model = settings.model,
            system = settings.prompt + STRUCTURE_RULES,
            prompt = payload,
        )
        return parsePostTranslation(
            raw = reply.text ?: error("响应里没有可用的译文"),
            fallbackTitle = title,
        )
    }

    /**
     * 带截断兜底的分块翻译。
     *
     * 模型输出因上限被截断时，把当前这块 HTML 按顶层块切小后分别翻译，再拼回完整正文；
     * 每个子块仍可能被截断，因此递归切到够小为止。分块只发生在「已被截断」时，
     * 不改变正常长度帖子的请求次数。若结构不完整无法安全切分或切分次数超限，明确报错，
     * 绝不把半截译文当完整结果返回。
     */
    private suspend fun translateChunked(
        title: String,
        contentHtml: String,
        settings: TranslationSettings,
        depth: Int,
        attempts: IntArray,
    ): PostTranslation {
        if (attempts[0] <= 0) {
            error("长文翻译请求次数已达上限：请调大「最大输出 token」或降低思考等级后重试")
        }
        attempts[0] -= 1
        return try {
            translateRaw(title, contentHtml, settings)
        } catch (e: AiOutputTruncatedException) {
            if (depth >= MAX_CHUNK_DEPTH) {
                error("模型输出多次被截断，正文已无法继续安全分块：请调大「最大输出 token」或降低思考等级后重试")
            }
            val target = chunkTargetChars(contentHtml.length, settings)
            val pieces = splitHtmlForTranslation(contentHtml, target)
            if (pieces.size <= 1) {
                error(
                    "模型输出被截断，且当前正文无法安全分块：请调大「最大输出 token」或降低思考等级后重试" +
                        (contentHtml.takeIf { it.length <= 500 }?.let { "（内容：${it.take(80)}…）" } ?: ""),
                )
            }
            val results = pieces.map { piece ->
                translateChunked(title, piece, settings, depth + 1, attempts)
            }
            PostTranslation(
                title = results.first().title,
                // 块之间补一个换行：HTML 里块级元素之间的空白不影响渲染；若是在行内元素内部切分，
                // 也相当于保留一个词间空白，好过丢失。
                html = results.joinToString("\n") { it.html },
            )
        }
    }

    /** 按当前输出预算估算每块原文字符数：至少 [MIN_CHUNK_CHARS]，尽量一次给出不超过一半正文。 */
    private fun chunkTargetChars(htmlLength: Int, settings: TranslationSettings): Int {
        val budget = settings.resolveReasoningBudget()
        val outputRoom = (budget.maxTokens - budget.budgetTokens).coerceAtLeast(MIN_OUTPUT_TOKENS)
        val half = maxOf(1, htmlLength / 2)
        return maxOf(MIN_CHUNK_CHARS, minOf(half, outputRoom))
    }

    /**
     * 连通性测试结果：模型回复，以及两个「开关是否真被端点接受」的信号。
     *
     * - [reasoningChars] > 0：响应里带回了推理内容，说明深度思考确实生效；
     * - [searchSignal]：响应里出现检索相关字段。它只能作为**正向**证据 ——
     *   各家回传方式不同，没有这些字段不代表一定没检索。
     */
    data class ConnectionTestResult(
        val reply: String,
        val reasoningChars: Int,
        val searchSignal: Boolean,
        /** 本次实际带上的「推理与联网」开关（人类可读）。 */
        val applied: List<String>,
    )

    /**
     * 连通性测试：发一条最小请求，验证「地址 / Key / 模型 / **接口类型**」这条链路。
     *
     * 走的是与翻译**同一个** [callAi]，所以当前选择的接口类型、以及「推理与联网」里
     * 打开的开关都会真的生效：测试通过即说明它们被端点接受。
     */
    suspend fun testConnection(settings: TranslationSettings): Result<ConnectionTestResult> =
        runCatching {
            require(settings.url.isNotBlank()) { "还没填接口地址" }
            require(settings.model.isNotBlank()) { "还没填模型名" }

            val reply = callAi(
                settings = settings,
                model = settings.model,
                system = "你是连通性测试助手。收到任何内容都只回复：pong",
                prompt = "ping",
                // 开了深度思考时思考过程本身要占 token：上限给 16 会被吃光导致测试误报失败。
                // 深度思考下 [resolveReasoningBudget] 会保证预算与正文空间，这里给到合法下限。
                maxTokensCap = if (settings.deepThinking) MIN_THINKING_BUDGET + MIN_OUTPUT_TOKENS else 64,
            )
            ConnectionTestResult(
                reply = reply.text ?: "（没有文本内容）",
                reasoningChars = reply.reasoningChars,
                searchSignal = reply.searchSignal,
                applied = settings.appliedFeatureLabels(),
            )
        }

    private companion object {
        /** 分块最小原文长度：再小仍被截断说明是输出预算/模型问题，继续切只会徒增请求。 */
        const val MIN_CHUNK_CHARS = 200
        /** 最多递归切分 7 层（正文长到约 128 块仍不够就明确报错）。 */
        const val MAX_CHUNK_DEPTH = 7
        /** 一次翻译最多发 120 个分块请求，防止极端长文失控调用。 */
        const val MAX_TRANSLATE_ATTEMPTS = 120

        /**
         * 结构契约。要求与用户提示词一起下发；输出用哨兵分段而不是 JSON ——
         * 正文里出现任何字符都破坏不了解析（JSON 曾因模型在字符串里裸换行而整段失效）。
         */
        val STRUCTURE_RULES = """

            ——— 以下是必须严格遵守的硬性要求 ———
            1. 逐句对应、**原地替换**：译文与原文句子一一对应、位置对齐，不得增、删、改写句子，
               不得调整句子或段落的顺序。
            2. 完整保留原有格式：段落划分与空行、换行、缩进、标题层级（h1–h6）、列表符号与编号体系、
               标点符号、空格，一律与原样一致；不得合并或拆分段落。
            3. 只翻译人能读的文字：HTML 标签、属性名与属性值、URL、代码、占位符、表情符号原样保留，
               不得新增、删除或移动任何标签，也不得改动标签嵌套关系。
            4. 只输出译文，不要解释、不要概括、不要补充，也不要重复原文。
            5. 输出分两段，用标记分隔。下面只说明**格式**：请把尖括号里的说明替换成你的实际译文
               （尖括号连同这些说明文字都不要出现在输出里），两个标记本身原样照抄：
               <<<TITLE
               ${PLACEHOLDER_TITLE}
               TITLE>>>
               <<<HTML
               ${PLACEHOLDER_HTML}
               HTML>>>
               除这两段外不要输出任何其他文字、注释或代码块标记。
        """.trimIndent()
    }
}
