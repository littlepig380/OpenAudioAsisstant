package com.openaudio.assistant.core

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.openaudio.assistant.providers.createLlm
import com.openaudio.assistant.providers.extractMemories
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 记忆管理：
 *  - 组装 LLM 上下文（人设 + 长期记忆 + 最近对话）
 *  - 对话后自动抽取长期记忆（可选）
 *  - 导出档案（长期记忆 + 对话记录）为 Markdown 文件
 */
object Memory {

    private const val CONTEXT_MESSAGES = 12
    private const val MEMORY_LIMIT = 30

    /** 组装发给 LLM 的 messages（system + 历史轮 + 本轮用户输入） */
    fun buildLlmMessages(db: Db, profileId: Long, userText: String): List<JSONObject> {
        val profile = db.getProfile(profileId)
        val name = profile?.name ?: "用户"
        val memories = db.listMemories(profileId).take(MEMORY_LIMIT)

        val sb = StringBuilder()
        sb.append("你是「$name」的私人语音助手，名叫${Config.agentName()}。")
        sb.append("请用口语化、自然的中文回答，简洁为主（一般两三句话以内），适合语音播报。")
        // 当前时间注入：LLM 无时钟感知，不注入会幻觉编造；涉及今天/明天的开放性问题也有时间锚点
        sb.append("\n\n当前时间：")
            .append(SimpleDateFormat("yyyy年M月d日 EEEE HH:mm", Locale.CHINA).format(Date()))
            .append("（回答时间、日期类问题以此为准，不要凭空猜测）。")
        // 时钟音箱模式指令：LLM 输出令牌，App 剥离令牌后执行并播报（ClockCommand）
        sb.append("\n\n【时钟模式指令】本应用内置「时钟音箱模式」(全屏翻页时钟+整月月历)。")
        sb.append("当用户要求进入、打开或切换到时钟(如「打开时钟」「进入时钟模式」「变成时钟」「切到时钟界面」)时，在回答文字的最后追加 [CLOCK:OPEN]；")
        sb.append("当用户要求退出或关闭时钟(如「退出时钟」「关掉时钟模式」「回到聊天界面」)时，在回答文字的最后追加 [CLOCK:CLOSE]。")
        sb.append("除这两种情况外绝不输出这两个标记；标记只能放在回答最末尾，标记后面不要再有文字；不要向用户解释或朗读标记本身，回答要简短自然(如「好的，已为你打开时钟」)。")
        // IP/GPS 定位：回答天气、时间、本地生活等问题的关键上下文
        val city = Config.s(Config.K_LOCATION_CITY)
        if (city.isNotBlank()) {
            sb.append("\n用户当前所在城市：$city（来自定位，回答天气、本地生活等问题时以此为准）。")
        }
        val lat = Config.s(Config.K_LOCATION_LAT)
        val lon = Config.s(Config.K_LOCATION_LON)
        if (lat.isNotBlank() && lon.isNotBlank()) {
            sb.append("\n用户 GPS 坐标：约 ($lat, $lon)。")
        }
        if (memories.isNotEmpty()) {
            sb.append("\n\n以下是关于「$name」的长期记忆（含定时/计划任务、个人情况、偏好习惯等），回答涉及日程安排、个人情况、习惯偏好时优先参考：")
            memories.forEach {
                val tag = if (it.source == "auto") "" else "[${it.source}] "
                sb.append("\n- ").append(tag).append(it.content)
            }
        }

        val messages = ArrayList<JSONObject>()
        messages.add(JSONObject().put("role", "system").put("content", sb.toString()))
        db.recentMessages(profileId, CONTEXT_MESSAGES - 1).forEach {
            messages.add(JSONObject().put("role", it.role).put("content", it.content))
        }
        messages.add(JSONObject().put("role", "user").put("content", userText))
        return messages
    }

    /** 对话完成后，按配置自动提取长期记忆（后台执行，不阻塞主流程） */
    fun maybeAutoExtract(db: Db, profileId: Long, userText: String, assistantText: String) {
        if (!Config.autoExtract) return
        if (userText.isBlank() || assistantText.isBlank()) return
        Thread {
            try {
                runBlocking {
                    val items = createLlm().extractMemories(userText, assistantText)
                    items.forEach { db.addMemory(profileId, it, "auto") }
                }
            } catch (e: Exception) {
                // 提取失败不影响主流程
            }
        }.apply { isDaemon = true }.start()
    }

    // ---------- Markdown 导出 ----------

    fun exportMarkdown(db: Db, profileId: Long): String {
        val profile = db.getProfile(profileId) ?: throw IllegalArgumentException("档案不存在")
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
        val now = fmt.format(Date())
        val sb = StringBuilder()
        sb.append("# 柚子同学 · 记忆导出\n\n")
        sb.append("- 档案：${profile.name}\n")
        sb.append("- 导出时间：$now\n\n")

        val memories = db.listMemories(profileId)
        sb.append("## 一、长期记忆（${memories.size} 条）\n\n")
        if (memories.isEmpty()) {
            sb.append("_（暂无长期记忆）_\n")
        } else {
            memories.forEach {
                val time = fmt.format(Date(it.ts))
                sb.append("- **[$time] [${it.source}]** ${it.content}\n")
            }
        }

        val messages = db.recentMessages(profileId, 500)
        sb.append("\n## 二、对话记录（最近 ${messages.size} 条）\n\n")
        var lastDay = ""
        messages.forEach {
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(it.ts))
            if (day != lastDay) {
                lastDay = day
                sb.append("\n### $day\n\n")
            }
            val time = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(it.ts))
            val who = if (it.role == "user") "我" else "助手"
            sb.append("- **[$time] $who：** ${it.content.replace("\n", " ")}\n")
        }
        sb.append("\n---\n\n> 由柚子同学生成于本机，数据仅存于设备本地。\n")
        return sb.toString()
    }

    /**
     * 导出为 Markdown 文件，返回保存的文件（API 29+ 走 MediaStore Downloads，28 写公共下载目录）。
     */
    fun exportToFile(ctx: Context, profileId: Long): File? {
        val md = exportMarkdown(Db.get(ctx), profileId)
        val profile = Db.get(ctx).getProfile(profileId) ?: return null
        val fileName = "OpenAudioAssistant_${profile.name}_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(Date())}.md"
        val safeName = fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_")

        return if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, "text/markdown")
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/OpenAudioAssistant")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                ?: return null
            ctx.contentResolver.openOutputStream(uri)?.use { os ->
                os.write(md.toByteArray(Charsets.UTF_8))
            } ?: return null
            File("Download/OpenAudioAssistant/$safeName")
        } else {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val sub = File(dir, "OpenAudioAssistant")
            if (!sub.exists()) sub.mkdirs()
            val f = File(sub, safeName)
            f.writeText(md, Charsets.UTF_8)
            f
        }
    }
}
