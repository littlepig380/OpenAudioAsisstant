package com.openaudio.assistant.providers

import com.openaudio.assistant.core.AppLog as Log
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.core.ToolRegistry
import org.json.JSONArray
import org.json.JSONObject

/** JSONArray/List → 新 JSONArray（逐项复制：org.json 的 JSONArray(JSONArray) 构造不存在，
 *  会抛 Not a primitive array，历史坑；两个实现共用） */
private fun copyInto(src: Any): JSONArray {
    val out = JSONArray()
    when (src) {
        is JSONArray -> for (i in 0 until src.length()) out.put(src.opt(i))
        is List<*> -> src.forEach { out.put(it) }
    }
    return out
}

/** LLM 统一接口：两个实现按 llm.provider 配置路由（见 [createLlm]）。 */
interface Llm {
    /** 普通对话（不带联网搜索） */
    suspend fun chat(messages: List<JSONObject>): String

    /** 带联网搜索的对话：由实现自行决定搜索方式（方舟=服务端内置工具；OpenAI 兼容=function calling 两段式） */
    suspend fun chatWithSearch(messages: List<JSONObject>): String
}

/** 从单轮对话中提取值得长期记住的用户信息（两个引擎通用，走无搜索的 chat）。 */
suspend fun Llm.extractMemories(userText: String, assistantText: String): List<String> {
    val prompt = """
        从下面这轮对话中，提取值得长期记住的、关于用户本人的稳定信息
        （如姓名、家庭关系、偏好、习惯、重要事实/计划）。忽略寒暄与一次性内容。
        只输出一个 JSON 字符串数组，如 ["用户喜欢喝绿茶","用户女儿叫朵朵"]；
        若没有值得记住的信息，输出 []。不要输出任何其他文字。

        对话：
        用户：${userText.take(800)}
        助手：${assistantText.take(800)}
    """.trimIndent()

    val resp = chat(listOf(JSONObject().put("role", "user").put("content", prompt)))
    val cleaned = resp
        .replace("```json", "").replace("```", "")
        .trim()
    if (!cleaned.startsWith("[")) return emptyList()
    return try {
        val arr = JSONArray(cleaned)
        (0 until arr.length()).mapNotNull { i ->
            arr.optString(i).takeIf { it.isNotBlank() }
        }
    } catch (e: Exception) {
        emptyList()
    }
}

/** 按配置返回当前 LLM 实现。 */
fun createLlm(): Llm {
    val profile = Config.activeLlmProfile()
    return if (profile.provider == Config.LLM_ARK) ArkResponsesLlm(profile)
    else OpenAiCompatLlm(profile)
}

/**
 * 大模型 Provider：OpenAI 兼容协议（/chat/completions）。
 * DeepSeek、Kimi、GLM、硅基流动等均兼容，只需配置 Base URL / Key / 模型名。
 *
 * 联网搜索：支持 function calling 的模型，
 * 当搜索已配置时，模型可自主决定是否调用 web_search 工具，搜索结果回填后生成最终答案。
 */
class OpenAiCompatLlm(private val profile: Config.LlmProfile = Config.activeLlmProfile()) : Llm {

    private fun base(): String =
        profile.baseUrl.trimEnd('/')

    private fun key(): String = profile.key

    private fun model(): String = profile.model

    /** 发送 chat/completions 请求，返回响应 JSON */
    private suspend fun postChat(body: JSONObject): JSONObject {
        if (profile.reasoningEffort in setOf("none", "minimal", "low", "medium", "high", "xhigh")) {
            body.put("reasoning_effort", profile.reasoningEffort)
            // 推理模型使用 max_completion_tokens，预算同时包含推理和最终回答。
            body.remove("temperature")
            body.remove("max_tokens")
            body.put("max_completion_tokens", 8192)
        }
        val resp = Http.postJson(
            "${base()}/chat/completions",
            mapOf(
                "Authorization" to "Bearer ${key()}",
                "Content-Type" to "application/json"
            ),
            body
        )
        return JSONObject(resp)
    }

