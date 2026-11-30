package com.openaudio.assistant

import android.content.Context
import android.content.Intent
import com.openaudio.assistant.core.AppLog as Log

/**
 * 时钟模式语音/文字指令：
 *  - LLM 在用户要求进出「时钟音箱模式」时，于回复末尾追加 [CLOCK:OPEN] / [CLOCK:CLOSE]；
 *  - 两条对话链路（AssistantService 语音、MainActivity 文字）在播报/入库前调用 [extract]
 *    剥离令牌并执行动作，用户永远看不到令牌本身。
 *  - 打开：时钟页不在前台时启动（避免叠开）；关闭：[ClockActivity.requestExit]（未打开则忽略）。
 */
object ClockCommand {

    const val OPEN = "[CLOCK:OPEN]"
    const val CLOSE = "[CLOCK:CLOSE]"

    /** 从回复中剥离指令令牌；返回（净化文本, 是否要求打开, 是否要求关闭） */
    fun extract(reply: String): Triple<String, Boolean, Boolean> {
        var open = false
        var close = false
        var text = reply
        if (text.contains(OPEN)) {
            open = true
            text = text.replace(OPEN, "")
        }
        if (text.contains(CLOSE)) {
            close = true
            text = text.replace(CLOSE, "")
        }
        return Triple(text.trim(), open, close)
    }

    /** 执行时钟指令（open/close 可同时为 false 则不动作） */
    fun execute(ctx: Context, open: Boolean, close: Boolean) {
        if (open && !ClockActivity.isAlive()) {
            try {
                ctx.startActivity(
                    Intent(ctx, ClockActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                Log.d("ClockCommand", "clock open")
            } catch (e: Exception) {
                Log.e("ClockCommand", "clock open failed: ${e.message}")
            }
        }
        if (close) {
            ClockActivity.requestExit()
            Log.d("ClockCommand", "clock close")
        }
    }
}
