package com.openaudio.assistant.core

import android.content.Context
import com.openaudio.assistant.core.AppLog as Log
import com.openaudio.assistant.providers.SystemTts
import com.openaudio.assistant.providers.TtsFactory
import java.io.File
import kotlin.random.Random

/**
 * 唤醒语音应答（替代原来的「滴」提示音）：
 *  - 唤醒词命中后，随机挑一句固定短语用当前 TTS 音色应答
 *  - 候选 = 预设 6 句勾选 + 用户自定义若干句（Config.wakeCustomPhrases，含各自启用状态）
 *  - 积极语调：合成前统一语调塑造（[positiveShape]——尾标点替换为感叹号），
 *    所有 TTS 引擎对感叹句都会自然上扬加能量；火山 2.0 模型更能从文本领会明快情绪。
 *    （官方情绪标签仅 VoiceChat 双流式支持，unidirectional HTTP 塞标签会被当正文念出，不可用）
 *  - 缓存策略：按「TTS 源 + 音色 + 启用内容集 + 语调版本」签名缓存 PCM 文件，每条短语只合成一次，
 *    后续唤醒直接读文件播放（零合成延迟、零 Token 消耗）；
 *    换 TTS 源/音色/增删勾选自定义/语调版本变化后签名变化，自动清空缓存重新生成。
 *    缓存文件名用短语内容 hash：自定义条目无固定下标，hash 键增删不错位
 *  - 系统 TTS（含未配 Key 自动回退）本地即时合成直接播，无需缓存
 *  - 合成/播放失败返回 false，调用方回退「滴」提示音
 */
object WakeVoice {

    private const val TAG = "WakeVoice"

    /** 两个网络 TTS 均输出 24kHz PCM */
    private const val SAMPLE_RATE = 24000

    /** 六句固定应答全集；实际启用集来自设置页勾选（另可叠加自定义句） */
    val PHRASES = listOf("我在我在", "我在你说", "在呢在呢", "叫我啥事", "有啥事", "找我啥事")

    /** 一条候选：缓存文件 key（预设 p<i> / 自定义 c<hash>）+ 短语内容 */
    private data class Phrase(val key: String, val text: String)

    /** 当前启用的应答语音（预设勾选 + 自定义启用） */
    private fun enabled(): List<Phrase> {
        val list = ArrayList<Phrase>()
        Config.wakePhrases().filter { it in PHRASES.indices }
            .forEach { list.add(Phrase("p$it", PHRASES[it])) }
        Config.wakeCustomPhrases().filter { it.second }
            .forEach { list.add(Phrase("c${kotlin.math.abs(it.first.hashCode())}", it.first)) }
        return list
    }

    /** 语调版本标记：变化即清空旧缓存重合成（积极语调上线 = v2，旧平淡语气缓存全部重建） */
    private const val TONE_VERSION = "tone2"

    /** 语调塑造：去尾部标点 → 感叹号。中文 TTS 对「！」普遍上扬加能量，
     *  不含可被念出的符号/文字，三家 provider（火山/DeepSeek/系统）通吃 */
    private fun positiveShape(text: String): String {
        val t = text.trim().trimEnd('。', '！', '？', '!', '?', '，', ',', '、', '~', '～')
        return t + "！"
    }

    /** TTS 源+音色+启用内容集+语调版本签名：任一变化即清缓存重新合成一次 */
    private fun enabledSignature() =
        enabled().joinToString(",") { it.text }.ifEmpty { "none" }

    fun signature(): String = when (Config.ttsProvider) {
        Config.TTS_VOLCANO ->
            "volcano|" + Config.s(Config.K_TTS_VOL_VOICE, "zh_female_tuanzi_uranus_bigtts") +
                    "|" + enabledSignature() + "|$TONE_VERSION"
        Config.TTS_DEEPSEEK ->
            "deepseek|" + Config.s(Config.K_TTS_DS_BASE).trimEnd('/') + "|" +
                    Config.s(Config.K_TTS_DS_VOICE, "stella") +
                    "|" + enabledSignature() + "|$TONE_VERSION"
        else -> "system|$TONE_VERSION"
    }

    private fun dir(ctx: Context): File =
        File(ctx.filesDir, "wake_voice").apply { if (!exists()) mkdirs() }

