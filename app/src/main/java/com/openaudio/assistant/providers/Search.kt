package com.openaudio.assistant.providers

import android.net.Uri
import com.openaudio.assistant.core.Config
import org.json.JSONArray
import org.json.JSONObject

/**
 * 联网搜索 Provider：为大模型提供实时互联网信息。
 *  - [BaiduSearch]      百度千帆·百度搜索（/v2/ai_search/web_search，1500 次/月免费，原始结果列表）
 *  - [BaiduAgentSearch] 百度千帆·智能搜索生成（/v2/ai_search/chat/completions，100 次/天免费，搜索+大模型总结一体）
 *  - [BochaSearch]      博查 AI（api.bochaai.com，注册送 1000 次）
 *  - [VolcanoSearch]    火山引擎·联网搜索（方舟 Bot，需 API Key + Bot ID）
 *  - [TavilySearch]     Tavily（tavily.com，1000 credits/月免费）
 *  - [GoogleCseSearch]  Google Custom Search（100 次/天免费，2027-01 停服，需国际网络）
 *  - [BraveSearch]      Brave Search（每月 $5 免费额度，需国际网络）
 *  - [DeepSeekSearch]   DeepSeek Search API（独立搜索，按成功请求计费）
 *
 * 所有 Provider 均通过 [SearchFactory] 按 search.provider 配置路由。
 */
interface SearchProvider {
    /** @return 拼接好的搜索结果文本（供 LLM 消化） */
    suspend fun search(query: String, count: Int = 5): String
}

/** DeepSeek 官方 Search API：POST /v1/tools/search */
class DeepSeekSearch : SearchProvider {
    override suspend fun search(query: String, count: Int): String {
        val key = Config.s(Config.K_SEARCH_DEEPSEEK_KEY)
        if (key.isBlank()) throw HttpException(0, "DeepSeek Search API Key 未配置")
        val trimmed = query.trim()
        require(trimmed.isNotEmpty()) { "搜索关键词不能为空" }
        val limit = trimmed.offsetByCodePoints(0, minOf(trimmed.codePointCount(0, trimmed.length), 128))
        val body = JSONObject().put("query", trimmed.substring(0, limit))
            .put("count", count.coerceIn(1, 50)).put("need_content", false)
        val response = Http.postJson("https://api.deepseek.com/v1/tools/search",
            mapOf("Authorization" to "Bearer $key"), body)
        val results = JSONObject(response).optJSONArray("results")
            ?: throw HttpException(0, "DeepSeek Search 响应缺少 results")
        val out = StringBuilder()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val summary = item.optString("summary", "").ifBlank { item.optString("snippet", "") }
            out.append("[${i + 1}] ${item.optString("title", "")}\nURL: ${item.optString("url", "")}\n$summary\n\n")
        }
        return out.toString().ifBlank { "（搜索无结果）" }
    }
}

/** 百度千帆·百度搜索 API：POST https://qianfan.baidubce.com/v2/ai_search/web_search */
class BaiduSearch : SearchProvider {
    override suspend fun search(query: String, count: Int): String {
        val key = Config.s(Config.K_SEARCH_BAIDU_KEY)
        if (key.isBlank()) throw HttpException(0, "百度千帆 API Key 未配置")
        val body = JSONObject().apply {
            put("messages", JSONArray().put(
                JSONObject().put("role", "user").put("content", query.take(72))
            ))
            put("search_source", "baidu_search_v2")
            put("resource_type_filter", JSONArray().put(
                JSONObject().put("type", "web").put("top_k", count.coerceIn(1, 50))
            ))
        }
        val resp = Http.postJson(
            "https://qianfan.baidubce.com/v2/ai_search/web_search",
            mapOf("Authorization" to "Bearer $key"),
            body
        )
        val refs = JSONObject(resp).optJSONArray("references")
        val sb = StringBuilder()
        if (refs != null) {
            for (i in 0 until refs.length()) {
                val r = refs.getJSONObject(i)
                val snippet = r.optString("content").ifBlank { r.optString("snippet") }
                sb.append("[${i + 1}] ${r.optString("title")}\nURL: ${r.optString("url")}\n$snippet\n\n")
            }
        }
        return sb.toString().ifBlank { "（搜索无结果）" }
    }
}

