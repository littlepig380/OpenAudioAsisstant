package com.openaudio.assistant

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.core.graphics.drawable.DrawableCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.openaudio.assistant.core.Config

/**
 * 外观引擎：
 *  - 主题强调色：设置页「外观与个性化」配置，默认当前蓝 #5B8CFF。
 *    运行时递归遍历视图树重着色——
 *      · 主按钮渐变背景（对话/保存/添加/发送）→ 按强调色重建
 *      · 幽灵按钮（描边背景）→ 文字改强调色
 *      · MaterialSwitch → 开启态轨道/圆点用强调色
 *      · "›"/"‹" 文字（入口箭头/返回键）→ 强调色
 *      · 带左侧小图标的文本（状态胶囊脉冲点/分组标题竖条）→ 图标染强调色
 *  - 屏幕方向：跟随系统（默认）或锁定竖屏——仅作用于本应用，不碰系统自动旋转设置。
 *
 *  用法：每个 Activity 在 setContentView 之后与 onResume 各调一次 [apply]（幂等）。
 */
object ThemeEngine {

    /** 默认强调色（与 colors.xml 的 primary 一致） */
    const val DEFAULT_ACCENT = 0xFF5B8CFF.toInt()

    /** 当前生效强调色 */
    fun accent(): Int {
        val raw = Config.s(Config.K_THEME_COLOR).trim()
        if (raw.isEmpty()) return DEFAULT_ACCENT
        return try {
            Color.parseColor(raw)
        } catch (e: Exception) {
            DEFAULT_ACCENT
        }
    }

    /** 写入强调色（支持 "#5B8CFF" / "5B8CFF" / "91,140,255"）；false=无法解析 */
    fun setAccent(input: String): Boolean {
        val hex = parse(input) ?: return false
        Config.putS(Config.K_THEME_COLOR, hex)
        return true
    }

    /** 恢复默认蓝 */
    fun resetAccent() = Config.putS(Config.K_THEME_COLOR, "")

    /** 解析用户输入 → "#RRGGBB"；失败返回 null */
    fun parse(input: String): String? {
        var t = input.trim()
        if (t.isEmpty()) return null
        if (!t.startsWith("#") && !t.contains(",")) t = "#$t"
        return try {
            if (t.contains(",")) {
                val parts = t.split(",").map { it.trim().toIntOrNull() ?: return null }
                if (parts.size != 3 || parts.any { it !in 0..255 }) return null
                String.format("#%02X%02X%02X", parts[0], parts[1], parts[2])
            } else {
                Color.parseColor(t)      // 6 位 #RRGGBB；其余格式抛异常回 null
                t.uppercase()
            }
        } catch (e: Exception) {
            null
        }
    }

    // ---------- 着色 ----------

    /** Activity 入口：屏幕方向（仅本应用）+ 全界面强调色；onCreate/onResume 各调一次。
     *  跟随系统 = FULL_SENSOR（交给传感器，与系统自动旋转开关联动）——
     *  不能用 UNSPECIFIED：它回退到应用/task 层默认的竖屏策略，表现成"只有时钟页会转" */
    fun apply(activity: Activity) {
        activity.requestedOrientation =
            if (Config.screenPortrait()) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        tint(activity.window.decorView)
    }

    /** 递归着色视图树 */
    fun tint(root: View) {
        walk(root, accent())
    }

    private fun walk(v: View, accent: Int) {
        if (v is EditText) {
            // 输入框保持中性，不换色
        } else {
            if (v.id in ACCENT_BG_IDS) {
                // 主按钮：按强调色重建渐变（保留圆角）
                (v.background as? GradientDrawable)?.let { bg ->
                    try {
                        bg.mutate()
                        bg.colors = intArrayOf(darker(accent, 0.18f), lighter(accent, 0.20f))
                    } catch (e: Exception) {
                    }
                }
            }
            if (v.id in GHOST_IDS) {
                // 幽灵按钮：描边背景不动，文字改强调色
                (v as? TextView)?.setTextColor(accent)
            }
            if (v is TextView) {
                val t = v.text?.toString() ?: ""
                if (t == "›" || t == "‹") v.setTextColor(accent)
                // 带左侧小图标的文本（状态胶囊脉冲点 / 分组标题竖条）→ 染强调色
                val drs = v.compoundDrawablesRelative
                if (drs[0] != null) {
                    v.setCompoundDrawablesRelativeWithIntrinsicBounds(
                        tinted(drs[0]!!, accent), drs[1], drs[2], drs[3]
                    )
                }
            }
            if (v is MaterialSwitch) {
                val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
                v.trackTintList = ColorStateList(states, intArrayOf(accent, 0xFF2A2D36.toInt()))
                v.thumbTintList = ColorStateList(states, intArrayOf(0xFFFFFFFF.toInt(), 0xFF8E94A0.toInt()))
            }
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) walk(v.getChildAt(i), accent)
        }
    }

    /** 使用强调色渐变背景的控件（重着色白名单；卡片/输入框/胶囊等中性背景不在此列） */
    private val ACCENT_BG_IDS = setOf(
        R.id.btnTalk, R.id.btnSend, R.id.btnSave, R.id.btnMemAdd
    )

    /** 幽灵按钮（描边背景，文字用强调色） */
    private val GHOST_IDS = setOf(
        R.id.btnAsrOaPick, R.id.btnLlmPick, R.id.btnIconCustom, R.id.btnAccentEdit
    )

    private fun tinted(d: Drawable, accent: Int): Drawable {
        val m = DrawableCompat.wrap(d).mutate()
        DrawableCompat.setTint(m, accent)
        return m
    }

    /** 与黑混合（f=0..1） */
    fun darker(c: Int, f: Float): Int = Color.rgb(
        (Color.red(c) * (1 - f)).toInt(),
        (Color.green(c) * (1 - f)).toInt(),
        (Color.blue(c) * (1 - f)).toInt()
    )

    /** 与白混合（f=0..1） */
    fun lighter(c: Int, f: Float): Int = Color.rgb(
        (Color.red(c) + (255 - Color.red(c)) * f).toInt(),
        (Color.green(c) + (255 - Color.green(c)) * f).toInt(),
        (Color.blue(c) + (255 - Color.blue(c)) * f).toInt()
    )
}
