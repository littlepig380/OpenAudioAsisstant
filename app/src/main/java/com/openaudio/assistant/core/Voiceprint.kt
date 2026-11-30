package com.openaudio.assistant.core

import android.content.Context
import com.openaudio.assistant.core.AppLog as Log
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingManager
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * 声纹引擎（唤醒门禁·多档案）：
 *  - 模型：assets/speaker/sv.onnx（3D-Speaker CAM++ zh-cn 16k，约 27MB，嵌入 512 维）
 *  - 档案：filesDir/voiceprints/<名字>.bin，每个档案存 3 句样本嵌入（count+dim+floats）；
 *    名字即档案名，重名录入=覆盖更新；旧版单档案 voiceprint.bin 自动迁移为「主人」
 *  - 校验：唤醒命中后对最近音频提嵌入，Manager.search 找最相似档案，
 *    相似度 ≥ 阈值即放行（日志带命中的档案名）；一个都没有/引擎异常时放行保可用
 *  - 门禁三条件：开关开启（voiceprint.enabled）+ 至少一个档案 + 引擎就绪
 *  - 线程安全：服务工作线程（校验）与设置页（录入）共用，方法级同步
 */
object Voiceprint {

    private const val TAG = "Voiceprint"
    private const val MODEL = "speaker/sv.onnx"
    private const val DIR = "voiceprints"             // 多档案目录
    private const val LEGACY_FILE = "voiceprint.bin"  // 旧单档案（迁移源）
    private const val LEGACY_NAME = "主人"            // 旧档案迁移后的档案名

    private var extractor: SpeakerEmbeddingExtractor? = null
    private var manager: SpeakerEmbeddingManager? = null
    private var appCtx: Context? = null

    /** 已注册进 Manager 的档案名（refresh 时先全卸再重挂用） */
    private val registered = mutableSetOf<String>()

    /** 声纹档案目录 */
    private fun dir(ctx: Context): File =
        File(ctx.applicationContext.filesDir, DIR)

    /** 档案名合法性：1~12 位中文/字母/数字/下划线/间隔号 */
    fun validName(name: String): Boolean =
        name.length in 1..12 && name.matches(Regex("^[\\u4e00-\\u9fa5A-Za-z0-9_·]+$"))

    /** 已录入的声纹档案名列表（磁盘为准） */
    fun list(context: Context): List<String> {
        val d = dir(context)
        if (!d.exists() || !d.isDirectory) return emptyList()
        return d.listFiles { f -> f.isFile && f.name.endsWith(".bin") }
            ?.map { f -> f.name.removeSuffix(".bin") }
            ?.sorted()
            ?: emptyList()
    }

    /** 是否已录入（至少一个档案） */
    fun enrolled(context: Context): Boolean = list(context).isNotEmpty()

    /** 懒加载引擎并注册已存声纹；成功返回 true（幂等，重复调用只初始化一次） */
    @Synchronized
    fun prepare(context: Context): Boolean {
        extractor?.let { return true }
        return try {
            val ex = SpeakerEmbeddingExtractor(
                context.assets,
                SpeakerEmbeddingExtractorConfig(
                    model = MODEL, numThreads = 2, debug = false, provider = "cpu"
                )
            )
            extractor = ex
            manager = SpeakerEmbeddingManager(ex.dim())
            appCtx = context.applicationContext
            refresh()
            Log.i(TAG, "声纹引擎就绪 dim=${ex.dim()}")
            true
        } catch (e: Throwable) {
            Log.e(TAG, "声纹引擎初始化失败: ${e.message}")
            extractor = null
            false
        }
    }

    /** 重读磁盘声纹 → 先卸载旧注册再全量重挂（增删档案后调用；模型常驻不重复加载） */
    @Synchronized
    fun refresh() {
        val m = manager ?: return
        val ctx = appCtx ?: return
        migrateLegacyIfNeeded(ctx)
        // 全卸旧注册（Manager 无 clear API，逐个 remove）
        registered.forEach { n ->
            try { m.remove(n) } catch (e: Throwable) {}
        }
        registered.clear()
        // 重挂全部档案
        list(ctx).forEach { n ->
            load(ctx, n)?.let { vecs ->
                if (m.add(n, vecs)) registered.add(n)
            }
        }
        Log.d(TAG, "声纹档案已注册：${registered.joinToString()}")
    }

