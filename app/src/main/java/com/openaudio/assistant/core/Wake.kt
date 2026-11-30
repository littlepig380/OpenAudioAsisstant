package com.openaudio.assistant.core

import android.content.Context
import com.openaudio.assistant.core.AppLog as Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.BufferedReader

/**
 * 唤醒引擎层：
 *  - [Pinyin]      汉字 → 数字声调拼音（assets/pinyin_table.txt，20892 字多音全存）
 *  - [KeywordsGen] 数字拼音 → sherpa keywords 行（声母/带调韵母分列，如 "y òu z ǐ @柚子"）
 *  - [KwsWakeEngine]   sherpa-onnx 唤醒词引擎（可设置任意中文唤醒词）
 *  - [EnergyWakeEngine] 能量唤醒兜底（M1 行为）
 */

/** 汉字 → 数字拼音表（懒加载，进程级单例） */
object Pinyin {
    private var table: HashMap<Char, List<String>>? = null

    @Synchronized
    private fun load(context: Context): HashMap<Char, List<String>> {
        table?.let { return it }
        val map = HashMap<Char, List<String>>(24000)
        try {
            context.assets.open("pinyin_table.txt").bufferedReader().use { reader: BufferedReader ->
                var line = reader.readLine()
                while (line != null) {
                    if (line.length >= 3 && line[1] == '=') {
                        val ch = line[0]
                        val reads = line.substring(2).split(',')
                        if (reads.isNotEmpty()) map[ch] = reads
                    }
                    line = reader.readLine()
                }
            }
        } catch (e: Exception) {
            Log.e("Pinyin", "拼音表加载失败: ${e.message}")
        }
        table = map
        return map
    }

    /** 汉字串 → 数字拼音序列（每字取第一读音）；含无法识别的字符返回 null */
    fun toNumbers(context: Context, text: String): List<String>? {
        val t = load(context)
        val out = ArrayList<String>(text.length)
        for (c in text) {
            val reads = t[c] ?: return null
            out.add(reads[0])
        }
        return out
    }

    /** 单个汉字 → 全部数字拼音读音（多音字全给；唤醒内容确认用）；表外字返回 null */
    fun readsOf(context: Context, c: Char): List<String>? = load(context)[c]
}

/** 数字拼音 → sherpa-onnx keywords 格式 */
object KeywordsGen {

    private val initials = arrayOf(
        "zh", "ch", "sh",
        "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h", "j", "q", "x", "r", "z", "c", "s", "y", "w"
    )

    private val toneMarks = mapOf(
        'a' to "āáǎà", 'o' to "ōóǒò", 'e' to "ēéěè", 'i' to "īíǐì", 'u' to "ūúǔù", 'ü' to "ǖǘǚǜ"
    )

    /** 单个数字拼音（如 xiao3）→ token 列表（如 [x, iǎo]） */
    fun tokenize(numPinyin: String): List<String> {
        if (numPinyin.isEmpty()) return emptyList()
        val digit = numPinyin.last()
        var letters = numPinyin.dropLast(1)

        var initial = ""
        var finalStr = letters
        for (ini in initials) {
            if (letters.startsWith(ini)) {
                initial = ini
                finalStr = letters.substring(ini.length)
                break
            }
        }
        // ü 规则：j/q/x/y 声母后 ü 写作 u；n/l 声母后保留 ü 形式
        if (finalStr.contains('v')) {
            finalStr = if (initial == "n" || initial == "l") {
                finalStr.replace('v', 'ü')
            } else {
                finalStr.replace('v', 'u')
            }
        }
        val tone = when (digit) {
            '1' -> 1; '2' -> 2; '3' -> 3; '4' -> 4; else -> 0
        }
        val finalToned = if (tone in 1..4) applyTone(finalStr, tone) else finalStr

        val out = ArrayList<String>(2)
        if (initial.isNotEmpty()) out.add(initial)
        if (finalToned.isNotEmpty()) out.add(finalToned)
        return out
    }

    /** 声调符号落位（标准拼音规则） */
    private fun applyTone(finalStr: String, tone: Int): String {
        val chars = finalStr.toCharArray()
        var pos = -1
        // 优先 a
        pos = chars.indexOfFirst { it == 'a' }
        // 其次 o / e
        if (pos < 0) pos = chars.indexOfFirst { it == 'o' }
        if (pos < 0) pos = chars.indexOfFirst { it == 'e' }
        // iu 调在 u；ui 调在 i
        if (pos < 0) {
            when {
                finalStr.endsWith("iu") -> pos = chars.size - 1
                finalStr.endsWith("ui") -> pos = chars.size - 2
                else -> pos = 0
            }
        }
        if (pos < 0 || pos >= chars.size) return finalStr
        val toned = toneMarks[chars[pos]]?.get(tone - 1) ?: return finalStr
        return String(chars, 0, pos) + toned + String(chars, pos + 1, chars.size - pos - 1)
    }

