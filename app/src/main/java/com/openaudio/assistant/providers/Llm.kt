package com.openaudio.assistant.providers

import com.openaudio.assistant.core.Config
import org.json.JSONArray
import org.json.JSONObject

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
fun createLlm(): Llm =
    if (Config.llmProvider == Config.LLM_ARK) ArkResponsesLlm()
    else OpenAiCompatLlm()

/**
 * 大模型 Provider：OpenAI 兼容协议（/chat/completions）。
 * DeepSeek、Kimi、GLM、硅基流动等均兼容，只需配置 Base URL / Key / 模型名。
 *
 * 联网搜索：支持 function calling 的模型，
 * 当搜索已配置时，模型可自主决定是否调用 web_search 工具，搜索结果回填后生成最终答案。
 */
class OpenAiCompatLlm : Llm {

    private fun base(): String =
        Config.s(Config.K_LLM_BASE, "https://api.deepseek.com/v1").trimEndEndSlash()

    private fun key(): String = Config.s(Config.K_LLM_KEY)

    private fun model(): String = Config.s(Config.K_LLM_MODEL, "deepseek-flash")

    /** 发送 chat/completions 请求，返回响应 JSON */
    private suspend fun postChat(body: JSONObject): JSONObject {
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
            put("messages", JSONArray(messages))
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
     * 带联网搜索的对话：模型通过 function calling 自主决定是否搜索。
     * 未配置搜索时退化为普通 chat。
     */
    override suspend fun chatWithSearch(messages: List<JSONObject>): String {
        val search = SearchFactory.create() ?: return chat(messages)
        if (key().isBlank()) throw HttpException(0, "LLM 未配置 API Key")

        // 第一轮：带 web_search 工具
        val tools = JSONArray().put(
            JSONObject().apply {
                put("type", "function")
                put("function", JSONObject().apply {
                    put("name", "web_search")
                    put("description", "搜索互联网获取实时信息（新闻、天气、价格、最新动态等）。回答时效性问题前必须先调用此工具。")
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
        val firstBody = JSONObject().apply {
            put("model", model())
            put("messages", JSONArray(messages))
            put("tools", tools)
            put("max_tokens", 1024)
        }
        val json1 = postChat(firstBody)
        val msg1 = json1.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        val toolCalls = msg1.optJSONArray("tool_calls")

        if (toolCalls == null || toolCalls.length() == 0) {
            return msg1.optString("content", "").trim()
        }

        // 第二轮：执行搜索并回填
        val continued = JSONArray(messages)
        continued.put(msg1)
        for (i in 0 until toolCalls.length()) {
            val tc = toolCalls.getJSONObject(i)
            val args = JSONObject(tc.getJSONObject("function").optString("arguments", "{}"))
            val q = args.optString("query", "")
            val result = try {
                search.search(q)
            } catch (e: Exception) {
                "搜索失败: ${e.message ?: "网络异常"}"
            }
            continued.put(JSONObject().apply {
                put("role", "tool")
                put("tool_call_id", tc.optString("id", ""))
                put("content", result.take(4000))
            })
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
class ArkResponsesLlm : Llm {

    private val endpoint = "https://ark.cn-beijing.volces.com/api/v3/responses"

    private fun key(): String = Config.s(Config.K_LLM_KEY)

    private fun model(): String =
        Config.s(Config.K_LLM_MODEL).ifBlank { "doubao-seed-2-1-pro-260915" }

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

    override suspend fun chatWithSearch(messages: List<JSONObject>): String {
        if (!Config.arkSearchEnabled) return chat(messages)
        val (sys, input) = splitMessages(messages)
        val body = JSONObject().apply {
            put("model", model())
            put("input", input)
            if (sys.isNotBlank()) put("instructions", sys)
            put("tools", JSONArray().put(
                JSONObject().apply {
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
                }
            ))
            put("max_tool_calls", 2)               // 整轮最多搜索 2 次
            put("stream", false)
        }
        return extractText(post(body))
    }
}