    /** 旧版单档案 → 迁移为「主人」档案（一次性，不丢已录入数据） */
    private fun migrateLegacyIfNeeded(ctx: Context) {
        try {
            val legacy = File(ctx.filesDir, LEGACY_FILE)
            if (!legacy.exists()) return
            val d = dir(ctx)
            if (!d.exists()) d.mkdirs()
            val target = File(d, "$LEGACY_NAME.bin")
            if (target.exists()) target.delete()
            if (legacy.renameTo(target)) {
                Log.i(TAG, "旧声纹档案已迁移为「$LEGACY_NAME」")
            }
        } catch (e: Exception) {
            Log.e(TAG, "旧档案迁移失败: ${e.message}")
        }
    }

    /** 门禁是否参与本次判定：开关开启 + 有档案 + 引擎就绪（每次命中时查询） */
    fun gateActive(): Boolean {
        if (!Config.voiceprintEnabled()) return false
        if (extractor == null || manager == null) return false
        return registered.isNotEmpty()
    }

    /**
     * 16k mono PCM → 嵌入向量。
     * compute() 逐段返回嵌入（isReady 推进），各段取平均；若为单次整体计算语义则直接用。
     */
    @Synchronized
    fun embed(pcm16: ByteArray): FloatArray? {
        val ex = extractor ?: return null
        if (pcm16.size < 16000) return null          // 少于 0.5s 无有效语音
        val n = pcm16.size / 2
        val f = FloatArray(n)
        for (i in 0 until n) {
            f[i] = (((pcm16[2 * i].toInt() and 0xFF) or (pcm16[2 * i + 1].toInt() shl 8)).toShort()) / 32768f
        }
        return try {
            val stream = ex.createStream()
            stream.acceptWaveform(f, 16000)
            stream.acceptWaveform(FloatArray(4800), 16000)   // 0.3s 尾垫：末帧可出
            stream.inputFinished()
            val vectors = ArrayList<FloatArray>()
            var guard = 0
            while (ex.isReady(stream) && guard++ < 128) {
                val v = ex.compute(stream)
                if (v.isEmpty()) break
                vectors.add(v)
            }
            if (vectors.isEmpty()) {
                val v = ex.compute(stream)            // 单次整体计算语义兜底
                if (v.isNotEmpty()) vectors.add(v)
            }
            stream.release()
            if (vectors.isEmpty()) return null
            val dim = vectors[0].size
            val avg = FloatArray(dim)
            vectors.forEach { v -> for (i in 0 until dim) avg[i] += v[i] }
            for (i in 0 until dim) avg[i] /= vectors.size
            avg
        } catch (e: Throwable) {
            Log.e(TAG, "嵌入提取失败: ${e.message}")
            null
        }
    }

    /** 录入指定档案：3 句样本逐条提嵌入 → 样本间两两互验过滤（防差样本污染档案）
     *  → 存盘并注册（≥2 条有效才算成功；重名覆盖） */
    @Synchronized
    fun enroll(context: Context, name: String, samples: List<ByteArray>): Boolean {
        if (!validName(name)) return false
        if (!prepare(context)) return false
        val ctx = context.applicationContext
        val vectors = samples.mapNotNull { embed(it) }
        if (vectors.size < 2) {
            Log.e(TAG, "有效样本不足：${vectors.size}/${samples.size}")
            return false
        }
        // 质量门槛：两两互验相似度 ≥ 0.55 才保留（同一人说三句唤醒词，互验必高；
        // 混入杂音/半句的样本互验低，剔除后不足 2 条则录入失败）
        val kept = ArrayList<FloatArray>()
        for (v in vectors) {
            val ok = kept.all { cosine(v, it) >= 0.55f }
            if (ok) kept.add(v) else Log.w(TAG, "剔除低质量样本（与其他句相似度过低）")
        }
        if (kept.size < 2) {
            Log.e(TAG, "样本质量过滤后不足 2 条（${kept.size}），请重录")
            return false
        }
        if (!save(ctx, name, kept.toTypedArray())) return false
        refresh()
        Log.i(TAG, "声纹「$name」录入完成：${kept.size} 条样本（过滤 ${vectors.size - kept.size} 条）")
        return true
    }

