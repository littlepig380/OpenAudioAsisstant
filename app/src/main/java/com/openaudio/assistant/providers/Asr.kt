package com.openaudio.assistant.providers

import com.openaudio.assistant.core.AppLog as Log
import com.openaudio.assistant.core.Config
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.coroutines.resume

/**
 * 语音识别（ASR）Provider：输入 16kHz 16bit 单声道 PCM，输出文本。
 */
interface AsrProvider {
    /** @return 识别文本；失败抛异常 */
    suspend fun transcribe(pcm16k: ByteArray): String
}

/** PCM(16k/16bit/mono) → WAV 字节流（加 44 字节头） */
fun pcmToWav(pcm: ByteArray, sampleRate: Int = 16000, channels: Int = 1, bitsPerSample: Int = 16): ByteArray {
    val byteRate = sampleRate * channels * bitsPerSample / 8
    val blockAlign = channels * bitsPerSample / 8
    val header = ByteArray(44)
    fun putInt(offset: Int, v: Int) {
        header[offset] = (v and 0xFF).toByte()
        header[offset + 1] = ((v shr 8) and 0xFF).toByte()
        header[offset + 2] = ((v shr 16) and 0xFF).toByte()
        header[offset + 3] = ((v shr 24) and 0xFF).toByte()
    }
    fun putShort(offset: Int, v: Int) {
        header[offset] = (v and 0xFF).toByte()
        header[offset + 1] = ((v shr 8) and 0xFF).toByte()
    }
    "RIFF".toByteArray().copyInto(header, 0)
    putInt(4, 36 + pcm.size)
    "WAVE".toByteArray().copyInto(header, 8)
    "fmt ".toByteArray().copyInto(header, 12)
    putInt(16, 16)
    putShort(20, 1)
    putShort(22, channels)
    putInt(24, sampleRate)
    putInt(28, byteRate)
    putShort(32, blockAlign)
    putShort(34, bitsPerSample)
    "data".toByteArray().copyInto(header, 36)
    putInt(40, pcm.size)
    val out = ByteArray(44 + pcm.size)
    header.copyInto(out, 0)
    pcm.copyInto(out, 44)
    return out
}

/**
 * DeepSeek ASR：POST /v1/tools/asr（multipart 上传 WAV）。
 * 官方文档：file 参数，支持 16-bit PCM WAV。
 */
class DeepSeekAsr : AsrProvider {
    override suspend fun transcribe(pcm16k: ByteArray): String {
        val base = Config.s(Config.K_ASR_DS_BASE, "https://api.deepseek.com").trimEndEndSlash()
        val key = Config.s(Config.K_ASR_DS_KEY)
        if (key.isBlank()) throw HttpException(0, "DeepSeek ASR 未配置 API Key")
        val wav = pcmToWav(pcm16k)
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file", "audio.wav",
                wav.toRequestBody("audio/wav".toMediaType())
            )
            .build()
        val req = Request.Builder()
            .url("$base/v1/tools/asr")
            .header("Authorization", "Bearer $key")
            .post(body)
            .build()
        Http.execute(req).use { resp ->
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) throw HttpException(resp.code, text.take(600))
            val json = JSONObject(text)
            return json.optString("text", "")
        }
    }
}

/**
 * 火山引擎 豆包双向流式语音识别（sauc，2.0）。
 * 文档：wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async
 * 鉴权：X-Api-Key（新版控制台 API Key）+ X-Api-Resource-Id（2.0 小时版 volc.seedasr.sauc.duration）
 * 协议（对齐官方 protocol.py）：v3 二进制帧 [4B头][4B sequence*][4B payload大小][payload]，
 *       flags bit0=*带 sequence、bit1=最后一包、bit2=*带 event；请求侧首包 seq=1、
 *       音频块 seq 递增、末块 seq 取负；响应 payload 实测为未压缩 JSON。
 *       音频用 16k/16bit/mono 裸 PCM 直传，无需 WAV 头。
 */
class VolcanoAsr : AsrProvider {

