package com.openaudio.assistant.providers

import android.content.Context
import android.speech.tts.TextToSpeech
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.core.AudioPlayer
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

/**
 * 语音合成（TTS）Provider：播报文本，阻塞至播放完成。
 */
interface TtsProvider {
    /** 播报；返回 true 表示播报完成，false 表示被中断/失败 */
    suspend fun speak(text: String): Boolean

    /**
     * 只合成不播放，返回 PCM（24kHz/16bit/mono）；唤醒应答缓存用。
     * 不支持离线合成的实现（如系统 TTS）返回 null。
     */
    suspend fun synthesize(text: String): ByteArray? = null

    fun stop()
    fun release()
}

private fun sanitize(text: String): String {
    var t = text.replace(Regex("\\s+"), " ").trim()
    if (t.length > 500) t = t.substring(0, 500) + "…"
    return t
}

/**
 * DeepSeek TTS：POST /v1/tools/tts，返回音频流（PCM 24kHz 16bit mono）。
 */
class DeepSeekTts : TtsProvider {

    /** 只合成不播放：PCM 24kHz/16bit/mono（唤醒应答缓存用） */
    override suspend fun synthesize(text: String): ByteArray {
        val base = Config.s(Config.K_TTS_DS_BASE, "https://api.deepseek.com").trimEndEndSlash()
        val key = Config.s(Config.K_TTS_DS_KEY)
        val voice = Config.s(Config.K_TTS_DS_VOICE, "stella")
        if (key.isBlank()) throw HttpException(0, "DeepSeek TTS 未配置 API Key")

        val body = JSONObject().apply {
            put("text", sanitize(text))
            put("voice_id", voice)
            put("format", "pcm")
        }
        val bytes = Http.postBody(
            "$base/v1/tools/tts",
            mapOf("Authorization" to "Bearer $key"),
            Http.JSON_TYPE,
            body.toString().toByteArray()
        )
        if (bytes.isEmpty()) return ByteArray(0)
        // 兼容：若返回带 WAV 头则剥掉
        return if (bytes.size > 44 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF") {
            bytes.copyOfRange(44, bytes.size)
        } else bytes
    }

    override suspend fun speak(text: String): Boolean {
        val pcm = synthesize(text)
        if (pcm.isEmpty()) return false
        return AudioPlayer.playBlocking(pcm, 24000)
    }

    override fun stop() = AudioPlayer.stop()
    override fun release() {}
}

/**
 * 火山引擎·豆包语音合成大模型（v3 unidirectional HTTP 接口，JSON 流式响应）。
 * 鉴权：新版控制台 API Key（X-Api-Key + X-Api-Resource-Id）；兼容旧版 App ID + Access Token。
 * 音色版本自动映射资源 ID：2.0 音色(*_uranus_bigtts) → seed-tts-2.0；其余 → seed-tts-1.0。
 */
class VolcanoTts : TtsProvider {

    /** 只合成不播放：PCM 24kHz/16bit/mono（唤醒应答缓存用） */
    override suspend fun synthesize(text: String): ByteArray {
        val apiKey = Config.s(Config.K_TTS_VOL_KEY)
        val appId = Config.s(Config.K_TTS_VOL_APPID)
        val accessToken = Config.s(Config.K_TTS_VOL_TOKEN)
        if (apiKey.isBlank() && (appId.isBlank() || accessToken.isBlank()))
            throw HttpException(0, "火山 TTS 未配置 API Key")
        val voice = Config.s(Config.K_TTS_VOL_VOICE, "zh_female_tuanzi_uranus_bigtts")
        val resourceId = if (voice.endsWith("_uranus_bigtts") || voice.startsWith("ICL_uranus"))
            "seed-tts-2.0" else "seed-tts-1.0"

        val body = JSONObject().apply {
            put("user", JSONObject().put("uid", "openaudio-assistant"))
            put("req_params", JSONObject()
                .put("text", sanitize(text).take(280))
                .put("speaker", voice)
                .put("audio_params", JSONObject()
                    .put("format", "pcm")
                    .put("sample_rate", 24000)))
        }
        val headers = HashMap<String, String>().apply {
            put("Content-Type", "application/json")
            put("X-Api-Resource-Id", resourceId)
            put("X-Api-Request-Id", UUID.randomUUID().toString())
            if (apiKey.isNotBlank()) {
                put("X-Api-Key", apiKey)
            } else {
                put("X-Api-App-Id", appId)
                put("X-Api-Access-Key", accessToken)
            }
        }
        val raw = Http.postBody(
            "https://openspeech.bytedance.com/api/v3/tts/unidirectional",
            headers,
            Http.JSON_TYPE,
            body.toString().toByteArray()
        )
        return decodeJsonStream(raw) ?: ByteArray(0)
    }

