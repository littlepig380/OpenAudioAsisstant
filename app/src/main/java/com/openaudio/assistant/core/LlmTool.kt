package com.openaudio.assistant.core

import org.json.JSONObject

/**
 * LLM 本地工具接口（function calling 统一注册）：
 *  - 所有本地专用 API（和风天气系：天气/空气/生活指数/日出日落，共用一个免费 Key；
 *  - 汇率：免费无 Key 接口）实现本接口并注册到 [ToolRegistry]
 *  - 两个 LLM 实现（OpenAI 兼容 / 方舟 Responses）自动带上全部可用工具并按 name 分发
 *  - 新增工具两步：实现本接口 → 加入 ToolRegistry.all；注册条件写在 [available]
 *  - 与关键词直答的区别：意图由大模型判断，无「天气」字眼的问法（如「明天出门要带伞吗」）
 *    也能正确路由；拿到结构化数据后由模型口语化整合输出
 *  - 失败兜底：[execute] 失败时抛异常或返回以 FAIL: 开头的文本，Llm 层自动
 *    降级为「带联网搜索的重新请求」（大模型搜索兜底），用户无感知
 */
interface LlmTool {
    val name: String

    /** chat/completions 嵌套式工具定义（OpenAI 兼容协议） */
    fun chatCompletionsDef(): JSONObject

    /** Responses API 扁平式工具定义（方舟） */
    fun responsesDef(): JSONObject

    /** 执行：入参为模型输出的 arguments JSON 字符串；返回给模型整合的文本。
     *  失败约定：抛异常或返回以 "FAIL:" 开头的文本（Llm 层检测后自动走搜索兜底） */
    suspend fun execute(argsJson: String): String

    /** 配置就绪才注册（如和风系工具需 Key；未就绪模型照常走联网搜索） */
    fun available(): Boolean
}

/** 工具结果封装：text=回给模型的文本；failed=API 调用失败（触发搜索兜底） */
data class ToolResult(val text: String, val failed: Boolean = false) {
    companion object {
        /** 失败结果（标准文案由 Llm 层统一生成） */
        fun fail(text: String) = ToolResult("FAIL:$text", failed = true)
    }
}

/** 工具注册表：Llm 层按 available() 注册、按 name 分发 */
object ToolRegistry {
    val all: List<LlmTool> = listOf(
        WeatherTool,          // 天气（和风）
        AirQualityTool,       // 空气质量（和风，共用 Key）
        LifeIndexTool,        // 穿衣/运动/洗车等生活指数（和风，共用 Key）
        SunTimeTool,          // 日出日落（和风，共用 Key）
        WarningTool,          // 天气预警：暴雨/台风/高温（和风，共用 Key）
        MinutelyRainTool,     // 分钟级降水：雨几点停（和风，共用 Key）
        HourlyTool,           // 24 小时逐时预报（和风，共用 Key）
        MoonTool,             // 月相（和风，共用 Key）
        ExchangeRateTool,     // 汇率 + 黄金/白银（免费无 Key）
        EarthquakeTool,       // 地震速报（USGS，免费无 Key）
        CryptoTool            // 加密货币价格（CoinGecko，免费无 Key）
    )

    fun available(): List<LlmTool> = all.filter { it.available() }

    fun byName(name: String): LlmTool? = all.firstOrNull { it.name == name }

    /** 统一执行入口：异常 → 失败结果（文本以 FAIL: 开头）；供 Llm 层检测后走搜索兜底 */
    suspend fun executeSafe(name: String, argsJson: String): ToolResult {
        val tool = byName(name) ?: return ToolResult("未知工具 $name")
        return try {
            val text = tool.execute(argsJson)
            if (text.startsWith("FAIL:")) ToolResult(text, failed = true) else ToolResult(text)
        } catch (e: Exception) {
            ToolResult.fail("${tool.name} 调用异常：${e.message?.take(60)}")
        }
    }
}
