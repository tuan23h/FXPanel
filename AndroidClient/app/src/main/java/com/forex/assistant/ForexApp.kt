package com.forex.assistant

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.forex.assistant.util.NotificationHelper
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ForexApp : Application() {

    companion object {
        const val CHANNEL_ID = "forex_assistant_channel"
        const val ALERTS_CHANNEL_ID = "forex_alerts_channel"
        lateinit var instance: ForexApp
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannels()
        installCrashHandler()
    }

    private fun installCrashHandler() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                val crashText = "[$time] Thread=${thread.name}\n${throwable.stackTraceToString()}"
                File(filesDir, "last_crash.log").writeText(crashText)

                NotificationHelper.notifyAppCrash(
                    applicationContext,
                    throwable.localizedMessage ?: throwable.javaClass.simpleName
                )
            } catch (_: Exception) {
            } finally {
                previousHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                "FX Trade Panel Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Kênh thông báo dịch vụ phím lệnh nổi FX"
            }

            val alertsChannel = NotificationChannel(
                ALERTS_CHANNEL_ID,
                "Cảnh báo Hệ thống & Giao dịch Forex",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Cảnh báo mất kết nối VPS/MT5, khớp lệnh, crash và tín hiệu giao dịch"
                enableVibration(true)
            }

            manager.createNotificationChannel(serviceChannel)
            manager.createNotificationChannel(alertsChannel)
        }
    }
}
