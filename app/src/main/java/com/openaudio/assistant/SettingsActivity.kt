package com.openaudio.assistant

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.core.Db

/**
 * 设置主页：纯分类导航 + 实时状态摘要。
 *  - 云端模型配置（ASR / LLM / TTS / 联网搜索）
 *  - 唤醒与待机（唤醒词 / 灵敏度 / 待机驻守）
 *  - 记忆管理（长期记忆逐条增删改，注入对话上下文）
 *  - 通用设置（定位城市覆盖等）
 */
class SettingsActivity : AppCompatActivity() {

    companion object {
        /** 单档案（与服务/聊天页一致） */
        private const val PROFILE = 1L

        private val ASR_NAMES = mapOf(
            Config.ASR_DEEPSEEK to "DeepSeek", Config.ASR_VOLCANO to "火山",
            Config.ASR_OPENAI to "OpenAI 兼容"
        )
        private val LLM_NAMES = mapOf(
            Config.LLM_OPENAI to "OpenAI 兼容", Config.LLM_ARK to "火山方舟"
        )
        private val TTS_NAMES = mapOf(
            Config.TTS_SYSTEM to "系统", Config.TTS_DEEPSEEK to "DeepSeek", Config.TTS_VOLCANO to "火山"
        )
        private val SEARCH_NAMES = mapOf(
            "off" to "关闭", "baidu" to "百度", "baidu_agent" to "百度智能",
            "bocha" to "博查", "volcano" to "方舟", "tavily" to "Tavily",
            "google" to "Google", "brave" to "Brave", "deepseek" to "DeepSeek Search"
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        ThemeEngine.apply(this)   // 主题强调色 + 屏幕方向（仅本应用）

        findViewById<View>(R.id.rowCloud).setOnClickListener {
            startActivity(Intent(this, CloudConfigActivity::class.java))
        }
        findViewById<View>(R.id.rowWake).setOnClickListener {
            startActivity(Intent(this, WakeStandbyActivity::class.java))
        }
        findViewById<View>(R.id.rowMemory).setOnClickListener {
            startActivity(Intent(this, MemoryActivity::class.java))
        }
        findViewById<View>(R.id.rowGeneral).setOnClickListener {
            startActivity(Intent(this, GeneralSettingsActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        refreshSummaries()
    }

    /** 各分类当前状态摘要（从子页返回时刷新） */
    private fun refreshSummaries() {
        val asr = ASR_NAMES[Config.asrProvider] ?: Config.asrProvider
        val llm = LLM_NAMES[Config.llmProvider] ?: Config.llmProvider
        val tts = TTS_NAMES[Config.ttsProvider] ?: Config.ttsProvider
        val search = SEARCH_NAMES[Config.s(Config.K_SEARCH_PROVIDER, "off")] ?: "关闭"
        findViewById<TextView>(R.id.subCloud).text = "ASR $asr · LLM $llm · TTS $tts · 搜索 $search"

        findViewById<TextView>(R.id.subWake).text = buildString {
            append("唤醒词：").append(Config.wakeKeyword())
            append(" · ").append(if (Config.wakeMode == "kws") "唤醒词模式" else "声音触发")
            append(" · ").append(if (Config.wakeBootListening || Config.wakeAppOpenListening) "语音唤醒已启用" else "仅手动唤醒")
        }

        val n = Db.get(this).listMemories(PROFILE).size
        findViewById<TextView>(R.id.subMemory).text =
            "共 $n 条记忆 · 自动提取${if (Config.autoExtract) "开" else "关"}"

        findViewById<TextView>(R.id.subGeneral).text =
            "外观与个性化 · 屏幕 · 定位：${Config.s(Config.K_LOCATION_MANUAL).ifBlank { "自动定位" }}"
    }
}
