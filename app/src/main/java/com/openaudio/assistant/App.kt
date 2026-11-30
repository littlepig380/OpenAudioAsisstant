package com.openaudio.assistant

import android.app.Application
import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.app.NotificationChannel
import android.app.NotificationManager
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.core.AppLog
import com.openaudio.assistant.core.Db
import com.openaudio.assistant.service.AssistantService
import com.openaudio.assistant.core.hasMicPermission
import android.content.Intent
import androidx.core.content.ContextCompat

/**
 * 应用入口：初始化配置、数据库、通知渠道。
 */
class App : Application() {

    companion object {
        const val CHANNEL_SERVICE = "assistant_service"
        const val CHANNEL_NOTIFY = "assistant_notify"
    }

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        Config.init(this)
        val handler = Handler(Looper.getMainLooper())
        var startedActivities = 0
        val markHidden = Runnable { AssistantService.updateAppVisibility(false) }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
                handler.removeCallbacks(markHidden)
                AssistantService.updateAppVisibility(true)
                if ((Config.wakeAppOpenListening || Config.wakeBootListening) && hasMicPermission(this@App) && !AssistantService.isRunning()) {
                    ContextCompat.startForegroundService(this@App,
                        Intent(this@App, AssistantService::class.java).setAction(AssistantService.ACTION_START))
                }
            }
            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                if (startedActivities == 0) handler.postDelayed(markHidden, 500)
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        Db.get(this).warmUp()

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SERVICE,
                "语音助手常驻服务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "待机监听与对话状态"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_NOTIFY,
                "助手提醒",
                NotificationManager.IMPORTANCE_DEFAULT
            )
        )
    }
}
