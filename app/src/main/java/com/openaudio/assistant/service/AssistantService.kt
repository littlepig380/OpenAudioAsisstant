package com.openaudio.assistant.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.Context
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import com.openaudio.assistant.core.AppLog as Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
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
import com.openaudio.assistant.core.QuickAnswer
import com.openaudio.assistant.core.Recorder
import com.openaudio.assistant.core.Voiceprint
import com.openaudio.assistant.core.WakeConfirm
import com.openaudio.assistant.core.WakeEngine
import com.openaudio.assistant.core.WakeVoice
import com.openaudio.assistant.core.WakeListeningPolicy
import com.openaudio.assistant.core.hasMicPermission
import com.openaudio.assistant.core.recordUtterance
import com.openaudio.assistant.providers.AsrFactory
import com.openaudio.assistant.providers.createLlm
import com.openaudio.assistant.providers.SystemTts
import com.openaudio.assistant.providers.TtsFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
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
    @Volatile private var running = false
    private val micLock = Any()
    @Volatile private var micOpen = false

    @Volatile private var sessionRequested = false
    @Volatile private var stopSession = false
    @Volatile private var pauseWake = false   // 暂停待机监听（声纹录入：释放麦克风防唤醒冲突）

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF && !Config.wakeBootListening) {
                stopSession = true
                closeMicrophone()
            }
        }
    }

    // ---------------- 生命周期 ----------------

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ContextCompat.registerReceiver(this, screenReceiver,
            IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) },
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }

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
            ACTION_PAUSE_WAKE -> {
                // 声纹录入等场景：暂停唤醒监听并释放麦克风（录入向导独占录音）
                pauseWake = true
            }
            ACTION_RESUME_WAKE -> {
                pauseWake = false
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
        pauseWake = false
        wakePaused = false   // 新一轮工作循环：待机监听默认在岗（旧标志防残留）
        // 记住用户已启用过服务：供 MainActivity 打开时自动恢复驻守（K_SERVICE_STARTED）
        Config.putB(Config.K_SERVICE_STARTED, true)

        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenAudio:assistant").apply {
            setReferenceCounted(false)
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
        closeMicrophone()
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
        unregisterReceiver(screenReceiver)
        super.onDestroy()
    }

    private fun openMicrophone(rec: Recorder): Boolean = synchronized(micLock) {
        if (micOpen) return@synchronized true
        if (!running) {
            return@synchronized false
        }
        val started = try { rec.start(this) } catch (e: Exception) {
            Log.e(TAG, "麦克风启动失败", e)
            false
        }
        micOpen = started
        if (started) wakeLock?.let { if (!it.isHeld) it.acquire() }
        started
    }

    private fun closeMicrophone() = synchronized(micLock) {
        recorder?.stop()
        micOpen = false
        wakeLock?.let { if (it.isHeld) it.release() }
    }

    private fun shouldListen(): Boolean = WakeListeningPolicy.shouldListen(
        Config.wakeBootListening, Config.wakeAppOpenListening,
        appVisible && getSystemService(PowerManager::class.java).isInteractive, pauseWake)

    // ---------------- 状态机主循环 ----------------

    private suspend fun workLoop() {
        val rec = Recorder()
        recorder = rec
        val frame = ByteArray(rec.frameBytes)
        val samplesPerFrame = rec.frameBytes / 2

        // 唤醒引擎按需创建，暂停时释放以清除旧音频状态。
        var engine: WakeEngine? = null

        // 声纹门禁与内容确认：环形缓冲存最近约 2.8s 音频（70 帧×1280B）供命中时校验。
        // 2.8s 取代 1.9s：命中瞬间只拿尾部残句（可能仅剩「同学」二字甚至纯静音），CAM++ 嵌入不可靠
        // 是难唤醒根因之一；2.8s ≥ 唤醒词+前后自然停顿，给声纹与 ASR 留足有效语音窗口
        val ring = ByteArray(rec.frameBytes * 70)
        var ringPos = 0
        if (Config.voiceprintEnabled()) {
            Thread { Voiceprint.prepare(this) }.apply { isDaemon = true }.start()
        }

        while (running) {
            if (pauseWake) {
                closeMicrophone()
                engine?.release()
                engine = null
                ring.fill(0)
                ringPos = 0
                wakePaused = true
                delay(200)
                continue
            }
            wakePaused = false
            // 会话请求（通知/App 按钮触发）优先
            if (sessionRequested) {
                sessionRequested = false
                if (!openMicrophone(rec)) {
                    setState(State.ERROR, "麦克风初始化失败")
                    delay(1000)
                    continue
                }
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

            if (!shouldListen()) {
                closeMicrophone()
                engine?.release()
                engine = null
                ring.fill(0)
                ringPos = 0
                val detail = if (!Config.wakeBootListening && !Config.wakeAppOpenListening) "仅手动唤醒" else "唤醒监听已暂停"
                if (currentState() != State.IDLE || stateDetail != detail) {
                    setState(State.IDLE, detail)
                    updateNotification()
                }
                delay(200)
                continue
            }
            if (engine == null) {
                if (Config.wakeMode == "kws") {
                    val kwsEngine = KwsWakeEngine()
                    if (kwsEngine.prepare(this, Config.wakeKeyword())) engine = kwsEngine
                    else Log.e(TAG, "KWS 初始化失败，回退能量唤醒")
                }
                if (engine == null) engine = EnergyWakeEngine(Config.wakeThreshold)
            }
            // 设置或屏幕状态可能在引擎初始化期间发生变化。
            if (!shouldListen()) continue
            if (!openMicrophone(rec)) {
                if (shouldListen()) setState(State.ERROR, "麦克风初始化失败")
                delay(1000)
                continue
            }
            if (currentState() != State.IDLE || stateDetail.isNotEmpty()) {
                setState(State.IDLE)
                updateNotification()
            }

            if (engine != null) {
                if (!rec.readFrame(frame)) {
                    closeMicrophone()
                    delay(200)
                    continue
                }
                if (!shouldListen()) continue
                // 写入声纹环形缓冲（校验时按写入顺序重排）
                System.arraycopy(frame, 0, ring, ringPos, frame.size)
                ringPos += frame.size
                if (ringPos >= ring.size) ringPos = 0
                val hit = engine.processFrame(frame, samplesPerFrame)
                if (hit != null) {
                    val wakeStarted = SystemClock.elapsedRealtime()
                    Log.d(TAG, "wake detected: $hit")
                    // 环形缓冲展开为顺序 PCM（声纹与内容确认共用）
                    var pcm = ByteArray(ring.size)
                    System.arraycopy(ring, ringPos, pcm, 0, ring.size - ringPos)
                    System.arraycopy(ring, 0, pcm, ring.size - ringPos, ringPos)
                    // 声纹高置信（≥0.60）通过时跳过内容确认：电视/旁人已在声纹层拦下，
                    // 再花数秒 ASR 验内容纯属冗余延迟（正常本人唤醒应秒级应答）
                    val gateActive = Voiceprint.gateActive()
                    val confirmEnabled = Config.wakeConfirmEnabled() && Config.wakeMode == "kws"
                    val initialAudio = pcm
                    val accepted = coroutineScope {
                        // 内容确认先用命中前的完整窗口启动，和补录及声纹校验同时进行。
                        val confirmation = if (confirmEnabled) async(Dispatchers.IO) {
                            val started = SystemClock.elapsedRealtime()
                            try {
                                WakeConfirm.check(this@AssistantService, initialAudio).also {
                                    Log.d(TAG, "wake content confirm preliminary ok=$it duration=${SystemClock.elapsedRealtime() - started}ms (audio=${initialAudio.size / 32000.0}s)")
                                }
                            } catch (e: CancellationException) {
                                Log.d(TAG, "wake content confirm cancelled duration=${SystemClock.elapsedRealtime() - started}ms")
                                throw e
                            }
                        } else null
                        var got = 0
                        var earlyVoice: Voiceprint.VerifyResult? = null
                        if (gateActive) {
                            val extra = ByteArray(rec.frameBytes * 17)
                            // 仅高置信结果允许提前结束补录；其余情况用完整音频再次校验。
                            run {
                                val earlyStarted = SystemClock.elapsedRealtime()
                                val early = async(Dispatchers.Default) { Voiceprint.verifyEx(initialAudio) }
                                while (got < extra.size && shouldListen()) {
                                    if (early.isCompleted && earlyVoice == null) {
                                        earlyVoice = early.await()
                                        Log.d(TAG, "voiceprint early ok=${earlyVoice?.ok} best=${earlyVoice?.best} elapsed=${SystemClock.elapsedRealtime() - earlyStarted}ms")
                                    }
                                    if (earlyVoice?.let { it.ok && it.best >= 0.60f } == true) break
                                    if (!rec.readFrame(frame)) break
                                    System.arraycopy(frame, 0, extra, got, frame.size)
                                    got += frame.size
                                }
                                if (earlyVoice == null) {
                                    earlyVoice = early.await()
                                    Log.d(TAG, "voiceprint early ok=${earlyVoice?.ok} best=${earlyVoice?.best} elapsed=${SystemClock.elapsedRealtime() - earlyStarted}ms")
                                }
                            }
                            pcm += extra.copyOf(got)
                        } else if (Config.voiceprintEnabled()) {
                            Log.w(TAG, "声纹门禁开启但未就绪（引擎加载中或未录入），本次放行")
                        }
                        if (!shouldListen()) {
                            confirmation?.cancel()
                            return@coroutineScope false
                        }
                        val audio = pcm
                        val earlyStrong = earlyVoice?.let { it.ok && it.best >= 0.60f } == true
                        val voiceStarted = SystemClock.elapsedRealtime()
                        val voice = if (earlyStrong) earlyVoice else if (gateActive) Voiceprint.verifyEx(audio) else null
                        val strong = voice?.let { it.ok && it.best >= 0.60f } == true
                        if (voice != null) Log.d(TAG, "voiceprint gate ok=${voice.ok} best=${voice.best}(${voice.name}) strong=$strong (extra=${got / 32000.0}s total=${audio.size / 32000.0}s verify=${SystemClock.elapsedRealtime() - voiceStarted}ms)")
                        when {
                            voice != null && !voice.ok -> { confirmation?.cancel(); false }
                            strong -> { confirmation?.cancel(); true }
                            else -> {
                                val result = confirmation?.await() ?: WakeConfirm.Result.MATCH
                                // 命中前音频可能缺尾音；预确认未命中时用完整补录重试，避免误拦截。
                                if ((result == WakeConfirm.Result.MISMATCH || result == WakeConfirm.Result.INCOMPLETE) && got > 0 && shouldListen()) {
                                    val started = SystemClock.elapsedRealtime()
                                    WakeConfirm.confirm(this@AssistantService, audio).also {
                                        Log.d(TAG, "wake content confirm full ok=$it duration=${SystemClock.elapsedRealtime() - started}ms")
                                    }
                                } else result != WakeConfirm.Result.MISMATCH
                            }
                        }
                    }
                    Log.d(TAG, "wake checks accepted=$accepted elapsed=${SystemClock.elapsedRealtime() - wakeStarted}ms")
                    if (!accepted) continue
                    if (!shouldListen()) continue
                    try {
                        runSession(rec, byWake = true, wakeStarted = wakeStarted)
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
        closeMicrophone()
    }

    /**
     * 一轮持续对话会话：聆听 → 识别 → LLM（可联网搜索）→ 播报 → 回聆听；
     * 用户静默 6 秒或主动停止则退出回待机。
     */
    private suspend fun runSession(rec: Recorder, byWake: Boolean = false, wakeStarted: Long = 0L) {
        stopSession = false
        Log.d(TAG, "session start (byWake=$byWake)")
        if (byWake) {
            // 命中后稍停片刻再应答（间隔可在设置页调，默认 500ms）：避免应答抢在用户尾音上
            delay(Config.wakeReplyDelayMs())
            Log.d(TAG, "wake response preparing elapsed=${SystemClock.elapsedRealtime() - wakeStarted}ms")
            // 唤醒词命中：用当前 TTS 音色随机应答一句（按源+音色缓存，只合成一次）；失败回退「滴」
            setState(State.SPEAKING)
            val ok = try {
                WakeVoice.play(this)
            } catch (e: Exception) {
                Log.e(TAG, "wake voice failed: ${e.message}")
                false
            }
            if (!ok) beep()
            Log.d(TAG, "wake response playback finished elapsed=${SystemClock.elapsedRealtime() - wakeStarted}ms")
            // 排掉应答尾音在麦克风缓冲区的残留，防止回声被下一句录音误采
            val drain = ByteArray(rec.frameBytes)
            repeat(5) { rec.readFrame(drain) }   // ~200ms
            Log.d(TAG, "wake ready to listen elapsed=${SystemClock.elapsedRealtime() - wakeStarted}ms")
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
                    Log.e(TAG, "ASR failed", e)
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

                // 快速回答：时间/日期/天气等高频时效问题本地或专用 API 直答（绕过 LLM，零 Token）
                val quick = try {
                    QuickAnswer.answer(text)
                } catch (e: Exception) {
                    Log.w(TAG, "quick answer 异常，走 LLM: ${e.message?.take(60)}")
                    null
                }
                val reply = if (quick != null) {
                    Log.d(TAG, "quick hit，跳过 LLM")
                    quick
                } else try {
                    llm.chatWithSearch(Memory.buildLlmMessages(db, profileId, text))
                } catch (e: Exception) {
                    Log.e(TAG, "LLM failed", e)
                    val msg = "（出错）${e.message ?: "大模型调用失败"}"
                    db.addMessage(profileId, "assistant", msg)
                    pushMessage("assistant", msg)
                    speakError(errTts, "大模型调用失败")
                    break
                }
                if (reply.isBlank()) {
                    Log.w(TAG, "llm empty reply")
                    val msg = "抱歉，我暂时没能生成回答，请再试一次。"
                    db.addMessage(profileId, "assistant", msg)
                    pushMessage("assistant", msg)
                    speakError(errTts, msg)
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
                    Log.e(TAG, "TTS failed", e)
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
        val text = when {
            !Config.wakeBootListening && !Config.wakeAppOpenListening -> "仅手动唤醒"
            else -> "待机中 · ${Config.wakeKeyword()}"
        }
        nm.notify(NOTI_ID, buildNotification(text))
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
        const val ACTION_PAUSE_WAKE = "com.openaudio.assistant.PAUSE_WAKE"
        const val ACTION_RESUME_WAKE = "com.openaudio.assistant.RESUME_WAKE"

        /** 待机监听是否处于「麦克风已让出」的暂停态（录入向导轮询用） */
        @Volatile
        var wakePaused: Boolean = false
            private set

        @Volatile private var state = State.OFF
        @Volatile private var stateDetail = ""
        private val listeners = CopyOnWriteArrayList<(State, String, String?, String?) -> Unit>()

        fun isRunning(): Boolean = state != State.OFF

        /** 更新两种监听策略；启用时启动服务，关闭时由工作线程释放待机麦克风。 */
        @Volatile private var appVisible: Boolean = false

        fun setWakePolicy(context: Context, bootListening: Boolean, appOpen: Boolean) {
            Config.putB(Config.K_WAKE_BOOT, bootListening)
            Config.putB(Config.K_WAKE_APP_OPEN, appOpen)
            Config.putB(Config.K_WAKE_ENABLED, bootListening || appOpen)
            if ((bootListening || appOpen) && hasMicPermission(context)) {
                val intent = Intent(context, AssistantService::class.java).setAction(ACTION_START)
                ContextCompat.startForegroundService(context, intent)
            }
        }

        @JvmStatic
        fun updateAppVisibility(visible: Boolean) { appVisible = visible }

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
