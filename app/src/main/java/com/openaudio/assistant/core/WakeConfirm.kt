package com.openaudio.assistant.core

import android.content.Context
import com.openaudio.assistant.core.AppLog as Log
import com.openaudio.assistant.providers.AsrFactory
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException

/**
 * 唤醒内容二次确认（误唤醒防护第三层）：
 *  - KWS 命中后，将唤醒音频送云端 ASR 转文字，与声纹校验并行。
 *    与唤醒词做「无调拼音滑窗匹配」：文本中不含唤醒词 → 判为误唤醒，静默忽略
 *  - 匹配规则：滤掉非汉字；唤醒词与文本都转无调拼音；文本中任意连续窗口
 *    与唤醒词逐音节比对（多音字按全部读音集合匹配），唤醒词 ≥4 音节容忍 1 个错音
 *    （容忍 ASR 的轻微识别偏差，同时滤掉"有没有同学"这类模糊音）
 *  - fail-open：ASR 未配置/网络异常时放行（不因防护层牺牲可用性）；
 *    识别结果明确不含唤醒词才拦截
 */
object WakeConfirm {

    private const val TAG = "WakeConfirm"
    enum class Result { MATCH, MISMATCH, INCOMPLETE, UNKNOWN }

    /**
     * @param pcm16k 唤醒命中时刻的最近音频（16k/16bit/mono，环形展开后的顺序 PCM）
     * @return true=确认是唤醒词（或无法确认时放行）；false=明确不含唤醒词，应忽略本次唤醒
     */
    suspend fun confirm(ctx: Context, pcm16k: ByteArray): Boolean = check(ctx, pcm16k) != Result.MISMATCH

    suspend fun check(ctx: Context, pcm16k: ByteArray): Result {
        val kw = Config.wakeKeyword()
        val kwSyl = Pinyin.toNumbers(ctx, kw)?.map { stripTone(it) }
        if (kwSyl == null || kwSyl.size < 2) return Result.UNKNOWN
        return try {
            // 超时兑底（4s）：ASR 网络慢/挂时不卡死唤醒——防护层宁纵勿枉
            val text = withTimeoutOrNull(4000L) {
                AsrFactory.create().transcribe(pcm16k)
            } ?: run {
                Log.w(TAG, "ASR 确认超时（>4s），放行")
                return Result.UNKNOWN
            }
            val cjk = text.filter { it in '\u4e00'..'\u9fff' }
            Log.d(TAG, "内容确认：ASR=\"$text\" vs 唤醒词「$kw」")
            if (cjk.isEmpty()) {
                // 音频残缺/非语音（残句转写为空很常见）：宁可放过不可错杀，放行
                Log.i(TAG, "识别结果无汉字（音频残缺或非语音）")
                return Result.INCOMPLETE
            }
            // 文本 → 每字全读音集合（无调）；表外字记空集合（必错配一个音节）
            val sylSets = ArrayList<Set<String>>(cjk.length)
            for (c in cjk) {
                val reads = Pinyin.readsOf(ctx, c)
                sylSets.add(reads?.map { stripTone(it) }?.toSet() ?: emptySet())
            }
            val allowMiss = if (kwSyl.size >= 4) 1 else 0
            val hit = matchWindow(sylSets, kwSyl, allowMiss)
            if (hit) {
                Log.d(TAG, "内容确认命中唤醒词")
            } else {
                Log.i(TAG, "内容不含唤醒词，忽略本次唤醒（ASR=\"$text\"）")
            }
            if (hit) Result.MATCH else Result.MISMATCH
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "ASR 确认不可用（${e.message?.take(80)}），放行")
            Result.UNKNOWN
        }
    }

    /** 滑窗匹配：文本拼音集合序列中存在连续窗口，与唤醒词序列最多 allowMiss 个音节不匹配 */
    private fun matchWindow(sylSets: List<Set<String>>, kw: List<String>, allowMiss: Int): Boolean {
        val n = kw.size
        if (sylSets.size < n) return false
        for (start in 0..sylSets.size - n) {
            var miss = 0
            for (i in 0 until n) {
                if (kw[i] !in sylSets[start + i]) {
                    miss++
                    if (miss > allowMiss) break
                }
            }
            if (miss <= allowMiss) return true
        }
        return false
    }

    /** "you4" → "you"（去声调，只比音节） */
    private fun stripTone(numPinyin: String): String {
        val last = numPinyin.lastOrNull() ?: return numPinyin
        return if (last.isDigit()) numPinyin.dropLast(1) else numPinyin
    }
}
