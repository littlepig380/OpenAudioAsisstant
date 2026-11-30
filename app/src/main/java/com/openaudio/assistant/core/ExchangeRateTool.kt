package com.openaudio.assistant.core

import com.openaudio.assistant.core.AppLog as Log
import com.openaudio.assistant.providers.Http
import org.json.JSONObject

/**
 * 汇率工具（open.er-api.com，免费无需 Key，数据每日更新）：
 *  - 大模型判断汇率类问题（「美元兑人民币多少」「1000 日元值多少钱」）时调用，
 *    免联网搜索；模型拿到汇率后自行做乘除换算与口语化输出
 *  - 接口不可达/货币不存在时返回可读原因，模型回退联网搜索
 */
object ExchangeRateTool : LlmTool {

    override val name = "get_exchange_rate"

    private const val DESC =
        "查询货币与贵金属价格（美元、人民币、欧元、日元、港币等主流货币汇率；XAU 黄金、XAG 白银每盎司价格，数据每日更新一次）。" +
                "汇率换算与金价银价类问题优先调用本工具，不要使用联网搜索。"

    private const val CODES_DESC =
        "基准货币的 3 位 ISO 代码。常用：USD 美元、CNY 人民币、EUR 欧元、JPY 日元、" +
                "HKD 港币、KRW 韩元、GBP 英镑、THB 泰铢、SGD 新加坡元、AUD 澳元。" +
                "贵金属：XAU 黄金（每盎司）、XAG 白银（每盎司）。留空默认 USD"

    private const val TARGET_DESC =
        "目标货币的 3 位 ISO 代码（代码表同 base 参数说明）。留空默认 CNY"

    override fun available(): Boolean = Config.quickEnabled()   // 免费无 Key，仅受总开关控制

    override fun chatCompletionsDef(): JSONObject = JSONObject().apply {
        put("type", "function")
        put("function", JSONObject().apply {
            put("name", name)
            put("description", DESC)
            put("parameters", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply {
                    put("base", JSONObject().apply {
                        put("type", "string")
                        put("description", CODES_DESC)
                    })
                    put("target", JSONObject().apply {
                        put("type", "string")
                        put("description", TARGET_DESC)
                    })
                })
            })
        })
    }

    override fun responsesDef(): JSONObject = JSONObject().apply {
        put("type", "function")
        put("name", name)
        put("description", DESC)
        put("parameters", JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply {
                put("base", JSONObject().apply {
                    put("type", "string")
                    put("description", CODES_DESC)
                })
                put("target", JSONObject().apply {
                    put("type", "string")
                    put("description", TARGET_DESC)
                })
            })
        })
    }

    override suspend fun execute(argsJson: String): String {
        val args = try { JSONObject(argsJson.ifBlank { "{}" }) } catch (e: Exception) { JSONObject() }
        val base = args.optString("base").trim().uppercase()
        val target = args.optString("target").trim().uppercase()
        if (base.isNotEmpty() && base.length != 3) return "base 参数需为 3 位 ISO 货币代码（如 USD）"
        if (target.isNotEmpty() && target.length != 3) return "target 参数需为 3 位 ISO 货币代码（如 CNY）"
        val b = base.ifBlank { "USD" }
        val t = target.ifBlank { "CNY" }
        return try {
            val resp = Http.get("https://open.er-api.com/v6/latest/$b", emptyMap())
            val json = JSONObject(resp)
            if (json.optString("result") != "success") throw Exception("接口返回 ${json.optString("result")}")
            val rate = json.optJSONObject("rates")?.optDouble(t, Double.NaN) ?: Double.NaN
            if (rate.isNaN()) return "未找到 ${t} 的汇率，请确认货币代码或改用联网搜索"
            val r4 = kotlin.math.round(rate * 10000) / 10000
            Log.d("ExchangeRateTool", "ok: 1 $b = $r4 $t")
            "1 ${b} ≈ ${r4} ${t}（汇率每日更新一次，非实时）"
        } catch (e: Exception) {
            "FAIL:汇率查询失败（${e.message?.take(60)}）"
        }
    }
}
