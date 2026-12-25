package com.example.smsmail.forward

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.smsmail.data.QueueStore
import com.example.smsmail.data.Store
import com.example.smsmail.sms.MmsScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** WorkManager entry points: send queued messages now, and periodic retry / MMS scan. */
object ForwardScheduler {
    private const val TAG = "SmsForwarder"
    private const val WORK_SEND = "forward-send"
    private const val WORK_PERIODIC = "forward-periodic"
    private const val WORK_SCAN = "forward-scan"

    /** Schedules immediate sending (network required). Cheap to call repeatedly. */
    fun kick(context: Context) {
        val app = context.applicationContext
        if (!Store(app).enabled) return
        val request = OneTimeWorkRequestBuilder<SendWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        try {
            WorkManager.getInstance(app).enqueueUniqueWork(WORK_SEND, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        } catch (e: Exception) {
            Log.w(TAG, "Could not enqueue send work", e)
        }
    }

    /** Runs an MMS scan now (after reboot, app update, or when the user enables forwarding). */
    fun scanNow(context: Context) {
        val app = context.applicationContext
        val request = OneTimeWorkRequestBuilder<ScanWorker>().build()
        try {
            WorkManager.getInstance(app).enqueueUniqueWork(WORK_SCAN, ExistingWorkPolicy.REPLACE, request)
        } catch (e: Exception) {
            Log.w(TAG, "Could not enqueue scan work", e)
        }
    }

    /** 15-minute periodic retry + MMS scan. Also retries messages stuck after a reboot. */
    fun schedulePeriodic(context: Context) {
        val app = context.applicationContext
        if (!Store(app).enabled) {
            WorkManager.getInstance(app).cancelUniqueWork(WORK_PERIODIC)
            return
        }
        val request = PeriodicWorkRequestBuilder<PeriodicWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        try {
            WorkManager.getInstance(app).enqueueUniquePeriodicWork(
                WORK_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request
            )
        } catch (e: Exception) {
            Log.w(TAG, "Could not schedule periodic work", e)
        }
    }

    class SendWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
            Forwarder.processQueue(applicationContext)
            Result.success()
        }
    }

    class ScanWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
            MmsScanner.scan(applicationContext)
            Forwarder.processQueue(applicationContext)
            Result.success()
        }
    }

    class PeriodicWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
            val app = applicationContext
            if (!Store(app).enabled) return@withContext Result.success()
            MmsScanner.scan(app)
            Forwarder.processQueue(app)
            Result.success()
        }
    }
}