    /** 生成 keywords 预览（拼音序列，如 "x iǎo k āi x iǎo k āi"） */
    fun preview(context: Context, keyword: String): String {
        val nums = Pinyin.toNumbers(context, keyword) ?: return ""
        val tokens = ArrayList<String>()
        nums.forEach { tokens.addAll(tokenize(it)) }
        return tokens.joinToString(" ")
    }

    /** 生成完整 keywords 行："<tokens> @<显示文本>" */
    fun generateLine(context: Context, keyword: String): String {
        val p = preview(context, keyword)
        if (p.isBlank()) return ""
        return "$p @$keyword"
    }
}

/** 唤醒引擎统一接口：输入 40ms 的 16bit PCM 帧，命中时返回唤醒词文本 */
interface WakeEngine {
    /** 每帧处理；返回命中的关键词（或能量唤醒标记），null 未命中 */
    fun processFrame(pcm16: ByteArray, samples: Int): String?
    fun release()
}

/**
 * sherpa-onnx 唤醒词引擎（中文唤醒词，可任意设置）。
 * 模型打包在 assets/kws/（wenetspeech 3.3M int8，~4.5MB）。
 */
class KwsWakeEngine : WakeEngine {

    companion object {
        private const val TAG = "KwsWakeEngine"
    }

    private var kws: KeywordSpotter? = null
    private var stream: OnlineStream? = null
    private var floatBuf = FloatArray(640)
    private var frameCount = 0L

