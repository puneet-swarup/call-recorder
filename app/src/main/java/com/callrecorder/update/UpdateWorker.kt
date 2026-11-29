package com.callrecorder.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.callrecorder.BuildConfig
import com.callrecorder.MainActivity
import java.net.HttpURLConnection
import java.net.URL

/**
 * Daily background check. Nothing is installed here: if a newer release exists we
 * raise a notification, and tapping it opens the app with the install prompt.
 */
class UpdateWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        return try {
            val fetcher = UpdateChecker.Fetcher { url -> httpGet(url) }
            val result = UpdateChecker(BuildConfig.VERSION_NAME, fetcher).check()
            if (result is UpdateChecker.Result.UpdateAvailable) {
                notifyUpdate(result.latestVersion)
            }
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    private fun notifyUpdate(version: String) {
        val context = applicationContext
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Updates", NotificationManager.IMPORTANCE_DEFAULT),
        )
        val open = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_CHECK_UPDATES, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pending = PendingIntent.getActivity(
            context, 42, open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setContentTitle("Call Recorder " + version + " is available")
            .setContentText("Tap to download and install")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    private fun httpGet(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "call-recorder")
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        return try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP " + code)
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val CHANNEL_ID = "call_recorder_updates"
        private const val NOTIFICATION_ID = 2001
        const val UNIQUE_WORK_NAME = "call-recorder-update-check"
    }
}