    override suspend fun transcribe(pcm16k: ByteArray): String {
        val apiKey = Config.s(Config.K_ASR_VOL_TOKEN)       // API Key（设置页·Access Token 框）
        val resourceId = Config.s(Config.K_ASR_VOL_APPID)   // Resource ID（设置页·App ID 框）
            .ifBlank { "volc.seedasr.sauc.duration" }
        if (apiKey.isBlank()) throw HttpException(0, "火山 ASR 未配置 API Key")

        val reqId = UUID.randomUUID().toString()
        val firstPayload = JSONObject().apply {
            put("user", JSONObject().put("uid", "openaudio-assistant"))
            put("audio", JSONObject().apply {
                put("format", "pcm")      // 16k/16bit/mono 裸 PCM
                put("rate", 16000)
                put("bits", 16)
                put("channel", 1)
            })
            put("request", JSONObject().apply {
                put("model_name", "bigmodel")
                put("reqid", reqId)
                put("enable_itn", true)    // 数字规整
                put("enable_punc", true)    // 标点
                put("enable_ddc", true)     // 语义顺滑（去语气词）
            })
        }

        return withTimeoutOrNull(30_000) {
            suspendCancellableCoroutine { cont ->
                val request = Request.Builder()
                    .url("wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async")
                    .header("X-Api-Key", apiKey)
                    .header("X-Api-Resource-Id", resourceId)
                    .header("X-Api-Request-Id", reqId)
                    .build()

                lateinit var ws: WebSocket
                var finished = false
                var finalText: String? = null
                fun done(text: String?, error: String?) {
                    if (finished) return
                    finished = true
                    runCatching { ws.close(1000, "done") }
                    if (cont.isActive) {
                        if (error != null) cont.resumeWith(Result.failure(HttpException(0, error)))
                        else cont.resume(text ?: "")
                    }
                }

                ws = Http.client.newWebSocket(request, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        // 首包：full client request，POS_SEQUENCE，seq=1（官方 protocol.py 对齐）
                        webSocket.send(ByteString.of(*frame(0x1, 0x1, 1, firstPayload.toString().toByteArray())))
                        // 音频：200ms 切片（6400B），seq 从 2 递增；末块 flags=0x3 且 seq 取负
                        val chunk = 6400
                        var i = 0
                        var seq = 2
                        while (i < pcm16k.size) {
                            val end = minOf(i + chunk, pcm16k.size)
                            val last = end >= pcm16k.size
                            val s = if (last) -seq else seq
                            webSocket.send(ByteString.of(*frame(
                                0x2,
                                if (last) 0x3 else 0x1,
                                s,
                                pcm16k.copyOfRange(i, end)
                            )))
                            i = end
                            if (!last) seq++
                            if (i % 64000 == 0) Thread.sleep(20)   // 轻微节流，避免瞬时洪泛
                        }
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        val raw = bytes.toByteArray()
                        // 官方协议（protocol.py ResponseParser 对齐）：
                        // byte0 高4位=版本 低4位=头长(×4B)；byte1 高4位=消息类型 低4位=flags；
                        // byte2 高4位=序列化(1=JSON) 低4位=压缩(1=gzip)；
                        // flags bit0=payload 前4B 为 sequence、bit1=最后一包、bit2=payload 前4B 为 event
                        if (raw.size < 4) return
                        val headerSize = (raw[0].toInt() and 0x0F) * 4
                        val msgType = (raw[1].toInt() shr 4) and 0x0F
                        val flags = raw[1].toInt() and 0x0F
                        val serialization = (raw[2].toInt() shr 4) and 0x0F
                        val compression = raw[2].toInt() and 0x0F
                        var off = headerSize
                        var isLast = false
                        if ((flags and 0x01) != 0) {              // sequence 字段
                            if (raw.size < off + 4) return
                            off += 4
                        }
                        if ((flags and 0x02) != 0) isLast = true   // 最后一包
                        if ((flags and 0x04) != 0) {              // event 字段
                            if (raw.size < off + 4) return
                            off += 4
                        }
                        var payload = ByteArray(0)
                        when (msgType) {
                            0x09 -> {   // full server response：[4B payload 大小][payload]
                                if (raw.size < off + 4) return
                                val size = be32(raw, off)
                                off += 4
                                payload = raw.copyOfRange(off, minOf(off + size, raw.size))
                            }
                            0x0F -> {   // server error：[4B code][4B 大小][payload]
                                if (raw.size < off + 8) return
                                val code = be32(raw, off)
                                val size = be32(raw, off + 4)
                                off += 8
                                val body = raw.copyOfRange(off, minOf(off + size, raw.size))
                                val msg = String(
                                    if (compression == 0x01) runCatching { gunzip(body) }.getOrDefault(body) else body
                                )
                                done(null, "火山 ASR 协议错误 code=$code：${msg.take(150)}")
                                return
                            }
                            else -> return   // 其余类型（server ack 等）忽略
                        }
                        if (compression == 0x01 && payload.isNotEmpty()) {
                            payload = try {
                                gunzip(payload)
                            } catch (e: Exception) {
                                Log.w("VolcanoAsr", "gunzip 失败，忽略该帧: ${e.message}")
                                return
                            }
                        }
                        if (payload.isEmpty() || serialization != 0x01) {
                            if (isLast) done(finalText, null)
                            return
                        }
                        val json = try {
                            JSONObject(String(payload, Charsets.UTF_8))
                        } catch (e: Exception) {
                            // 单帧解析异常不致命：记日志继续等后续帧（断连/超时仍会兑底完成）
                            Log.w("VolcanoAsr", "帧 JSON 解析失败(忽略): ${e.message} payload=${String(payload).take(120)}")
                            if (isLast) done(finalText, null)
                            return
                        }
                        // 实测 payload 即结果对象本体：{"audio_info":..,"result":{"text":..}}，
                        // 连接确认为 {"result":{"additions":..}}；兼容文档示例的 payload_msg 包装
                        val resultObj = json.optJSONObject("payload_msg")?.optJSONObject("result")
                            ?: json.optJSONObject("result")
                        val text = resultObj?.optString("text", "") ?: ""
                        Log.d("VolcanoAsr", "帧 type=$msgType flags=$flags last=$isLast text=$text")
                        if (text.isNotEmpty()) finalText = text
                        if (isLast || json.optBoolean("is_last_package", false)) {
                            done(finalText, null)
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        done(null, "火山 ASR 连接失败: ${t.message?.take(120)}${response?.let { " (HTTP ${it.code})" } ?: ""}")
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        // 服务端推完全部识别结果后主动关闭连接 = 识别正常完成
                        done(finalText, null)
                    }
                })

                cont.invokeOnCancellation { runCatching { ws.cancel() } }
            }
        } ?: throw HttpException(0, "火山 ASR 识别超时（30 秒）")
    }

    /** v3 二进制帧：[4B头][4B sequence][4B gzip后大小][gzip payload] */
    private fun frame(msgType: Int, flags: Int, seq: Int, data: ByteArray): ByteArray {
        val gz = gzip(data)
        val out = ByteArray(12 + gz.size)
        out[0] = 0x11                                  // version 1 | header size 1(×4B)
        out[1] = ((msgType shl 4) or flags).toByte()   // message type + flags
        out[2] = ((0x1 shl 4) or 0x1).toByte()         // serialization JSON + compression gzip
        out[3] = 0
        out[4] = ((seq shr 24) and 0xFF).toByte()
        out[5] = ((seq shr 16) and 0xFF).toByte()
        out[6] = ((seq shr 8) and 0xFF).toByte()
        out[7] = (seq and 0xFF).toByte()
        out[8] = ((gz.size shr 24) and 0xFF).toByte()
        out[9] = ((gz.size shr 16) and 0xFF).toByte()
        out[10] = ((gz.size shr 8) and 0xFF).toByte()
        out[11] = (gz.size and 0xFF).toByte()
        gz.copyInto(out, 12)
        return out
    }

    /** 大端 4 字节整数（带符号读法，同官方 struct.unpack('>i')） */
    private fun be32(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
                ((b[off + 1].toInt() and 0xFF) shl 16) or
                ((b[off + 2].toInt() and 0xFF) shl 8) or
                (b[off + 3].toInt() and 0xFF)

    private fun gzip(data: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(data) }
        return bos.toByteArray()
    }

    private fun gunzip(data: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(data)).use { it.readBytes() }
}