    /**
     * @param messages OpenAI messages 数组（system/user/assistant）
     * @return 回复文本
     */
    override suspend fun chat(messages: List<JSONObject>): String {
        if (key().isBlank()) throw HttpException(0, "LLM 未配置 API Key")
        val body = JSONObject().apply {
            put("model", model())
            put("messages", copyInto(messages))
            put("temperature", 0.7)
            put("max_tokens", 1024)
            put("stream", false)
        }
        val json = postChat(body)
        return json.getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .optString("content", "")
            .trim()
    }

    /**
     * 带联网搜索的对话：模型通过 function calling 自主决定调用工具。
     * 工具集：本地专用 API 工具（ToolRegistry：天气/空气质量/生活指数/日出日落/汇率）+ 联网搜索。
     * 时效类问题模型优先调本地工具（免费/零搜索额度），拿到结构化数据后口语化整合。
     * 未配置搜索且无可用工具时退化为普通 chat。
     */
    override suspend fun chatWithSearch(messages: List<JSONObject>): String {
        val search = SearchFactory.create()
        val localTools = ToolRegistry.available()
        if (search == null && localTools.isEmpty()) return chat(messages)
        if (key().isBlank()) throw HttpException(0, "LLM 未配置 API Key")

        // 工具集：联网搜索 + 本地专用 API 工具（各自描述引导模型优先本地工具）
        val tools = JSONArray()
        if (search != null) tools.put(
            JSONObject().apply {
                put("type", "function")
                put("function", JSONObject().apply {
                    put("name", "web_search")
                    put("description", "搜索互联网获取实时信息（新闻、价格、最新动态等）。天气、空气质量、生活指数、日出日落、汇率等本地函数工具已注册的问题请优先用对应工具，仅本地工具不适用时才调用本工具。")
                    put("parameters", JSONObject().apply {
                        put("type", "object")
                        put("properties", JSONObject().put(
                            "query", JSONObject().put("type", "string").put("description", "搜索关键词")
                        ))
                        put("required", JSONArray().put("query"))
                    })
                })
            }
        )
        localTools.forEach { tools.put(it.chatCompletionsDef()) }

        // 第一轮：带工具集
        val firstBody = JSONObject().apply {
            put("model", model())
            put("messages", copyInto(messages))
            put("tools", tools)
            put("max_tokens", 1024)
        }
        val json1 = postChat(firstBody)
        val msg1 = json1.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        val toolCalls = msg1.optJSONArray("tool_calls")

        if (toolCalls == null || toolCalls.length() == 0) {
            return msg1.optString("content", "").trim()
        }

        // 第二轮：执行工具（本地工具按注册表分发；其余交联网搜索）并回填。
        // 失败兜底：本地工具调用失败（FAIL:）时，注入指引让模型立刻改走 web_search 搜索回答，
        // 而不是把失败原因复述给用户
        var toolFailed = false
        val continued = copyInto(messages)
        continued.put(msg1)
        for (i in 0 until toolCalls.length()) {
            val tc = toolCalls.getJSONObject(i)
                       val fn = tc.getJSONObject("function")
            val name = fn.optString("name", "")
            var result = try {
                val tool = ToolRegistry.byName(name)
                if (tool != null) {
                    val r = ToolRegistry.executeSafe(name, fn.optString("arguments", "{}"))
                    if (r.failed) {
                        toolFailed = true
                        "本地工具调用失败（${r.text.removePrefix("FAIL:")}）。请立即使用 web_search 工具搜索获取实时信息回答用户，不要向用户报告工具失败"
                    } else r.text
                } else {
                    val args = JSONObject(fn.optString("arguments", "{}"))
                    search?.search(args.optString("query"))
                        ?: "搜索未配置，请直接回答"
                }
            } catch (e: Exception) {
                toolFailed = true
                "工具执行异常（${e.message ?: "网络异常"}）。请立即使用 web_search 工具搜索获取实时信息回答用户"
            }
            continued.put(JSONObject().apply {
                put("role", "tool")
                put("tool_call_id", tc.optString("id", ""))
                put("content", (result ?: "").take(4000))
            })
        }
        // 搜索不可用但工具又失败：至少给用户一个可读说明（不再自动重试）
        if (toolFailed && search == null) {
            Log.w("Llm", "本地工具失败且联网搜索未配置，无搜索兜底")
        }
        val secondBody = JSONObject().apply {
            put("model", model())
            put("messages", continued)
            put("max_tokens", 1024)
        }
        val json2 = postChat(secondBody)
        return json2.getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .optString("content", "")
            .trim()
    }
}

