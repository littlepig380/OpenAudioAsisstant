package com.openaudio.assistant.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.openaudio.assistant.core.AppLog as Log
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.core.hasMicPermission

/**
 * 开机自启 / 应用更新后自启。
 * 仅在用户已在设置中开启「开机自动启动」且麦克风权限已授予时启动。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val action = intent.action ?: return
        Log.i("BootReceiver", "onReceive: $action")
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!Config.wakeBootListening) {
            Log.i("BootReceiver", "skip: boot listening off")
            return
        }
        if (!hasMicPermission(ctx)) {
            Log.i("BootReceiver", "skip: no mic permission")
            return
        }
        Log.i("BootReceiver", "starting foreground service")
        val svc = Intent(ctx, AssistantService::class.java).setAction(AssistantService.ACTION_START)
        ctx.startForegroundService(svc)
    }
}