    override suspend fun speak(text: String): Boolean {
        val pcm = synthesize(text)
        if (pcm.isEmpty()) return false
        return AudioPlayer.playBlocking(pcm, 24000)
    }

    /**
     * 解析 v3 响应：字节流中逐个提取 JSON 对象（括号平衡，不依赖换行），
     * code=0 的 data 为 base64 PCM 块，拼接全部；非 0 且非 20000000(成功结束) 抛错。
     */
    private fun decodeJsonStream(raw: ByteArray): ByteArray? {
        val text = String(raw, Charsets.UTF_8)
        val out = java.io.ByteArrayOutputStream()
        var depth = 0
        var start = -1
        var inStr = false
        var esc = false
        for (i in text.indices) {
            val c = text[i]
            if (inStr) {
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
                continue
            }
            when (c) {
                '"' -> inStr = true
                '{' -> {
                    if (depth == 0) start = i
                    depth++
                }
                '}' -> {
                    depth--
                    if (depth == 0 && start >= 0) {
                        val obj = try {
                            JSONObject(text.substring(start, i + 1))
                        } catch (e: Exception) { null }
                        if (obj != null) {
                            val code = obj.optInt("code", 0)
                            if (code != 0 && code != 20000000) {
                                val msg = obj.optString("message")
                                throw HttpException(code, "火山TTS $code $msg".take(200))
                            }
                            val b64 = obj.optString("data")
                            if (b64.isNotEmpty()) {
                                out.write(android.util.Base64.decode(b64, android.util.Base64.NO_WRAP))
                            }
                        }
                        start = -1
                    }
                }
            }
        }
        return out.toByteArray()
    }

    override fun stop() = AudioPlayer.stop()
    override fun release() {}
}

/**
 * 系统 TTS（免费兜底，离线可用）。
 */
class SystemTts(private val context: Context) : TtsProvider {
    private var tts: TextToSpeech? = null
    private var ready = false

    private fun ensureTts(): Boolean {
        if (tts == null) {
            tts = TextToSpeech(context) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) {
                    tts?.language = Locale.CHINA
                }
            }
            // 等待初始化
            val start = System.currentTimeMillis()
            while (!ready && System.currentTimeMillis() - start < 5000) {
                Thread.sleep(100)
            }
        }
        return ready
    }

    override suspend fun speak(text: String): Boolean {
        if (!ensureTts()) return false
        return suspendCancellableCoroutine { cont ->
            val id = UUID.randomUUID().toString()
            tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == id && cont.isActive) cont.resume(true)
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == id && cont.isActive) cont.resume(false)
                }
            })
            val params = android.os.Bundle()
            params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            val result = tts?.speak(sanitize(text), TextToSpeech.QUEUE_FLUSH, params, id) ?: -1
            if (result != TextToSpeech.SUCCESS && cont.isActive) cont.resume(false)
        }
    }

    override fun stop() {
        tts?.stop()
    }

    override fun release() {
        tts?.shutdown()
        tts = null
        ready = false
    }
}

object TtsFactory {
    fun create(context: Context): TtsProvider {
        if (Config.ttsProvider == Config.TTS_VOLCANO) {
            // 未配置 Key（且无旧版 AppId/Token）时回退系统 TTS，保证助手不哑
            val hasKey = Config.s(Config.K_TTS_VOL_KEY).isNotBlank()
            val hasLegacy = Config.s(Config.K_TTS_VOL_APPID).isNotBlank() &&
                    Config.s(Config.K_TTS_VOL_TOKEN).isNotBlank()
            return if (hasKey || hasLegacy) VolcanoTts() else SystemTts(context)
        }
        return when (Config.ttsProvider) {
            Config.TTS_DEEPSEEK -> DeepSeekTts()
            else -> SystemTts(context)
        }
    }
}
