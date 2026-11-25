package com.openaudio.assistant.core

import android.content.Context
import android.util.Log
import com.openaudio.assistant.providers.SystemTts
import com.openaudio.assistant.providers.TtsFactory
import java.io.File
import kotlin.random.Random

/**
 * 唤醒语音应答（替代原来的「滴」提示音）：
 *  - 唤醒词命中后，随机挑一句固定短语用当前 TTS 音色应答
 *  - 缓存策略：按「TTS 源 + 音色」签名缓存 PCM 文件，每条短语只合成一次，
 *    后续唤醒直接读文件播放（零合成延迟、零 Token 消耗）；
 *    换 TTS 源或换音色后签名变化，自动清空缓存重新生成
 *  - 系统 TTS（含未配 Key 自动回退）本地即时合成直接播，无需缓存
 *  - 合成/播放失败返回 false，调用方回退「滴」提示音
 */
object WakeVoice {

    private const val TAG = "WakeVoice"

    /** 两个网络 TTS 均输出 24kHz PCM */
    private const val SAMPLE_RATE = 24000

    /** 六句固定应答全集；实际启用集来自设置页勾选 */
    val PHRASES = listOf("我在我在", "我在你说", "在呢在呢", "叫我啥事", "有啥事", "找我啥事")

    /** 当前启用的应答语音（下标→内容），来自设置页勾选；越界过滤 */
    private fun enabled(): List<Pair<Int, String>> =
        Config.wakePhrases().filter { it in PHRASES.indices }.map { it to PHRASES[it] }

    /** TTS 源+音色+启用语音集签名：任一变化即清缓存重新合成一次 */
    fun signature(): String = when (Config.ttsProvider) {
        Config.TTS_VOLCANO ->
            "volcano|" + Config.s(Config.K_TTS_VOL_VOICE, "zh_female_tuanzi_uranus_bigtts") +
                    "|" + Config.wakePhrases().joinToString(",")
        Config.TTS_DEEPSEEK ->
            "deepseek|" + Config.s(Config.K_TTS_DS_BASE).trimEnd('/') + "|" +
                    Config.s(Config.K_TTS_DS_VOICE, "stella") +
                    "|" + Config.wakePhrases().joinToString(",")
        else -> "system"
    }

    private fun dir(ctx: Context): File =
        File(ctx.filesDir, "wake_voice").apply { if (!exists()) mkdirs() }

    private fun phraseFile(ctx: Context, idx: Int) = File(dir(ctx), "wake_$idx.pcm")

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
        val idx = pick.first
        val phrase = pick.second
        val tts = TtsFactory.create(ctx)

        // 系统 TTS：本地即时合成直接播，无需缓存
        if (tts is SystemTts) {
            return try {
                Log.d(TAG, "系统 TTS 直接播报唤醒应答 [$idx]「$phrase」")
                tts.speak(phrase)
            } catch (e: Exception) {
                Log.e(TAG, "系统 TTS 播报失败：${e.message}")
                false
            }
        }

        val sig = signature()
        syncSignature(ctx, sig)
        val f = phraseFile(ctx, idx)

        // 未缓存：合成一次（首次稍慢），随后后台把其余几句也补齐
        if (!f.exists() || f.length() == 0L) {
            val pcm = try {
                tts.synthesize(phrase) ?: return false
            } catch (e: Exception) {
                Log.e(TAG, "唤醒应答合成失败 [$idx]「$phrase」: ${e.message}")
                return false
            }
            if (pcm.isEmpty()) return false
            writeAtomic(f, pcm)
            Log.d(TAG, "唤醒应答首次合成并缓存 [$idx]「$phrase」 ${pcm.size}B")
            prefetchRemaining(ctx, sig, idx)
        }

        val pcm = try {
            f.readBytes()
        } catch (e: Exception) {
            ByteArray(0)
        }
        if (pcm.isEmpty()) return false
        Log.d(TAG, "播放唤醒应答 [$idx]「$phrase」 cache=${f.length()}B")
        return AudioPlayer.playBlocking(pcm, SAMPLE_RATE)
    }

    /** 后台补齐其余「启用中」短语的缓存（每条只合成一次；失败静默，下次唤醒按需重试） */
    private fun prefetchRemaining(ctx: Context, sig: String, doneIdx: Int) {
        Thread {
            kotlinx.coroutines.runBlocking {
                val tts = TtsFactory.create(ctx)
                for (i in Config.wakePhrases().filter { it in PHRASES.indices }) {
                    if (i == doneIdx) continue
                    if (signature() != sig) return@runBlocking   // 中途换配置，放弃本轮
                    val f = phraseFile(ctx, i)
                    if (f.exists() && f.length() > 0L) continue
                    try {
                        val pcm = tts.synthesize(PHRASES[i]) ?: return@runBlocking
                        if (pcm.isNotEmpty()) {
                            writeAtomic(f, pcm)
                            Log.d(TAG, "预生成唤醒应答 [$i]「${PHRASES[i]}」 ${pcm.size}B")
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "预生成失败 [$i]：${e.message}")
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
