package com.forex.assistant

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.forex.assistant.engine.EngineMode
import com.forex.assistant.engine.OrderExecutionEngine
import com.forex.assistant.util.NetworkUtils
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

class BackgroundSyncService : Service() {

    companion object {
        const val ACTION_START = "ACTION_START_SYNC"
        const val ACTION_STOP = "ACTION_STOP_SYNC"
        @Volatile
        var isRunning = false
            private set
    }

    private lateinit var engine: OrderExecutionEngine
    private val serviceScope = CoroutineScope(Dispatchers.IO + Job())
    private val gson = Gson()
    private val sseClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(70, TimeUnit.SECONDS)
        .build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        engine = OrderExecutionEngine.getInstance(this)
        isRunning = true
        engine.isSseStreamActive = true

        val notification = createNotification("Đang đồng bộ trực tiếp với Server VPS...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(102, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(102, notification)
        }

        startDirectSseLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun createNotification(statusText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 10, openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, BackgroundSyncService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 11, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, ForexApp.CHANNEL_ID)
            .setContentTitle("Forex Sync Đang Chạy Ngầm")
            .setContentText(statusText)
            .setSmallIcon(R.drawable.fx_logo)
            .setContentIntent(pendingIntent)
            .addAction(R.drawable.ic_close, "Tắt chạy ngầm", stopPendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun startDirectSseLoop() {
        serviceScope.launch {
            while (isActive) {
                if (engine.mode != EngineMode.MT5_REAL || !engine.hasConfiguredServer() || !engine.backgroundSyncEnabled) {
                    engine.isSseStreamActive = false
                    delay(3000)
                    continue
                }

                if (!NetworkUtils.isNetworkAvailable(this@BackgroundSyncService)) {
                    engine.reportStreamFailure("Điện thoại mất kết nối mạng")
                    delay(4000)
                    continue
                }

                engine.isSseStreamActive = true
                val intervalSec = (engine.pollIntervalMs / 1000.0).coerceIn(1.0, 60.0)
                val url = "${engine.mt5BridgeUrl.trimEnd('/')}/api/stream?interval=$intervalSec"
                try {
                    val req = engine.buildSignedRequest("GET", url).get().build()
                    sseClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            engine.reportStreamFailure("HTTP ${resp.code}")
                            delay(3000)
                            return@use
                        }
                        val stream = resp.body?.byteStream() ?: run {
                            engine.reportStreamFailure("Luồng SSE rỗng")
                            delay(3000)
                            return@use
                        }

                        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                            var line: String?
                            while (isActive) {
                                line = reader.readLine() ?: break
                                if (line.startsWith("data:")) {
                                    val jsonStr = line.removePrefix("data:").trim()
                                    if (jsonStr.isNotBlank()) {
                                        try {
                                            val obj = gson.fromJson(jsonStr, JsonObject::class.java)
                                            engine.applySyncedStreamPayload(obj)
                                        } catch (_: Exception) {}
                                    }
                                }
                            }
                        }
                        engine.reportStreamFailure("Server đóng kết nối SSE")
                    }
                } catch (e: Exception) {
                    engine.reportStreamFailure(e.localizedMessage ?: "Mất kết nối luồng SSE")
                }
                delay(3000)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        engine.isSseStreamActive = false
        serviceScope.cancel()
    }
}