    /**
     * @param keyword 用户设置的唤醒词（汉字）。为空则使用内置 keywords.txt（小爱同学等，便于初验）。
     * @return 初始化是否成功
     */
    fun prepare(context: Context, keyword: String): Boolean {
        try {
            // 资产防御：keywords/tokens 资产若被外部污染（如非法裸行），
            // sherpa native 层会直接 abort 杀死整个进程且 Java 无法捕获。
            // 预读校验，非法则放弃 KWS 优雅回退能量唤醒（保住进程与对话能力）。
            if (!validateBuiltinKeywords(context)) {
                Log.e(TAG, "内置词表 kws/keywords.txt 校验失败（疑似被污染），回退能量唤醒")
                return false
            }
            val config = KeywordSpotterConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80, dither = 0f),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = "kws/encoder.onnx",
                        decoder = "kws/decoder.onnx",
                        joiner = "kws/joiner.int8.onnx"
                    ),
                    tokens = "kws/tokens.txt",
                    numThreads = 2,
                    modelType = "zipformer2"
                ),
                keywordsFile = "kws/keywords.txt",
                // 误唤醒调优：score 官方默认 1.0（1.5 会把模糊音往唤醒词上贴，误唤醒放大）；
                // threshold 越大越难命中：0.25(老模型过松)→0.5(新模型下漏唤醒)→0.4(当前平衡点)
                // 已抽到设置页「唤醒与待机」可调（0.1~0.9），保存后服务重启生效
                keywordsScore = 1.0f,
                keywordsThreshold = Config.kwsThreshold(),
                maxActivePaths = 4,
                numTrailingBlanks = 2
            )
            val k = KeywordSpotter(context.assets, config)
            // 唤醒词若已是 tokens 格式（含 @ 与空格）则直接使用
            val line = if (keyword.contains('@') && keyword.contains(' ')) {
                keyword
            } else {
                KeywordsGen.generateLine(context, keyword)
            }
            // 用户词行防御：tokens 部分不得含汉字（拼音表被污染时会生成非法 token，native 层 abort）
            if (line.isBlank() || !looksValidTokensLine(line)) {
                Log.e(TAG, "唤醒词 tokens 行非法（line=$line），回退能量唤醒")
                return false
            }
            val newStream = k.createStream(line)
            if (newStream.ptr == 0L) {
                Log.e(TAG, "createStream 失败（keywords 解析失败），line=$line")
                stream = k.createStream()   // 回退内置词表
            } else {
                stream = newStream
            }
            kws = k
            Log.d(TAG, "KWS 引擎就绪，唤醒词=$keyword line=$line modelType=zipformer2 score=${config.keywordsScore} threshold=${config.keywordsThreshold}")
            Log.d(TAG, "line hex=" + line.toByteArray(Charsets.UTF_8).joinToString(" ") { String.format("%02x", it) })
            return true
        } catch (e: Throwable) {
            Log.e(TAG, "KWS 初始化失败: ${e.message}")
            release()
            return false
        }
    }

    /** 校验内置 keywords.txt：每行须为 "<tokens> @<text>" 格式（允许空行与 # 注释） */
    private fun validateBuiltinKeywords(context: Context): Boolean {
        return try {
            context.assets.open("kws/keywords.txt").bufferedReader().useLines { seq ->
                seq.all { raw ->
                    val l = raw.trim()
                    l.isEmpty() || l.startsWith("#") ||
                            (l.contains('@') && l.substringBefore('@').trim().isNotEmpty())
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "读取内置词表失败: ${e.message}")
            false
        }
    }

    /** 校验 tokens 行：含 @，且 @ 前 tokens 不含汉字（防拼音表污染生成非法 token） */
    private fun looksValidTokensLine(line: String): Boolean {
        if (!line.contains('@')) return false
        val tokens = line.substringBefore('@').trim()
        if (tokens.isEmpty()) return false
        return !Regex("[\\u4e00-\\u9fff]").containsMatchIn(tokens)
    }

    /** 读取 assets 内置词表（多行 → "/" 连接） */
    private fun readBuiltinKeywords(context: Context): String {        return try {
            context.assets.open("kws/keywords.txt").bufferedReader().useLines { seq ->
                seq.map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                    .joinToString("/")
            }
        } catch (e: Exception) {
            ""
        }
    }

    override fun processFrame(pcm16: ByteArray, samples: Int): String? {
        val k = kws ?: return null
        val s = stream ?: return null
        if (floatBuf.size < samples) floatBuf = FloatArray(samples)
        var i = 0
        while (i < samples) {
            val v = ((pcm16[2 * i].toInt() and 0xFF) or (pcm16[2 * i + 1].toInt() shl 8)).toShort()
            floatBuf[i] = v / 32768f
            i++
        }
        try {
            // 注意：第二个参数是采样率（16000），不是样本数
            s.acceptWaveform(floatBuf, 16000)
            frameCount++
            var decodeCount = 0
            var guard = 0
            var hit: String? = null
            while (k.isReady(s) && guard < 64) {
                k.decode(s)
                decodeCount++
                guard++
                // 命中检测在 decode 循环内（对齐官方 demo）
                val kw = k.getResult(s).keyword
                if (kw.isNotBlank()) {
                    hit = kw
                    break
                }
            }
            if (frameCount % 250 == 0L) {   // 10s 心跳（原 1s 刷屏会把 logcat 关键证据挤出缓冲区）
                var maxAbs = 0f
                for (i in 0 until samples) {
                    val a = kotlin.math.abs(floatBuf[i])
                    if (a > maxAbs) maxAbs = a
                }
                Log.d(TAG, "listening... maxAmp=$maxAbs frames=$frameCount decodeCount=$decodeCount")
            }
            if (hit != null) {
                k.reset(s)
                return hit
            }
            val result = k.getResult(s)
            val kw = result?.keyword
            if (!kw.isNullOrEmpty()) {
                k.reset(s)
                return kw
            }
        } catch (e: Throwable) {
            Log.e(TAG, "processFrame 异常: ${e.message}")
        }
        return null
    }

    override fun release() {
        try {
            stream?.let { kws?.reset(it) }
        } catch (e: Exception) {
        }
        stream = null
        try {
            kws?.release()
        } catch (e: Exception) {
        }
        kws = null
    }
}

/** 能量唤醒（M1 行为兜底）：持续声音超过阈值即触发 */
class EnergyWakeEngine(private val threshold: Int) : WakeEngine {

    private var loud = 0
    private val minFrames = 15  // 约 600ms

    override fun processFrame(pcm16: ByteArray, samples: Int): String? {
        // 计算 RMS
        var sum = 0.0
        var i = 0
        val n = samples
        while (i < n) {
            val v = ((pcm16[2 * i].toInt() and 0xFF) or (pcm16[2 * i + 1].toInt() shl 8)).toShort()
            sum += v.toDouble() * v.toDouble()
            i++
        }
        val rms = kotlin.math.sqrt(sum / n.coerceAtLeast(1)).toInt()
        if (rms > threshold) {
            loud++
            if (loud >= minFrames) {
                loud = 0
                return "energy"
            }
        } else if (loud > 0) loud--
        return null
    }

    override fun release() {}
}