/** 百度千帆·智能搜索生成：POST /v2/ai_search/chat/completions（传 model 即为智能生成模式，返回 AI 总结+引用） */
class BaiduAgentSearch : SearchProvider {
    override suspend fun search(query: String, count: Int): String {
        val key = Config.s(Config.K_SEARCH_BAIDU_KEY)
        if (key.isBlank()) throw HttpException(0, "百度千帆 API Key 未配置")
        val model = Config.s(Config.K_SEARCH_BAIDU_MODEL, "deepseek-v4-flash")
        val body = JSONObject().apply {
            put("messages", JSONArray().put(
                JSONObject().put("role", "user").put("content", query.take(72))
            ))
            put("model", model)
            put("search_source", "baidu_search_v2")
            put("resource_type_filter", JSONArray().put(
                JSONObject().put("type", "web").put("top_k", count.coerceIn(1, 20))
            ))
            put("stream", false)
        }
        val resp = Http.postJson(
            "https://qianfan.baidubce.com/v2/ai_search/chat/completions",
            mapOf("Authorization" to "Bearer $key"),
            body
        )
        val json = JSONObject(resp)
        val answer = json.optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.optString("content").orEmpty()
        val sb = StringBuilder()
        if (answer.isNotBlank()) {
            sb.append("（百度智能搜索生成的总结）\n").append(answer.trim()).append("\n\n参考来源：\n")
        }
        val refs = json.optJSONArray("references")
        if (refs != null) {
            for (i in 0 until refs.length()) {
                val r = refs.getJSONObject(i)
                sb.append("[${i + 1}] ${r.optString("title")}\nURL: ${r.optString("url")}\n")
            }
        }
        return sb.toString().ifBlank { "（搜索无结果）" }
    }
}

/** 博查 AI Web Search API（api.bochaai.com） */
class BochaSearch : SearchProvider {
    override suspend fun search(query: String, count: Int): String {
        val key = Config.s(Config.K_SEARCH_BOCHA_KEY)
        if (key.isBlank()) throw HttpException(0, "博查 API Key 未配置")
        val body = JSONObject().apply {
            put("query", query)
            put("count", count)
            put("summary", true)
        }
        val resp = Http.postJson(
            "https://api.bochaai.com/v1/web-search",
            mapOf("Authorization" to "Bearer $key"),
            body
        )
        val json = JSONObject(resp)
        val pages = json.optJSONObject("data")
            ?.optJSONObject("webPages")
            ?.optJSONArray("value")
        val sb = StringBuilder()
        if (pages != null) {
            for (i in 0 until minOf(pages.length(), count)) {
                val p = pages.getJSONObject(i)
                val snippet = if (p.optString("summary").isNotBlank()) p.optString("summary") else p.optString("snippet")
                sb.append("[${i + 1}] ${p.optString("name")}\nURL: ${p.optString("url")}\n$snippet\n\n")
            }
        }
        return sb.toString().ifBlank { "（搜索无结果）" }
    }
}

/**
 * 火山引擎·联网搜索：调用方舟（Ark）上开启了「联网搜索」插件的智能体 Bot。
 * POST https://ark.cn-beijing.volces.com/api/v3/bots/{bot_id}/completions
 */
class VolcanoSearch : SearchProvider {
    override suspend fun search(query: String, count: Int): String {
        val key = Config.s(Config.K_SEARCH_VOLCANO_KEY)
        val bot = Config.s(Config.K_SEARCH_VOLCANO_BOT)
        if (key.isBlank() || bot.isBlank()) throw HttpException(0, "火山方舟 API Key 或 Bot ID 未配置")
        val body = JSONObject().apply {
            put("model", bot)
            put("messages", JSONArray().put(
                JSONObject().put("role", "user").put("content", query)
            ))
            put("stream", false)
        }
        val resp = Http.postJson(
            "https://ark.cn-beijing.volces.com/api/v3/bots/$bot/completions",
            mapOf("Authorization" to "Bearer $key"),
            body
        )
        val json = JSONObject(resp)
        val answer = json.optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.optString("content").orEmpty()
        return answer.trim().ifBlank { "（搜索无结果）" }
    }
}

