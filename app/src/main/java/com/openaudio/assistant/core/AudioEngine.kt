package com.openaudio.assistant.core

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.Manifest
import kotlin.math.sqrt

/**
 * 音频引擎：
 *  - [Recorder]  麦克风采集（16kHz/16bit/单声道），监听与录音复用同一 AudioRecord
 *  - [AudioPlayer] 扬声器播放 PCM
 *  - [WakeDetector] 能量唤醒检测（息屏声控唤醒；KWS 唤醒词引擎接入点预留在 M2 迭代）
 */

/** 麦克风采集器 */
class Recorder(private val sampleRate: Int = 16000) {

    /** 每帧 40ms：16000 * 0.04 * 2 = 1280 字节 */
    val frameBytes = 1280

    private var record: AudioRecord? = null

    /** 启动采集（需已授予 RECORD_AUDIO 权限） */
    @SuppressLint("MissingPermission")
    fun start(ctx: Context): Boolean {
        if (!hasMicPermission(ctx)) return false
        stop()
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf, frameBytes * 4)
        val r = AudioRecord(
            MediaRecorder.AudioSource.MIC, sampleRate,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize
        )
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            r.release()
            return false
        }
        r.startRecording()
        record = r
        return true
    }

    /**
     * 阻塞读一帧（40ms）。返回 false 表示采集已停止。
     */
    fun readFrame(outFrame: ByteArray): Boolean {
        val r = record ?: return false
        var off = 0
        while (off < frameBytes) {
            val n = r.read(outFrame, off, frameBytes - off)
            if (n <= 0) return false
            off += n
        }
        return true
    }

    /** 计算 RMS（用于音量指示与唤醒判定） */
    fun rms(buf: ByteArray, len: Int = buf.size): Int {
        var sum = 0.0
        var i = 0
        while (i + 1 < len) {
            val s = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).toShort()
            sum += (s.toDouble() * s.toDouble())
            i += 2
        }
        val frames = (len / 2).coerceAtLeast(1)
        return sqrt(sum / frames).toInt().coerceAtLeast(0)
    }

    fun stop() {
        try {
            record?.let {
                if (it.state == AudioRecord.STATE_INITIALIZED) it.stop()
                it.release()
            }
        } catch (e: Exception) {
            // 忽略释放异常
        }
        record = null
    }
}

fun hasMicPermission(ctx: Context): Boolean =
    ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/**
 * 录一句话：等待开始说话 → 收集 → 尾部静音断句。
 *
 * @param maxLeadMs      前导静音最长等待（无人说话则返回 null）
 * @param tailSilenceMs  结束判定：连续静音时长
 * @param maxMs          单句最长时长
 * @param isCancelled    取消信号
 * @param onRms          每帧音量回调
 * @return PCM 字节（16k/16bit/mono）；取消/超时返回 null
 */
fun Recorder.recordUtterance(
    maxLeadMs: Long = 6000,
    tailSilenceMs: Long = 800,
    maxMs: Long = 15000,
    isCancelled: () -> Boolean = { false },
    onRms: (Int) -> Unit = {}
): ByteArray? {
    val frameMs = 40L
    val silenceThreshold = 450          // 静音判定阈值（RMS）
    var leadMs = 0L
    var totalMs = 0L
    var tailMs = 0L
    var started = false
    val chunks = ArrayList<ByteArray>(256)
    val f = ByteArray(frameBytes)

    while (!isCancelled()) {
        if (!readFrame(f)) return null
        val level = rms(f)
        onRms(level)

        if (!started) {
            leadMs += frameMs
            if (level > silenceThreshold) {
                started = true
                chunks.add(f.copyOf())
                totalMs = frameMs
            } else if (leadMs >= maxLeadMs) {
                return null              // 一直没有人说话
            }
        } else {
            totalMs += frameMs
            chunks.add(f.copyOf())
            if (level > silenceThreshold) {
                tailMs = 0
            } else {
                tailMs += frameMs
                if (tailMs >= tailSilenceMs) break
            }
            if (totalMs >= maxMs) break
        }
    }
    if (!started || chunks.isEmpty()) return null
    val total = chunks.sumOf { it.size }
    val out = ByteArray(total)
    var pos = 0
    for (c in chunks) {
        c.copyInto(out, pos)
        pos += c.size
    }
    return out
}

/** 能量唤醒检测：连续 N 帧 RMS 超阈值 → 判定唤醒 */
class WakeDetector(private val threshold: Int, private val minFrames: Int = 15) {
    private var loud = 0

    /** @return true 表示触发唤醒 */
    fun onRms(rms: Int): Boolean {
        if (rms > threshold) {
            loud++
            if (loud >= minFrames) {
                loud = 0
                return true
            }
        } else {
            if (loud > 0) loud--
        }
        return false
    }
}

/** 扬声器播放（单例，TTS 播报统一出口） */
object AudioPlayer {
    @Volatile private var stopped = false
    @Volatile private var track: AudioTrack? = null

    /** 阻塞播放 PCM（16bit/mono/任意采样率）；中途 [stop] 返回 false */
    fun playBlocking(pcm: ByteArray, sampleRate: Int): Boolean {
        stopped = false
        if (pcm.isEmpty()) return true
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val track = AudioTrack(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
            AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
            maxOf(minBuf, 16384),
            AudioTrack.MODE_STREAM,
            android.media.AudioManager.AUDIO_SESSION_ID_GENERATE
        )
        this.track = track
        try {
            track.play()
            // 分块流式写入
            var written = 0
            val chunk = 8192
            while (written < pcm.size && !stopped) {
                val len = minOf(chunk, pcm.size - written)
                val n = track.write(pcm, written, len)
                if (n <= 0) return false
                written += n
            }
            if (stopped) return false
            // 等待播放完成
            while (track.playbackHeadPosition < (written / 2) && !stopped) {
                Thread.sleep(40)
            }
            return !stopped
        } catch (e: Exception) {
            return false
        } finally {
            try {
                track.stop()
                track.release()
            } catch (e: Exception) {
            }
            this.track = null
        }
    }

    fun stop() {
        stopped = true
        try {
            track?.pause()
        } catch (e: Exception) {
        }
    }
}
