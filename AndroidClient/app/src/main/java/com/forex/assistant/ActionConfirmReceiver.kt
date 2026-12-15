package com.forex.assistant

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.forex.assistant.engine.OrderExecutionEngine
import com.forex.assistant.util.NotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class ActionConfirmReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_CONFIRM_STOP_BOT = "com.forex.assistant.ACTION_CONFIRM_STOP_BOT"
        const val ACTION_STOP_AND_CLOSE_PROFIT = "com.forex.assistant.ACTION_STOP_AND_CLOSE_PROFIT"
        const val ACTION_CONFIRM_START_BOT = "com.forex.assistant.ACTION_CONFIRM_START_BOT"
        const val ACTION_DISMISS_CONFIRM = "com.forex.assistant.ACTION_DISMISS_CONFIRM"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(NotificationHelper.ID_CONFIRM_ACTION)

        val action = intent.action ?: return
        if (action == ACTION_DISMISS_CONFIRM) return

        val pendingResult = goAsync()
        val engine = OrderExecutionEngine.getInstance(context)

        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (action) {
                    ACTION_CONFIRM_STOP_BOT -> {
                        val (_, msg) = engine.toggleBot(false)
                        NotificationHelper.notifyTradeAction(context, "⏸️ Đã xác nhận NGỪNG Bot", msg)
                    }
                    ACTION_STOP_AND_CLOSE_PROFIT -> {
                        engine.toggleBot(false)
                        engine.executeCloseBuyPlus()
                        engine.executeCloseSellPlus()
                        NotificationHelper.notifyTradeAction(
                            context,
                            "💰 Đã ngừng Bot & Chốt lệnh lãi (+)",
                            "Đã tắt Bot và gửi lệnh chốt toàn bộ vị thế đang có lãi dương."
                        )
                    }
                    ACTION_CONFIRM_START_BOT -> {
                        val (_, msg) = engine.toggleBot(true)
                        NotificationHelper.notifyTradeAction(context, "▶️ Đã xác nhận BẬT Bot", msg)
                    }
                }
            } catch (e: Exception) {
                CoroutineScope(Dispatchers.Main).launch {
                    Toast.makeText(context, "Lỗi xác nhận: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