/** Tavily Search API（tavily.com） */
class TavilySearch : SearchProvider {
    override suspend fun search(query: String, count: Int): String {
        val key = Config.s(Config.K_SEARCH_TAVILY_KEY)
        if (key.isBlank()) throw HttpException(0, "Tavily API Key 未配置")
        val body = JSONObject().apply {
            put("query", query)
            put("max_results", count)
        }
        val resp = Http.postJson(
            "https://api.tavily.com/search",
            mapOf("Authorization" to "Bearer $key"),
            body
        )
        val json = JSONObject(resp)
        val arr = json.optJSONArray("results")
        val sb = StringBuilder()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                sb.append("[${i + 1}] ${r.optString("title")}\nURL: ${r.optString("url")}\n${r.optString("content")}\n\n")
            }
        }
        return sb.toString().ifBlank { "（搜索无结果）" }
    }
}

/** Google Custom Search JSON API（每天 100 次免费；官方公告 2027-01-01 停服） */
class GoogleCseSearch : SearchProvider {
    override suspend fun search(query: String, count: Int): String {
        val key = Config.s(Config.K_SEARCH_GOOGLE_KEY)
        val cx = Config.s(Config.K_SEARCH_GOOGLE_CX)
        if (key.isBlank() || cx.isBlank()) throw HttpException(0, "Google API Key 或 搜索引擎 ID(cx) 未配置")
        val url = "https://www.googleapis.com/customsearch/v1" +
                "?key=${Uri.encode(key)}&cx=${Uri.encode(cx)}" +
                "&num=${count.coerceIn(1, 10)}&q=${Uri.encode(query)}"
        val resp = Http.get(url, emptyMap())
        val items = JSONObject(resp).optJSONArray("items")
        val sb = StringBuilder()
        if (items != null) {
            for (i in 0 until items.length()) {
                val it = items.getJSONObject(i)
                sb.append("[${i + 1}] ${it.optString("title")}\nURL: ${it.optString("link")}\n${it.optString("snippet")}\n\n")
            }
        }
        return sb.toString().ifBlank { "（搜索无结果）" }
    }
}

/** Brave Search API：GET https://api.search.brave.com/res/v1/web/search */
class BraveSearch : SearchProvider {
    override suspend fun search(query: String, count: Int): String {
        val key = Config.s(Config.K_SEARCH_BRAVE_KEY)
        if (key.isBlank()) throw HttpException(0, "Brave API Key 未配置")
        val url = "https://api.search.brave.com/res/v1/web/search" +
                "?q=${Uri.encode(query)}&count=${count.coerceIn(1, 20)}"
        val resp = Http.get(
            url,
            mapOf(
                "Accept" to "application/json",
                "X-Subscription-Token" to key
            )
        )
        val results = JSONObject(resp).optJSONObject("web")?.optJSONArray("results")
        val sb = StringBuilder()
        if (results != null) {
            for (i in 0 until results.length()) {
                val r = results.getJSONObject(i)
                sb.append("[${i + 1}] ${r.optString("title")}\nURL: ${r.optString("url")}\n${r.optString("description")}\n\n")
            }
        }
        return sb.toString().ifBlank { "（搜索无结果）" }
    }
}

object SearchFactory {
    /** @return 按配置返回搜索实现；未启用返回 null */
    fun create(): SearchProvider? = when (Config.s(Config.K_SEARCH_PROVIDER, "off")) {
        "baidu" -> BaiduSearch()
        "baidu_agent" -> BaiduAgentSearch()
        "bocha" -> BochaSearch()
        "volcano" -> VolcanoSearch()
        "tavily" -> TavilySearch()
        "google" -> GoogleCseSearch()
        "brave" -> BraveSearch()
        "deepseek" -> DeepSeekSearch()
        else -> null
    }
}
