package com.openaudio.assistant.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.openaudio.assistant.App
import com.openaudio.assistant.ClockCommand
import com.openaudio.assistant.MainActivity
import com.openaudio.assistant.R
import com.openaudio.assistant.core.AudioPlayer
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.core.Db
import com.openaudio.assistant.core.EnergyWakeEngine
import com.openaudio.assistant.core.KwsWakeEngine
import com.openaudio.assistant.core.Memory
import com.openaudio.assistant.core.Recorder
import com.openaudio.assistant.core.WakeEngine
import com.openaudio.assistant.core.WakeVoice
import com.openaudio.assistant.core.hasMicPermission
import com.openaudio.assistant.core.recordUtterance
import com.openaudio.assistant.providers.AsrFactory
import com.openaudio.assistant.providers.createLlm
import com.openaudio.assistant.providers.SystemTts
import com.openaudio.assistant.providers.TtsFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 常驻前台服务：整个语音助手的心脏。
 *
 * 状态机：IDLE（待机监听）→ LISTENING（聆听）→ THINKING（ASR+LLM）→ SPEAKING（TTS）→ 回 LISTENING
 * 待机时持有 PARTIAL_WAKE_LOCK 并持续采集麦克风：
 *  - 唤醒词模式：sherpa-onnx KWS 本地识别（可设置任意中文唤醒词）
 *  - 声音触发模式：能量检测（M1 行为）
 * 唤醒后进入持续多轮对话，静默 6 秒退出回待机。
 */
class AssistantService : Service() {

    enum class State { OFF, IDLE, LISTENING, THINKING, SPEAKING, ERROR }

    private var recorder: Recorder? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var workThread: Thread? = null
    private var running = false

    @Volatile private var sessionRequested = false
    @Volatile private var stopSession = false

