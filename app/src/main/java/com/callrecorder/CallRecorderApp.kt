package com.callrecorder

import android.app.Application
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.callrecorder.update.UpdateWorker
import java.util.concurrent.TimeUnit

/** Schedules the daily update check once per install. */
class CallRecorderApp : Application() {

    override fun onCreate() {
        super.onCreate()
        CrashLogger.install(this)
        try {
            val request = PeriodicWorkRequestBuilder<UpdateWorker>(1, TimeUnit.DAYS).build()
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                UpdateWorker.UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        } catch (_: Throwable) {
            // WorkManager unavailable: the manual menu check still works.
        }
    }
}
