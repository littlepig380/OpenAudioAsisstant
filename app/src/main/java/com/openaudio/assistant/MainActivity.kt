package com.openaudio.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.core.Db
import com.openaudio.assistant.core.Memory
import com.openaudio.assistant.core.QuickAnswer
import com.openaudio.assistant.providers.LocationProvider
import com.openaudio.assistant.providers.createLlm
import com.openaudio.assistant.providers.TtsFactory
import com.openaudio.assistant.service.AssistantService
import kotlinx.coroutines.runBlocking
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        private const val REQ_PERMS = 1001
        /** 单档案（多轮对话场景，不区分多人） */
        private const val PROFILE_ID = 1L
    }

    private lateinit var db: Db
    private lateinit var adapter: MsgAdapter
    private lateinit var tvStatus: TextView
    private lateinit var btnTalk: FrameLayout
    private lateinit var tvTalkLabel: TextView
    private lateinit var ivTalkIcon: ImageView
    private lateinit var waveTalk: WaveBarsView
    private lateinit var switchWake: com.google.android.material.materialswitch.MaterialSwitch
    private lateinit var rv: RecyclerView

    // ---------------- 生命周期 ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        ThemeEngine.apply(this)   // 主题强调色 + 屏幕方向（仅本应用）
        db = Db.get(this)

        tvStatus = findViewById(R.id.tvStatus)
        btnTalk = findViewById(R.id.btnTalk)
        tvTalkLabel = findViewById(R.id.tvTalkLabel)
        ivTalkIcon = findViewById(R.id.ivTalkIcon)
        waveTalk = findViewById(R.id.waveTalk)
        switchWake = findViewById(R.id.switchWake)
        rv = findViewById(R.id.rvMessages)

        // 左上角标题跟随设置中的 Agent 名字
        findViewById<TextView>(R.id.tvTitle).text = Config.agentName()

        adapter = MsgAdapter()
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter

        setupControls()
        requestNeededPermissions()

        // 服务状态监听
        AssistantService.addListener(stateListener)

        // 桌面图标自愈：覆盖安装会重置组件开关，按配置恢复用户上次选择的预设
        IconEngine.reconcile(this)

        // 后台预取定位：IP（城市名兜底）+ GPS（有定位权限时街道级，坐标 30 分钟内不重复）
        com.openaudio.assistant.providers.LocationProvider.prefetchAsync()
        LocationProvider.prefetchGpsAsync(this)

        maybeAskBatteryOptimization()
    }

    override fun onResume() {
        super.onResume()
        ThemeEngine.apply(this)   // 主题色/方向变化后返回刷新
        refreshMessages()
        // 从设置返回时刷新标题（Agent 名字可能已改）
        findViewById<TextView>(R.id.tvTitle).text = Config.agentName()
        switchWake.isChecked = Config.wakeAppOpenListening
        // 启用了任一唤醒策略时，打开应用可恢复被系统停止的服务。
        if ((Config.wakeAppOpenListening || Config.wakeBootListening) &&
            !AssistantService.isRunning() &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            val intent = Intent(this, AssistantService::class.java)
                .setAction(AssistantService.ACTION_START)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        }
    }

    override fun onDestroy() {
        AssistantService.removeListener(stateListener)
        super.onDestroy()
    }

    private val stateListener: (AssistantService.State, String, String?, String?) -> Unit =
        { state, detail, role, content ->
            runOnUiThread {
                tvStatus.text = when (state) {
                    AssistantService.State.OFF -> getString(R.string.status_off)
                    AssistantService.State.IDLE -> detail.ifBlank { getString(R.string.status_idle) }
                    AssistantService.State.LISTENING -> getString(R.string.status_listening)
                    AssistantService.State.THINKING -> getString(R.string.status_thinking)
                    AssistantService.State.SPEAKING -> getString(R.string.status_speaking)
                    AssistantService.State.ERROR -> detail.ifBlank { "出错了" }
                }
                val inSession = state == AssistantService.State.LISTENING ||
                        state == AssistantService.State.THINKING ||
                        state == AssistantService.State.SPEAKING
                tvTalkLabel.text = getString(
                    if (inSession) R.string.btn_stop_talk else R.string.btn_talk
                )
                // 会话中全程显示律动条（聆听时随音量起舞，思考/播报时低空呼吸）；
                // 图标与律动条同宽 22dp、互斥显示（GONE 不占位），总宽恒定 → 文字零位移
                ivTalkIcon.visibility = if (inSession) View.GONE else View.VISIBLE
                waveTalk.visibility = if (inSession) View.VISIBLE else View.GONE
                if (inSession) waveTalk.start() else waveTalk.stop()
                if (role != null && content != null) {
                    adapter.append(role, content)
                    rv.scrollToPosition(adapter.itemCount - 1)
                }
            }
        }

    // ---------------- 权限 ----------------

    private fun requestNeededPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT < 29) perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        // 定位（GPS 精确定位；拒绝时自动降级 IP 城市定位，不影响对话）
        perms.add(Manifest.permission.ACCESS_FINE_LOCATION)
        perms.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        val toAsk = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (toAsk.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, toAsk.toTypedArray(), REQ_PERMS)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) {
            val micDenied = permissions.indexOf(Manifest.permission.RECORD_AUDIO).let {
                it >= 0 && grantResults.getOrNull(it) != PackageManager.PERMISSION_GRANTED
            }
            if (micDenied) {
                AssistantService.setWakePolicy(this, false, false)
                switchWake.isChecked = false
                Toast.makeText(this, "需要麦克风权限才能语音对话，请到系统设置授权", Toast.LENGTH_LONG).show()
            } else if (permissions.contains(Manifest.permission.RECORD_AUDIO) && (Config.wakeAppOpenListening || Config.wakeBootListening)) {
                AssistantService.setWakePolicy(this, Config.wakeBootListening, Config.wakeAppOpenListening)
            }
            // 定位权限授予后立即 GPS 定位一次
            if (LocationProvider.hasLocationPermission(this)) {
                LocationProvider.prefetchGpsAsync(this)
            }
        }
    }

    /** 引导加入电池优化白名单（ColorOS 冻结是息屏唤醒的最大杀手） */
    private fun maybeAskBatteryOptimization() {
        val asked = Config.b("boot.battery_asked", false)
        if (asked) return
        Config.putB("boot.battery_asked", true)
        AlertDialog.Builder(this)
            .setTitle("建议：解除电池优化")
            .setMessage("为了息屏待机与开机自启稳定，建议将本应用加入电池优化白名单（下一步弹窗中请选择\"允许\"）。")
            .setPositiveButton("去设置") { _, _ ->
                try {
                    startActivity(Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName")
                    ))
                } catch (e: Exception) {
                    Toast.makeText(this, "跳转失败，请在系统设置→电池中手动处理", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("暂不", null)
            .show()
    }

    // ---------------- 控件 ----------------

    private fun setupControls() {
        switchWake.isChecked = Config.wakeAppOpenListening
        switchWake.setOnCheckedChangeListener { _, checked ->
            if (checked != Config.wakeAppOpenListening) {
                AssistantService.setWakePolicy(this, Config.wakeBootListening, checked)
                if (checked && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_PERMS)
                }
            }
        }

        // 开始/结束对话：会话中点击=结束本轮；待机/未运行点击=开始新会话
        btnTalk.setOnClickListener {
            val state = AssistantService.currentState()
            val inSession = state == AssistantService.State.LISTENING ||
                    state == AssistantService.State.THINKING ||
                    state == AssistantService.State.SPEAKING
            if (inSession) {
                startService(
                    Intent(this, AssistantService::class.java)
                        .setAction(AssistantService.ACTION_STOP_SESSION)
                )
                com.openaudio.assistant.core.AudioPlayer.stop()
            } else {
                if (!Config.llmReady()) {
                    Toast.makeText(
                        this,
                        "提示：尚未配置大模型 API Key，对话将无法完成，请到设置中填写",
                        Toast.LENGTH_LONG
                    ).show()
                }
                val intent = Intent(this, AssistantService::class.java)
                    .setAction(AssistantService.ACTION_START_SESSION)
                if (Build.VERSION.SDK_INT >= 26) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            }
        }

        // 文字输入（也会触发 TTS 播报）
        findViewById<Button>(R.id.btnSend).setOnClickListener {
            val et = findViewById<EditText>(R.id.etInput)
            val text = et.text.toString().trim()
            if (text.isEmpty()) return@setOnClickListener
            et.setText("")
            sendTextMessage(text)
        }

        // 导出记忆
        findViewById<ImageButton>(R.id.btnExport).setOnClickListener {
            if (Build.VERSION.SDK_INT < 29 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQ_PERMS)
                Toast.makeText(this, "请再次点击导出（需存储权限）", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val file = try {
                Memory.exportToFile(this, PROFILE_ID)
            } catch (e: Exception) {
                null
            }
            if (file != null) {
                Toast.makeText(this, "已导出：${file.path}", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "导出失败", Toast.LENGTH_SHORT).show()
            }
        }

        // 时钟音箱待机模式
        findViewById<ImageButton>(R.id.btnClock).setOnClickListener {
            startActivity(Intent(this, ClockActivity::class.java))
        }

        // 设置
        findViewById<ImageButton>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    /** 文字对话（无声输入走同一管线：LLM + TTS） */
    private fun sendTextMessage(text: String) {
        if (!Config.llmReady()) {
            Toast.makeText(this, "请先到设置中填写大模型 API Key", Toast.LENGTH_LONG).show()
            return
        }
        db.addMessage(PROFILE_ID, "user", text)
        adapter.append("user", text)
        rv.scrollToPosition(adapter.itemCount - 1)
        tvStatus.text = getString(R.string.status_thinking)
        Thread {
            try {
                // 快速回答：时间/日期/天气等高频时效问题本地或专用 API 直答（绕过 LLM，零 Token）
                val quick = try {
                    runBlocking { QuickAnswer.answer(text) }
                } catch (e: Exception) {
                    null
                }
                val reply = if (quick != null) {
                    com.openaudio.assistant.core.AppLog.d("MainActivity", "quick hit，跳过 LLM")
                    quick
                } else runBlocking {
                    createLlm().chatWithSearch(Memory.buildLlmMessages(db, PROFILE_ID, text))
                }
                // 时钟模式指令：剥离 [CLOCK:OPEN]/[CLOCK:CLOSE] 令牌后入库/显示/播报（与语音链路同一套 ClockCommand）
                val (say, openClock, closeClock) = ClockCommand.extract(reply)
                if (openClock || closeClock) {
                    ClockCommand.execute(this@MainActivity, openClock, closeClock)
                }
                val speakText = say.ifBlank {
                    if (openClock) "好的，已为你打开时钟模式" else "好的，已退出时钟模式"
                }
                db.addMessage(PROFILE_ID, "assistant", speakText)
                runOnUiThread {
                    adapter.append("assistant", speakText)
                    rv.scrollToPosition(adapter.itemCount - 1)
                }
                Memory.maybeAutoExtract(db, PROFILE_ID, text, speakText)
                val tts = TtsFactory.create(this@MainActivity)
                try {
                    runBlocking { tts.speak(speakText) }
                } catch (e: Exception) {
                } finally {
                    tts.release()
                }
            } catch (e: Exception) {
                com.openaudio.assistant.core.AppLog.e("MainActivity", "Text session failed", e)
                val msg = "（出错）${e.message ?: "调用失败"}"
                db.addMessage(PROFILE_ID, "assistant", msg)
                runOnUiThread {
                    adapter.append("assistant", msg)
                    rv.scrollToPosition(adapter.itemCount - 1)
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun refreshMessages() {
        val list = db.recentMessages(PROFILE_ID, 200)
        adapter.replaceAll(list)
        if (list.isNotEmpty()) rv.scrollToPosition(list.size - 1)
    }

    // ---------------- 消息列表 Adapter ----------------

    private inner class MsgAdapter : RecyclerView.Adapter<MsgAdapter.VH>() {
        private val items = ArrayList<Db.ChatMessage>()

        fun replaceAll(list: List<Db.ChatMessage>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        fun append(role: String, content: String) {
            items.add(
                Db.ChatMessage(0, 0, role, content, System.currentTimeMillis())
            )
            notifyItemInserted(items.size - 1)
        }

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): VH {
            val v = layoutInflater.inflate(R.layout.item_message, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val m = items[position]
            val isUser = m.role == "user"
            holder.content.text = m.content
            holder.speaker.text = if (isUser) "我" else Config.agentName()
            holder.time.text = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(m.ts))
            // 气泡靠左/靠右
            val lp = holder.row.layoutParams as FrameLayout.LayoutParams
            lp.width = FrameLayout.LayoutParams.WRAP_CONTENT
            lp.gravity = if (isUser) Gravity.END else Gravity.START
            holder.row.layoutParams = lp
            holder.content.setBackgroundResource(
                if (isUser) R.drawable.bg_bubble_user else R.drawable.bg_bubble_assistant
            )
            holder.row.setPadding(
                if (isUser) 80 else 0, 0, if (isUser) 0 else 80, 0
            )
        }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val row: LinearLayout = v.findViewById(R.id.bubbleRow)
            val content: TextView = v.findViewById(R.id.tvContent)
            val speaker: TextView = v.findViewById(R.id.tvSpeaker)
            val time: TextView = v.findViewById(R.id.tvTime)
        }
    }
}