    private fun phraseFile(ctx: Context, key: String) = File(dir(ctx), "wake_$key.pcm")

    /** 签名变化（换 TTS 源/音色）→ 清空旧缓存，下次唤醒重新合成一次 */
    @Synchronized
    private fun syncSignature(ctx: Context, sig: String) {
        val f = File(dir(ctx), "signature.txt")
        val cur = if (f.exists()) f.readText().trim() else ""
        if (cur != sig) {
            dir(ctx).listFiles()?.forEach { it.delete() }
            f.writeText(sig)
            Log.d(TAG, "TTS 配置变化（$cur → $sig），唤醒应答缓存已重置")
        }
    }

    /**
     * 播放一句随机唤醒应答（应答播完才返回，之后开始聆听，避免回声进 ASR）。
     * @return true=已播放；false=失败（调用方回退「滴」提示音）
     */
    suspend fun play(ctx: Context): Boolean {
        val candidates = enabled()
        if (candidates.isEmpty()) return false
        val pick = candidates[Random.nextInt(candidates.size)]
        val key = pick.key
        val phrase = pick.text
        val shaped = positiveShape(phrase)   // 积极语调：感叹句上扬明快
        val tts = TtsFactory.create(ctx)

        // 系统 TTS：本地即时合成直接播，无需缓存
        if (tts is SystemTts) {
            return try {
                Log.d(TAG, "系统 TTS 直接播报唤醒应答 [$key]「$shaped」")
                Log.d(TAG, "wake playback requested source=system")
                tts.speak(shaped)
            } catch (e: Exception) {
                Log.e(TAG, "系统 TTS 播报失败：${e.message}")
                false
            }
        }

        val sig = signature()
        syncSignature(ctx, sig)
        val f = phraseFile(ctx, key)

        // 未缓存：合成一次（首次稍慢），随后后台把其余几句也补齐
        if (!f.exists() || f.length() == 0L) {
            val pcm = try {
                tts.synthesize(shaped) ?: return false
            } catch (e: Exception) {
                Log.e(TAG, "唤醒应答合成失败 [$key]「$shaped」: ${e.message}")
                return false
            }
            if (pcm.isEmpty()) return false
            writeAtomic(f, pcm)
            Log.d(TAG, "唤醒应答首次合成并缓存 [$key]「$shaped」 ${pcm.size}B")
            prefetchRemaining(ctx, sig, key)
        }

        val pcm = try {
            f.readBytes()
        } catch (e: Exception) {
            ByteArray(0)
        }
        if (pcm.isEmpty()) return false
        Log.d(TAG, "播放唤醒应答 [$key]「$phrase」 cache=${f.length()}B")
        Log.d(TAG, "wake playback requested source=cache")
        return AudioPlayer.playBlocking(pcm, SAMPLE_RATE)
    }

    /** 后台补齐其余「启用中」短语的缓存（每条只合成一次；失败静默，下次唤醒按需重试） */
    private fun prefetchRemaining(ctx: Context, sig: String, doneKey: String) {
        Thread {
            kotlinx.coroutines.runBlocking {
                val tts = TtsFactory.create(ctx)
                for (p in enabled()) {
                    if (p.key == doneKey) continue
                    if (signature() != sig) return@runBlocking   // 中途换配置，放弃本轮
                    val f = phraseFile(ctx, p.key)
                    if (f.exists() && f.length() > 0L) continue
                    try {
                        val pcm = tts.synthesize(positiveShape(p.text)) ?: return@runBlocking
                        if (pcm.isNotEmpty()) {
                            writeAtomic(f, pcm)
                            Log.d(TAG, "预生成唤醒应答 [$${p.key}]「${p.text}！」 ${pcm.size}B")
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "预生成失败 [${p.key}]：${e.message}")
                        return@runBlocking
                    }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /** 原子写（临时文件 + 重命名，防止中断留半截文件） */
    private fun writeAtomic(f: File, data: ByteArray) {
        try {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeBytes(data)
            if (!tmp.renameTo(f)) {
                f.writeBytes(data)
                tmp.delete()
            }
        } catch (e: Exception) {
            Log.e(TAG, "缓存写入失败：${e.message}")
        }
    }
}
