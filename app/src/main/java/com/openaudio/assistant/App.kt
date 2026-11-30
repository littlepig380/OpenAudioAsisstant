package com.openaudio.assistant

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.core.AppLog
import com.openaudio.assistant.core.Db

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
