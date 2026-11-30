package com.openaudio.assistant

import android.content.Intent
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.view.MotionEvent
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.providers.Http
import com.openaudio.assistant.service.AssistantService
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * 设置子页公共基类：
 *  - 顶栏装配（返回键 + 标题，子页布局需含 btnBack / tvTopTitle）
 *  - 文本字段绑定 / 保存，Key 输入框「眼睛」明文切换
 *  - 从服务拉取模型列表并弹窗选择
 *  - 服务运行中则重启（唤醒类设置保存后立即生效）
 */
abstract class BaseSettingsActivity : AppCompatActivity() {

    protected fun setupTopBar(title: String) {
        findViewById<TextView>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.tvTopTitle).text = title
    }

    protected fun bindText(id: Int, key: String, def: String = "") {
        findViewById<EditText>(id).setText(Config.s(key, def))
    }

    protected fun saveText(id: Int, key: String) {
        Config.putS(key, findViewById<EditText>(id).text.toString().trim())
    }

    /**
     * 给 Key 输入框挂「眼睛」：点输入框右侧图标切换明文/密文（核对 Key 用）。
     * 密文=遮挡眼，明文=斜杠眼；切换时光标位置保持不变。
     */
    protected fun bindEye(edit: EditText) {
        var shown = false
        fun render() {
            val pos = edit.selectionEnd
            edit.transformationMethod =
                if (shown) HideReturnsTransformationMethod.getInstance()
                else PasswordTransformationMethod.getInstance()
            edit.setCompoundDrawablesRelativeWithIntrinsicBounds(
                0, 0, if (shown) R.drawable.ic_eye_off else R.drawable.ic_eye, 0
            )
            edit.post { edit.setSelection(pos.coerceIn(0, edit.text.length)) }
        }
        val dp = resources.displayMetrics.density
        edit.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_UP) {
                val d = edit.compoundDrawablesRelative[2]
                if (d != null && edit.width - ev.x <= d.intrinsicWidth + 14 * dp) {
                    shown = !shown
                    render()
                    return@setOnTouchListener true
                }
            }
            false
        }
        render()
    }

    /** 服务在跑则重启，返回是否已重启 */
    protected fun restartServiceIfRunning(): Boolean {
        if (AssistantService.isRunning()) {
            startService(
                Intent(this, AssistantService::class.java)
                    .setAction(AssistantService.ACTION_RESTART)
            )
            return true
        }
        return false
    }

    /** 从 OpenAI 兼容 /models 端点拉取模型 id 列表；domainFilter 非空时只保留该 domain（方舟用） */
    private fun fetchModelIds(baseUrl: String, key: String, domainFilter: String?): List<String> = runBlocking {
        val url = baseUrl.trim().trimEnd('/') + "/models"
        val headers = if (key.isNotBlank()) mapOf("Authorization" to "Bearer $key") else emptyMap()
        val text = Http.get(url, headers)
        val arr = JSONObject(text).optJSONArray("data")
            ?: throw IllegalArgumentException("响应无 data 字段")
        val ids = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            if (domainFilter != null && m.optString("domain").isNotBlank() && m.optString("domain") != domainFilter) continue
            m.optString("id").takeIf { it.isNotBlank() }?.let { ids.add(it) }
        }
        ids
    }

    /** 用当前输入框里的 Base URL + Key 拉模型列表，弹窗选择后回填目标输入框 */
    protected fun pickModel(target: EditText, baseUrl: String, key: String, domainFilter: String?,
                            stillCurrent: () -> Boolean = { true }) {
        if (baseUrl.isBlank()) {
            Toast.makeText(this, "请先填写 Base URL", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "正在获取模型列表…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val models = fetchModelIds(baseUrl, key, domainFilter)
                runOnUiThread {
                    if (isFinishing || isDestroyed || !stillCurrent()) return@runOnUiThread
                    if (models.isEmpty()) {
                        Toast.makeText(this, "未获取到模型，请检查 Base URL / API Key", Toast.LENGTH_LONG).show()
                    } else {
                        AlertDialog.Builder(this)
                            .setTitle("选择模型（${models.size} 个可用）")
                            .setItems(models.toTypedArray()) { _, which ->
                                if (stillCurrent()) target.setText(models[which])
                            }
                            .show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed || !stillCurrent()) return@runOnUiThread
                    val code = (e as? com.openaudio.assistant.providers.HttpException)?.code
                    val reason = if (code != null && code > 0) "（HTTP $code）" else ""
                    Toast.makeText(this, "模型列表加载失败$reason，请检查地址、Key 和网络，或手动填写模型名", Toast.LENGTH_LONG).show()
                }
            }
        }.apply { isDaemon = true }.start()
    }
}