/**
 * OpenAI 兼容 ASR（/audio/transcriptions，Whisper 系）。
 * 适用于 OpenAI、硅基流动等任何兼容端点。
 */
class OpenAiAsr : AsrProvider {
    override suspend fun transcribe(pcm16k: ByteArray): String {
        val base = Config.s(Config.K_ASR_OA_BASE, "https://api.openai.com/v1").trimEndEndSlash()
        val key = Config.s(Config.K_ASR_OA_KEY)
        val model = Config.s(Config.K_ASR_OA_MODEL, "whisper-1")
        if (key.isBlank()) throw HttpException(0, "OpenAI 兼容 ASR 未配置 API Key")
        val wav = pcmToWav(pcm16k)
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "audio.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", model)
            .build()
        val req = Request.Builder()
            .url("$base/audio/transcriptions")
            .header("Authorization", "Bearer $key")
            .post(body)
            .build()
        Http.execute(req).use { resp ->
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) throw HttpException(resp.code, text.take(600))
            return JSONObject(text).optString("text", "")
        }
    }
}

object AsrFactory {
    fun create(): AsrProvider = when (Config.asrProvider) {
        Config.ASR_VOLCANO -> VolcanoAsr()
        Config.ASR_OPENAI -> OpenAiAsr()
        else -> DeepSeekAsr()
    }
}

internal fun String.trimEndEndSlash(): String =
    if (endsWith("/")) substring(0, length - 1) else this
