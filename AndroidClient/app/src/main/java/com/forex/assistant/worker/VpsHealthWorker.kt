package com.forex.assistant.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.forex.assistant.engine.EngineMode
import com.forex.assistant.engine.OrderExecutionEngine
import java.util.concurrent.TimeUnit

class VpsHealthWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val WORK_NAME = "forex_vps_health_watchdog"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<VpsHealthWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }

    override suspend fun doWork(): Result {
        val engine = OrderExecutionEngine.getInstance(applicationContext)
        if (engine.mode != EngineMode.MT5_REAL || !engine.hasConfiguredServer()) {
            return Result.success()
        }

        val (ok, msg) = engine.testVpsConnection()
        if (!ok) {
            engine.reportStreamFailure(msg)
        }
        return Result.success()
    }
}