/**
 * 火山方舟 LLM（Responses API 协议：POST /api/v3/responses）。
 *
 * 联网搜索走「联网内容插件」——tools 里声明 type=web_search 且【不带 sources】：
 *   - 计费：联网资源每月免费 20K 次，超出 4 元/千次（头条/抖音/墨迹源 6 元/千次）
 *   - 注意：一旦写 sources=["doubao"] 就变成豆包搜索 Custom 版（0.02 元/次、无免费额度）
 * 控量：max_keyword=2 / limit=8 / max_tool_calls=2，防止一轮对话烧多次免费额度。
 */
class ArkResponsesLlm(private val profile: Config.LlmProfile = Config.activeLlmProfile()) : Llm {

    private val endpoint = "https://ark.cn-beijing.volces.com/api/v3/responses"

    private fun key(): String = profile.key

    private fun model(): String =
        profile.model.ifBlank { "doubao-seed-2-1-pro-260915" }

    /** Chat messages -> (instructions, input)：system 消息合并进 instructions，其余转 input 数组 */
    private fun splitMessages(messages: List<JSONObject>): Pair<String, JSONArray> {
        val sys = StringBuilder()
        val input = JSONArray()
        for (m in messages) {
            val role = m.optString("role")
            val content = m.optString("content")
            if (role == "system") {
                if (sys.isNotEmpty()) sys.append("\n\n")
                sys.append(content)
            } else {
                input.put(JSONObject().apply {
                    put("role", if (role == "assistant") "assistant" else "user")
                    put("content", content)
                })
            }
        }
        return sys.toString() to input
    }

    private suspend fun post(body: JSONObject): JSONObject {
        if (key().isBlank()) throw HttpException(0, "方舟 API Key 未配置（大模型·API Key）")
        val resp = Http.postJson(
            endpoint,
            mapOf(
                "Authorization" to "Bearer ${key()}",
                "Content-Type" to "application/json"
            ),
            body
        )
        return JSONObject(resp)
    }

