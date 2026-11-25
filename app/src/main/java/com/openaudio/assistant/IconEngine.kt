package com.openaudio.assistant

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.openaudio.assistant.core.Config

/**
 * 桌面图标切换引擎（activity-alias 方案）：
 *  - 四款预置人物形象图标在 Manifest 中各占一个 activity-alias（自带 LAUNCHER intent-filter）
 *  - 运行时通过 PackageManager.setComponentEnabledSetting 切换启用哪个别名 → 桌面图标即时更换
 *  - 始终恰好启用一个，杜绝全部禁用导致应用从桌面消失
 *  - 自定义上传图标因 Android 平台限制无法运行时生效（需烘焙进 APK），见通用设置说明
 */
object IconEngine {

    /** activity-alias 短名（与 AndroidManifest 一一对应；顺序即预设序号） */
    private val ALIASES = listOf(".alias.IconA", ".alias.IconB", ".alias.IconC", ".alias.IconD")

    /** 预设显示名 */
    private val NAMES = listOf("柚子", "柚子·耳机", "柚子·星紫", "柚子·蜜桃")

    /** 预设前景图（mipmap 密度资源） */
    private val ICONS = listOf(
        R.mipmap.ic_launcher_fg, R.mipmap.ic_launcher_fg_b,
        R.mipmap.ic_launcher_fg_c, R.mipmap.ic_launcher_fg_d
    )

    fun count(): Int = ALIASES.size

    fun name(index: Int): String = NAMES.getOrElse(index) { NAMES[0] }

    fun iconRes(index: Int): Int = ICONS.getOrElse(index) { ICONS[0] }

    /** 当前启用的预设序号（配置即真相；未设置 = 0 = Manifest 默认启用的 IconA） */
    fun currentIndex(): Int = Config.iconIndex().coerceIn(0, ALIASES.size - 1)

    /** 系统侧实际启用的序号：显式 ENABLED 的别名；全部为 DEFAULT（重装被重置）时按 Manifest 默认 = 0 */
    private fun enabledIndex(ctx: Context): Int {
        val pm = ctx.packageManager
        ALIASES.forEachIndexed { i, alias ->
            val cn = ComponentName(ctx, "com.openaudio.assistant$alias")
            if (pm.getComponentEnabledSetting(cn) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return i
        }
        return 0
    }

    /**
     * 自愈：覆盖安装会把组件开关重置回 Manifest 默认，配置里的用户选择被系统抹掉。
     * App 启动时以配置为准对齐——用户上次选的图标在升级后自动恢复。
     */
    fun reconcile(ctx: Context) {
        if (enabledIndex(ctx) != currentIndex()) apply(ctx, currentIndex())
    }

    /**
     * 切换预设图标：先启用新别名再禁用其余（顺序保证任意时刻至少一个可从桌面启动）。
     * 部分启动器图标缓存刷新有延迟，必要时重启启动器可见。
     */
    fun apply(ctx: Context, index: Int) {
        val target = index.coerceIn(0, ALIASES.size - 1)
        val pm = ctx.packageManager
        ALIASES.forEachIndexed { i, alias ->
            val cn = ComponentName(ctx, "com.openaudio.assistant$alias")
            val state = if (i == target) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            pm.setComponentEnabledSetting(cn, state, PackageManager.DONT_KILL_APP)
        }
        Config.putI(Config.K_ICON_INDEX, target)
    }
}
