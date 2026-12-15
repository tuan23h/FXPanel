package com.forex.assistant.util

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.forex.assistant.ForexApp
import com.forex.assistant.MainActivity
import com.forex.assistant.R

object NotificationHelper {

    private const val ID_VPS_STATUS = 2001
    private const val ID_NEWS_ALERT = 2002
    private const val ID_SIGNAL_ALERT = 2003
    const val ID_CONFIRM_ACTION = 2004
    private const val ID_APP_CRASH = 2005
    private var tradeNotificationCounter = 3000

    private fun canNotify(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun showNotification(
        context: Context,
        notificationId: Int,
        title: String,
        message: String,
        isOngoing: Boolean = false
    ) {
        if (!canNotify(context)) return

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(context, ForexApp.ALERTS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_forex)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(!isOngoing)
            .setOngoing(isOngoing)
            .setContentIntent(pendingIntent)

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(notificationId, builder.build())
    }

    fun notifyVpsDisconnected(context: Context, bridgeUrl: String, reason: String, offlineMinutes: Long = 0) {
        val durationSuffix = if (offlineMinutes > 0) " (đã offline ${offlineMinutes} phút)" else ""
        showNotification(
            context = context,
            notificationId = ID_VPS_STATUS,
            title = "⚠️ Mất kết nối VPS / MT5 Bridge$durationSuffix",
            message = "Không thể kết nối tới $bridgeUrl ($reason). Kiểm tra lại VPS hoặc mạng!"
        )
    }

    fun notifyVpsReconnected(context: Context, serverName: String) {
        showNotification(
            context = context,
            notificationId = ID_VPS_STATUS,
            title = "✅ Đã khôi phục kết nối VPS / MT5",
            message = "Kết nối tới máy chủ $serverName đã hoạt động bình thường trở lại."
        )
    }

    fun notifyTradeAction(context: Context, title: String, message: String) {
        tradeNotificationCounter = if (tradeNotificationCounter > 3100) 3000 else tradeNotificationCounter + 1
        showNotification(
            context = context,
            notificationId = tradeNotificationCounter,
            title = title,
            message = message
        )
    }

    fun notifyImportantNews(context: Context, currency: String, title: String, timeLabel: String) {
        showNotification(
            context = context,
            notificationId = ID_NEWS_ALERT,
            title = "📰 Tin quan trọng ($currency) - $timeLabel",
            message = title
        )
    }

    fun notifySignalRecommendation(context: Context, symbol: String, recommendation: String, reason: String) {
        val iconTitle = when (recommendation) {
            "BUY" -> "🟢 Đủ điều kiện giao dịch BUY ($symbol)"
            "SELL" -> "🔴 Đủ điều kiện giao dịch SELL ($symbol)"
            else -> "🟡 Tạm ngừng giao dịch ($symbol)"
        }
        showNotification(
            context = context,
            notificationId = ID_SIGNAL_ALERT,
            title = iconTitle,
            message = reason
        )
    }

    fun notifySemiAutoConfirm(
        context: Context,
        symbol: String,
        suggestStop: Boolean,
        reason: String,
        openOrdersCount: Int
    ) {
        if (!canNotify(context)) return

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPi = PendingIntent.getActivity(
            context, ID_CONFIRM_ACTION, openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(context, ForexApp.ALERTS_CHANNEL_ID)
            .setSmallIcon(R.drawable.fx_logo)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentPi)

        if (suggestStop) {
            val stopPi = PendingIntent.getBroadcast(
                context, 101,
                Intent(context, com.forex.assistant.ActionConfirmReceiver::class.java).apply {
                    action = com.forex.assistant.ActionConfirmReceiver.ACTION_CONFIRM_STOP_BOT
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.setContentTitle("🟡 Xác nhận NGỪNG giao dịch ($symbol)")
                .setContentText("$reason (Đang có $openOrdersCount lệnh mở)")
                .setStyle(NotificationCompat.BigTextStyle().bigText("$reason\nĐang có $openOrdersCount lệnh mở. Bấm để xác nhận:"))
                .addAction(0, "Ngừng Bot", stopPi)

            if (openOrdersCount > 0) {
                val closeProfitPi = PendingIntent.getBroadcast(
                    context, 102,
                    Intent(context, com.forex.assistant.ActionConfirmReceiver::class.java).apply {
                        action = com.forex.assistant.ActionConfirmReceiver.ACTION_STOP_AND_CLOSE_PROFIT
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(0, "Ngừng + Chốt lãi", closeProfitPi)
            }
        } else {
            val startPi = PendingIntent.getBroadcast(
                context, 103,
                Intent(context, com.forex.assistant.ActionConfirmReceiver::class.java).apply {
                    action = com.forex.assistant.ActionConfirmReceiver.ACTION_CONFIRM_START_BOT
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val dismissPi = PendingIntent.getBroadcast(
                context, 104,
                Intent(context, com.forex.assistant.ActionConfirmReceiver::class.java).apply {
                    action = com.forex.assistant.ActionConfirmReceiver.ACTION_DISMISS_CONFIRM
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.setContentTitle("🟢 Xác nhận BẬT giao dịch ($symbol)")
                .setContentText(reason)
                .setStyle(NotificationCompat.BigTextStyle().bigText("$reason\nXác nhận bật lại Bot?"))
                .addAction(0, "Bật Bot", startPi)
                .addAction(0, "Bỏ qua", dismissPi)
        }

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(ID_CONFIRM_ACTION, builder.build())
    }

    fun notifyAppCrash(context: Context, errorSummary: String) {
        showNotification(
            context = context,
            notificationId = ID_APP_CRASH,
            title = "⚠️ FX Trade Panel vừa gặp sự cố (Crash)",
            message = "Lỗi: $errorSummary. Chạm để mở lại ứng dụng và tiếp tục theo dõi VPS."
        )
    }
}