    // ---------------- 生命周期 ----------------

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START, null -> startWork()
            ACTION_START_SESSION -> {
                startWork()
                sessionRequested = true
            }
            ACTION_STOP_SESSION -> {
                stopSession = true
                AudioPlayer.stop()
            }
            ACTION_RESTART -> {
                stopWork()
                startWork()
            }
            ACTION_STOP -> {
                stopWork()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    private fun startWork() {
        if (running) return
        if (!hasMicPermission(this)) {
            setState(State.ERROR, "缺少麦克风权限，请打开 App 授权")
            return
        }
        running = true
        // 记住用户已启用过服务：供 MainActivity 打开时自动恢复驻守（K_SERVICE_STARTED）
        Config.putB(Config.K_SERVICE_STARTED, true)

        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenAudio:assistant").apply {
            setReferenceCounted(false)
            acquire()
        }

        val notification = buildNotification("待机中 · ${Config.wakeKeyword()}")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTI_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTI_ID, notification)
        }

        setState(State.IDLE)
        // 后台预取 IP 城市定位（缓存有效则跳过；不阻塞服务启动）
        com.openaudio.assistant.providers.LocationProvider.prefetchAsync()
        workThread = Thread {
            try {
                runBlocking { workLoop() }
            } catch (e: InterruptedException) {
                // stopWork()（保存设置→ACTION_RESTART、停止服务等）会 interrupt() 工作线程；
                // 若线程停在任意协程挂起点，runBlocking 会取消协程并抛 InterruptedException，
                // 不捕获会升级为 FATAL 直接杀死整个进程（保存设置即闪退的根因），在此兜底正常退出。
                Log.i(TAG, "work thread interrupted, exit")
            }
        }.apply {
            name = "assistant-work"
            isDaemon = false
            start()
        }
    }

    private fun stopWork() {
        running = false
        stopSession = true
        recorder?.stop()
        recorder = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        workThread?.interrupt()
        workThread = null
        @Suppress("DEPRECATION")
        stopForeground(true)
        setState(State.OFF)
    }

    override fun onDestroy() {
        stopWork()
        super.onDestroy()
    }

    // ---------------- 状态机主循环 ----------------

    private suspend fun workLoop() {
        val rec = Recorder()
        if (!rec.start(this)) {
            setState(State.ERROR, "麦克风初始化失败")
            return
        }
        recorder = rec
        val frame = ByteArray(rec.frameBytes)
        val samplesPerFrame = rec.frameBytes / 2

        // 唤醒引擎：唤醒词模式（KWS）优先，失败回退能量触发
        var engine: WakeEngine? = null
        if (Config.wakeEnabled) {
            if (Config.wakeMode == "kws") {
                val kwsEngine = KwsWakeEngine()
                if (kwsEngine.prepare(this, Config.wakeKeyword())) {
                    engine = kwsEngine
                    Log.d(TAG, "唤醒引擎: KWS，唤醒词=${Config.wakeKeyword()}")
                } else {
                    Log.e(TAG, "KWS 初始化失败，回退能量唤醒")
                }
            }
            if (engine == null) {
                engine = EnergyWakeEngine(Config.wakeThreshold)
                Log.d(TAG, "唤醒引擎: 能量触发")
            }
        } else {
            Log.d(TAG, "唤醒监听已关闭，仅响应主动触发")
        }

        while (running) {
            // 会话请求（通知/App 按钮触发）优先
            if (sessionRequested) {
                sessionRequested = false
                try {
                    runSession(rec)
                } catch (e: Exception) {
                    Log.e(TAG, "session crashed", e)
                    setState(State.ERROR, "会话异常：${e.message ?: ""}")
                    delay(1000)
                    setState(State.IDLE)
                }
                if (!running) break
                continue
            }

            if (engine != null) {
                if (!rec.readFrame(frame)) {
                    delay(1000)
                    rec.start(this)
                    continue
                }
                val hit = engine.processFrame(frame, samplesPerFrame)
                if (hit != null) {
                    Log.d(TAG, "wake detected: $hit")
                    try {
                        runSession(rec, byWake = true)
                    } catch (e: Exception) {
                        Log.e(TAG, "session crashed", e)
                        setState(State.ERROR, "会话异常：${e.message ?: ""}")
                        delay(1000)
                        setState(State.IDLE)
                    }
                    if (!running) break
                }
            } else {
                delay(300)
            }
        }
        engine?.release()
        rec.stop()
    }

    /**
     * 一轮持续对话会话：聆听 → 识别 → LLM（可联网搜索）→ 播报 → 回聆听；
     * 用户静默 6 秒或主动停止则退出回待机。
     */
    private suspend fun runSession(rec: Recorder, byWake: Boolean = false) {
        stopSession = false
        Log.d(TAG, "session start (byWake=$byWake)")
        if (byWake) {
            // 命中后稍停片刻再应答（间隔可在设置页调，默认 500ms）：避免应答抢在用户尾音上
            delay(Config.wakeReplyDelayMs())
            // 唤醒词命中：用当前 TTS 音色随机应答一句（按源+音色缓存，只合成一次）；失败回退「滴」
            setState(State.SPEAKING)
            val ok = try {
                WakeVoice.play(this)
            } catch (e: Exception) {
                Log.e(TAG, "wake voice failed: ${e.message}")
                false
            }
            if (!ok) beep()
            // 排掉应答尾音在麦克风缓冲区的残留，防止回声被下一句录音误采
            val drain = ByteArray(rec.frameBytes)
            repeat(5) { rec.readFrame(drain) }   // ~200ms
        } else {
            beep()
        }

        val db = Db.get(this)
        val profileId = MAIN_PROFILE_ID
        val asr = AsrFactory.create()
        val llm = createLlm()
        val tts = TtsFactory.create(this)
        val errTts = SystemTts(this)

        try {
            while (running && !stopSession) {
                setState(State.LISTENING)
                val pcm = rec.recordUtterance(
                    maxLeadMs = 6000,
                    tailSilenceMs = 800,
                    maxMs = 15000,
                    isCancelled = { !running || stopSession },
                    // 聆听中实时麦克风 RMS：对话按钮律动条据此起舞
                    onRms = { level -> liveRms = level }
                )
                liveRms = 0   // 停止采集即复位，律动条回落
                if (pcm == null) {
                    Log.d(TAG, "no speech captured, session end")
                    break
                }

                setState(State.THINKING)
                val text = try {
                    asr.transcribe(pcm)
                } catch (e: Exception) {
                    speakError(errTts, "语音识别失败，${e.message ?: "网络异常"}")
                    break
                }
                if (text.isBlank()) {
                    Log.d(TAG, "asr empty result")
                    continue
                }
                Log.d(TAG, "asr: $text")

                db.addMessage(profileId, "user", text)
                pushMessage("user", text)

                val reply = try {
                    llm.chatWithSearch(Memory.buildLlmMessages(db, profileId, text))
                } catch (e: Exception) {
                    Log.e(TAG, "llm error: ${e.message}")
                    val msg = "（出错）${e.message ?: "大模型调用失败"}"
                    db.addMessage(profileId, "assistant", msg)
                    pushMessage("assistant", msg)
                    speakError(errTts, "大模型调用失败")
                    break
                }
                if (reply.isBlank()) {
                    Log.d(TAG, "llm empty reply")
                    continue
                }
                Log.d(TAG, "llm reply: ${reply.take(100)}")

                // 时钟模式指令：剥离 [CLOCK:OPEN]/[CLOCK:CLOSE] 令牌后播报，用户永远看不到令牌
                val (say, openClock, closeClock) = ClockCommand.extract(reply)
                if (openClock || closeClock) {
                    Log.d(TAG, "clock cmd: open=$openClock close=$closeClock")
                    ClockCommand.execute(this, openClock, closeClock)
                }
                val speakText = say.ifBlank {
                    if (openClock) "好的，已为你打开时钟模式"
                    else "好的，已退出时钟模式"
                }

                db.addMessage(profileId, "assistant", speakText)
                pushMessage("assistant", speakText)

                setState(State.SPEAKING)
                val finished = try {
                    tts.speak(speakText)
                } catch (e: Exception) {
                    speakError(errTts, "语音合成失败，${e.message ?: "网络异常"}")
                    true
                }
                Memory.maybeAutoExtract(db, profileId, text, speakText)
                Log.d(TAG, "tts speak finished=$finished")
                if (!finished) break
            }
        } finally {
            tts.release()
            errTts.release()
            if (running) setState(State.IDLE)
            updateNotification()
        }
    }

    /** 会话开始提示音（短"叮"，让用户知道可以说话了） */
    private fun beep() {
        try {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
            Thread {
                Thread.sleep(400)
                try { tone.release() } catch (e: Exception) {}
            }.apply { isDaemon = true }.start()
        } catch (e: Exception) {
            Log.e(TAG, "beep failed: ${e.message}")
        }
    }

    private suspend fun speakError(errTts: SystemTts, msg: String) {
        Log.e(TAG, "error: $msg")
        setState(State.ERROR, msg)
        try {
            errTts.speak(msg)
        } catch (e: Exception) {
        }
    }

    // ---------------- 通知 ----------------

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val talkIntent = PendingIntent.getForegroundService(
            this, 1,
            Intent(this, AssistantService::class.java).setAction(ACTION_START_SESSION),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getForegroundService(
            this, 2,
            Intent(this, AssistantService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, App.CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "立即对话", talkIntent)
            .addAction(0, "停止服务", stopIntent)
            .build()
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTI_ID, buildNotification("待机中 · ${Config.wakeKeyword()}"))
    }

    // ---------------- 状态广播（UI） ----------------

    companion object {
        private const val TAG = "AssistantService"
        private const val NOTI_ID = 1

        /** 聆听中实时麦克风 RMS（工作线程写、UI 律动条读；非聆听时为 0） */
        @Volatile
        var liveRms = 0

        /** 单档案（多轮对话场景） */
        const val MAIN_PROFILE_ID = 1L

        const val ACTION_START = "com.openaudio.assistant.START"
        const val ACTION_STOP = "com.openaudio.assistant.STOP"
        const val ACTION_START_SESSION = "com.openaudio.assistant.START_SESSION"
        const val ACTION_STOP_SESSION = "com.openaudio.assistant.STOP_SESSION"
        const val ACTION_RESTART = "com.openaudio.assistant.RESTART"

        @Volatile private var state = State.OFF
        @Volatile private var stateDetail = ""
        private val listeners = CopyOnWriteArrayList<(State, String, String?, String?) -> Unit>()

        fun isRunning(): Boolean = state != State.OFF

        fun currentState(): State = state

        fun addListener(l: (State, String, String?, String?) -> Unit): Boolean {
            listeners.add(l)
            l(state, stateDetail, null, null)   // 立即同步当前状态
            return true
        }

        fun removeListener(l: (State, String, String?, String?) -> Unit) {
            listeners.remove(l)
        }

        private fun setState(s: State, detail: String = "") {
            Log.d(TAG, "state=$s $detail")
            state = s
            stateDetail = detail
            listeners.forEach { it(s, detail, null, null) }
        }

        private fun pushMessage(role: String, content: String) {
            listeners.forEach { it(state, stateDetail, role, content) }
        }
    }
}