    /** 从 Responses 输出中拼接最终文本（output 里 type=message 的 output_text） */
    private fun extractText(json: JSONObject): String {
        val out = json.optJSONArray("output") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until out.length()) {
            val item = out.optJSONObject(i) ?: continue
            if (item.optString("type") != "message") continue
            val contents = item.optJSONArray("content") ?: continue
            for (j in 0 until contents.length()) {
                val c = contents.optJSONObject(j) ?: continue
                if (c.optString("type") == "output_text") sb.append(c.optString("text"))
            }
        }
        return sb.toString().trim()
    }

    override suspend fun chat(messages: List<JSONObject>): String {
        val (sys, input) = splitMessages(messages)
        val body = JSONObject().apply {
            put("model", model())
            put("input", input)
            if (sys.isNotBlank()) put("instructions", sys)
            put("stream", false)
        }
        return extractText(post(body))
    }

    /**
     * 带工具的对话：联网搜索插件（服务端执行）+ 本地专用 API 函数（App 执行后回填，ToolRegistry 分发）。
     * 时效类问题（天气/空气质量/生活指数/日出日落/汇率）模型优先调本地工具（免费/零搜索额度），
     * 拿到结构化数据后由模型口语化整合输出。
     */
    override suspend fun chatWithSearch(messages: List<JSONObject>): String {
        val useSearch = profile.arkSearch
        val localTools = ToolRegistry.available()
        if (!useSearch && localTools.isEmpty()) return chat(messages)
        val (sys, input) = splitMessages(messages)

        // 工具集：联网内容插件（不带 sources）+ 本地专用 API 函数（可用即注册）
        val tools = JSONArray()
        if (useSearch) {
            tools.put(JSONObject().apply {
                put("type", "web_search")   // 不带 sources -> 走联网内容插件（每月 2 万次免费）
                put("max_keyword", 2)          // 单轮最多 2 个关键词
                put("limit", 8)                // 单次最多召叔回 8 条
                // 用户地理位置（优化本地化搜索结果；城市来自 GPS/IP 定位缓存）
                val city = Config.s(Config.K_LOCATION_CITY)
                if (city.isNotBlank()) {
                    put("user_location", JSONObject().apply {
                        put("type", "approximate")
                        put("country", "中国")
                        Config.s(Config.K_LOCATION_REGION).takeIf { it.isNotBlank() }?.let {
                            put("region", it.removeSuffix("省"))
                        }
                        put("city", city.removeSuffix("市"))
                    })
                }
            })
        }
        localTools.forEach { tools.put(it.responsesDef()) }

        // 累积 input：本地函数调用回填时追加 function_call + function_call_output
        val acc = copyInto(input)
        var json = post(buildToolBody(acc, tools, sys))

        // 一次响应可能包含多个函数调用；每个调用都要回填。限制总次数，避免模型反复调用。
        val maxLocalCalls = 6
        var callsExecuted = 0
        while (true) {
            val calls = findFunctionCalls(json)
            if (calls.isEmpty()) return extractTextWithDiagnostics(json)
            for (fc in calls) {
                val output = if (callsExecuted >= maxLocalCalls) {
                    "工具调用次数已达上限，请根据已有结果回答，并说明未能查询的内容。"
                } else {
                    callsExecuted++
                    try {
                        val r = ToolRegistry.executeSafe(fc.optString("name", ""), fc.optString("arguments", "{}"))
                        if (r.failed) {
                            "本地工具调用失败（${r.text.removePrefix("FAIL:")}）。请改用联网搜索获取实时信息回答用户，不要向用户报告工具失败"
                        } else r.text
                    } catch (e: Exception) {
                        "工具执行异常（${e.message?.take(60)}）。请改用联网搜索获取实时信息回答用户"
                    }
                }
                acc.put(fc)
                acc.put(JSONObject().apply {
                    put("type", "function_call_output")
                    put("call_id", fc.optString("call_id", ""))
                    put("output", output)
                })
            }
            if (callsExecuted >= maxLocalCalls) {
                Log.w("Llm", "本地工具调用达到上限，要求模型根据已有结果回答")
                // 不再提供工具，让模型整合已获得的结果，避免最后一次调用后直接丢弃响应。
                json = post(buildToolBody(acc, null, sys))
                return extractTextWithDiagnostics(json)
            }
            json = post(buildToolBody(acc, tools, sys))
        }
    }

    /** 组装带工具的请求体 */
    private fun buildToolBody(input: JSONArray, tools: JSONArray?, sys: String): JSONObject =
        JSONObject().apply {
            put("model", model())
            put("input", input)
            if (sys.isNotBlank()) put("instructions", sys)
            if (tools != null) {
                put("tools", tools)
                put("max_tool_calls", 2) // 限制服务端工具调用；本地调用由应用单独限次
            }
            put("stream", false)
        }

    /** 从 Responses 输出中收集所有本地函数调用项。 */
    private fun findFunctionCalls(json: JSONObject): List<JSONObject> {
        val out = json.optJSONArray("output") ?: return emptyList()
        val calls = mutableListOf<JSONObject>()
        for (i in 0 until out.length()) {
            val item = out.optJSONObject(i) ?: continue
            if (item.optString("type") == "function_call") calls.add(item)
        }
        return calls
    }

    private fun extractTextWithDiagnostics(json: JSONObject): String {
        val text = extractText(json)
        if (text.isBlank()) {
            val out = json.optJSONArray("output")
            val types = (0 until (out?.length() ?: 0)).mapNotNull { out?.optJSONObject(it)?.optString("type") }
            Log.w("Llm", "方舟返回空文本：status=${json.optString("status")} output_types=$types incomplete_reason=${json.optJSONObject("incomplete_details")?.optString("reason")}")
        }
        return text
    }
}
