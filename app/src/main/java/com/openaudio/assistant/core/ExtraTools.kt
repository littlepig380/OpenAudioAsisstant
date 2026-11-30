package com.openaudio.assistant.core

import com.openaudio.assistant.core.AppLog as Log
import com.openaudio.assistant.providers.Http
import org.json.JSONObject

/**
 * 地震速报工具（USGS Earthquake API，免费无需 Key）：
 *  - 查询全球最近地震（默认最近 1 天、显著震级），回答「刚才是不是地震了」「最近哪里地震」
 *  - 数据源：earthquake.usgs.gov（美国地质调查局，官方权威）；国内访问延迟一般，
 *    失败时回退联网搜索
 */
object EarthquakeTool : LlmTool {

    override val name = "get_earthquake"

    private const val DESC =
        "查询最近的地震记录（全球，含时间、震级、位置、深度）。" +
                "「刚才是不是地震了」「最近哪里有地震」「今天有地震吗」等问题优先调用本工具。"

    override fun available(): Boolean = Config.quickEnabled()   // 免费无 Key，仅受总开关控制

    override fun chatCompletionsDef(): JSONObject = JSONObject().apply {
        put("type", "function")
        put("function", JSONObject().apply {
            put("name", name)
            put("description", DESC)
            put("parameters", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply {
                    put("magnitude", JSONObject().apply {
                        put("type", "number")
                        put("description", "最小震级过滤（默认 4.5；查有感地震可传 3）")
                    })
                    put("days", JSONObject().apply {
                        put("type", "integer")
                        put("description", "查询最近几天（默认 1，最多 7）")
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
                put("magnitude", JSONObject().apply {
                    put("type", "number")
                    put("description", "最小震级过滤（默认 4.5；查有感地震可传 3）")
                })
                put("days", JSONObject().apply {
                    put("type", "integer")
                    put("description", "查询最近几天（默认 1，最多 7）")
                })
            })
        })
    }

    override suspend fun execute(argsJson: String): String {
        val args = try { JSONObject(argsJson.ifBlank { "{}" }) } catch (e: Exception) { JSONObject() }
        val minMag = args.optDouble("magnitude", 4.5).coerceIn(0.0, 9.0)
        val days = args.optInt("days", 1).coerceIn(1, 7)
        return try {
            val ms = System.currentTimeMillis() - days * 86400_000L
            val url = "https://earthquake.usgs.gov/earthquakes/feed/v1.0/summary/" +
                    "query?format=geojson&starttime=${ms / 1000}&minmagnitude=$minMag&orderby=time&limit=8"
            val json = JSONObject(Http.get(url, emptyMap()))
            val features = json.optJSONArray("features") ?: return "未查询到地震记录"
            if (features.length() == 0) return "最近${days}天全球无 ${minMag} 级以上地震记录"
            val sb = StringBuilder("最近${days}天全球地震（M≥${minMag}，最新在前，最多8条）：")
            for (i in 0 until features.length()) {
                val f = features.optJSONObject(i) ?: continue
                val p = f.optJSONObject("properties") ?: continue
                val g = f.optJSONObject("geometry")?.optJSONArray("coordinates")
                val place = p.optString("place").ifBlank { "未知区域" }
                val mag = p.optDouble("mag", 0.0)
                val time = java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA)
                    .format(java.util.Date(p.optLong("time")))
                val depth = g?.optDouble(2, 0.0)?.let { "，深度${it.toInt()}公里" } ?: ""
                sb.append("\n· $time M${mag} $place$depth")
            }
            Log.d("EarthquakeTool", "ok: ${features.length()}条")
            sb.toString()
        } catch (e: Exception) {
            "FAIL:地震查询失败（${e.message?.take(60)}）"
        }
    }
}

/**
 * 加密货币价格工具（CoinGecko 免费 API，无需 Key）：
 *  - 查询主流币当前价格（对美元/人民币），回答「比特币现在多少」「以太坊多少钱」
 *  - 失败时回退联网搜索
 */
object CryptoTool : LlmTool {

    override val name = "get_crypto_price"

    private const val DESC =
        "查询加密货币当前价格（比特币、以太坊等主流币，对美元，可按汇率换算人民币）。" +
                "「比特币现在多少钱」「以太坊涨了吗」等加密货币价格问题优先调用本工具。"

    /** 常用币种中文名/别名 → CoinGecko id（LLM 直传中文或 id 均可） */
    private val COIN_MAP = mapOf(
        "比特币" to "bitcoin", "btc" to "bitcoin",
        "以太坊" to "ethereum", "eth" to "ethereum", "以太" to "ethereum",
        "solana" to "solana", "sol" to "solana", "索尔" to "solana",
        "瑞波" to "ripple", "xrp" to "ripple",
        "狗狗币" to "dogecoin", "doge" to "dogecoin",
        "币安币" to "binancecoin", "bnb" to "binancecoin",
        "cardano" to "cardano", "ada" to "cardano",
        "泰达币" to "tether", "usdt" to "tether"
    )

    override fun available(): Boolean = Config.quickEnabled()   // 免费无 Key，仅受总开关控制

    override fun chatCompletionsDef(): JSONObject = JSONObject().apply {
        put("type", "function")
        put("function", JSONObject().apply {
            put("name", name)
            put("description", DESC)
            put("parameters", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply {
                    put("coin", JSONObject().apply {
                        put("type", "string")
                        put("description", "币种：中文/英文缩写均可，如 比特币/BTC、以太坊/ETH。默认比特币")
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
                put("coin", JSONObject().apply {
                    put("type", "string")
                    put("description", "币种：中文/英文缩写均可，如 比特币/BTC、以太坊/ETH。默认比特币")
                })
            })
        })
    }

    override suspend fun execute(argsJson: String): String {
        val args = try { JSONObject(argsJson.ifBlank { "{}" }) } catch (e: Exception) { JSONObject() }
        val raw = args.optString("coin").trim().lowercase()
        val id = when {
            raw.isBlank() -> "bitcoin"
            raw in COIN_MAP -> COIN_MAP[raw]!!
            else -> raw       // 直接当 CoinGecko id 传（如 "solana"）
        }
        return try {
            val url = "https://api.coingecko.com/api/v3/simple/price?ids=$id" +
                    "&vs_currencies=usd&include_24hr_change=true"
            val json = JSONObject(Http.get(url, emptyMap()))
            val obj = json.optJSONObject(id)
                ?: return "未找到币种「$raw」，请确认币种名或改用联网搜索"
            val usd = obj.optDouble("usd", Double.NaN)
            if (usd.isNaN()) return "未获取到 ${raw} 的美元价格，请改用联网搜索"
            val change = obj.optDouble("usd_24h_change", Double.NaN)
            val changeStr = if (change.isNaN()) "" else {
                val sign = if (change >= 0) "上涨" else "下跌"
                "，24小时${sign}${kotlin.math.abs(change)}%"
            }
            Log.d("CryptoTool", "ok: $id $$usd")
            "1 ${id} = ${usd} 美元（约${usd * 7.2} 元人民币，按美元汇率估算${changeStr}）"
        } catch (e: Exception) {
            "FAIL:加密货币价格查询失败（${e.message?.take(60)}）"
        }
    }
}