    /** 校验结果：best=最高相似度（-1=未比对，如引擎未就绪放行）；name=最相似档案 */
    data class VerifyResult(val ok: Boolean, val best: Float, val name: String)

    /** 校验一段 16k mono PCM 是否为任一已录入者；引擎/档案异常时放行并记日志。
     *  相似度用 App 自算余弦（比 Manager.search 多拿到实际分数，便于日志与阈值调优）：
     *  与各档案的样本逐一比对取最高分；≥ 主阈值过；未过但 ≥ 宽容档（th - 0.10）也过——
     *  命中瞬间的音频常为残句（尾音/半句），嵌入与全句样本相似度天然略低，硬卡单一阈值是难唤醒根因之一 */
    fun verifyEx(pcm16: ByteArray): VerifyResult {
        val m = manager
        if (m == null || extractor == null) {
            Log.w(TAG, "声纹引擎未就绪，放行")
            return VerifyResult(true, -1f, "")
        }
        if (registered.isEmpty()) {
            Log.w(TAG, "无声纹档案，放行")
            return VerifyResult(true, -1f, "")
        }
        val emb = embed(pcm16) ?: run {
            Log.w(TAG, "嵌入提取失败，放行")
            return VerifyResult(true, -1f, "")
        }
        val th = Config.voiceprintThreshold()
        val lenient = th - 0.10f
        return try {
            var best = -1f
            var bestName = ""
            for (name in registered) {
                val vecs = load(appCtx!!, name) ?: continue
                for (v in vecs) {
                    val s = cosine(emb, v)
                    if (s > best) {
                        best = s
                        bestName = name
                    }
                }
            }
            val ok = best >= th || best >= lenient && best >= 0.45f   // 宽容档不得低于绝对下限 0.45
            Log.i(TAG, "声纹校验 ok=$ok best=$best(${bestName}) threshold=$th lenient=$lenient")
            VerifyResult(ok, best, bestName)
        } catch (e: Throwable) {
            Log.e(TAG, "verify 异常，放行: ${e.message}")
            VerifyResult(true, -1f, "")
        }
    }

    /** 兼容旧调用：仅返回过/不过 */
    fun verify(pcm16: ByteArray): Boolean = verifyEx(pcm16).ok

    /** 余弦相似度 */
    private fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val d = kotlin.math.sqrt(na) * kotlin.math.sqrt(nb)
        return if (d <= 0f) -1f else dot / d
    }

    /** 删除指定档案（删后无档案时门禁自动失效——由 UI 层同步关开关） */
    @Synchronized
    fun remove(context: Context, name: String) {
        if (!validName(name)) return
        File(dir(context), "$name.bin").delete()
        refresh()
        Log.i(TAG, "声纹「$name」已删除")
    }

    // ---- 文件存储：count + dim + count×dim floats ----

    private fun save(ctx: Context, name: String, vectors: Array<FloatArray>): Boolean {
        return try {
            val d = dir(ctx)
            if (!d.exists()) d.mkdirs()
            DataOutputStream(File(d, "$name.bin").outputStream()).use { o ->
                o.writeInt(vectors.size)
                o.writeInt(vectors[0].size)
                vectors.forEach { v -> v.forEach { o.writeFloat(it) } }
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "声纹保存失败: ${e.message}")
            false
        }
    }

    private fun load(ctx: Context, name: String): Array<FloatArray>? {
        return try {
            val f = File(dir(ctx), "$name.bin")
            if (!f.exists()) return null
            DataInputStream(f.inputStream()).use { d ->
                val count = d.readInt()
                val dim = d.readInt()
                if (count !in 1..64 || dim !in 64..4096) return null
                Array(count) { FloatArray(dim) { d.readFloat() } }
            }
        } catch (e: Exception) {
            null
        }
    }
}
