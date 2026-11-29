package com.callrecorder

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import com.callrecorder.settings.SettingsRepository
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One-tap report of everything needed to explain a failure without a cable:
 * build, device, permissions, storage state, scan counts and the last crash.
 */
object Diagnostics {

    fun report(context: Context): String {
        val sb = StringBuilder()
        val settings = SettingsRepository(context)
        val config = settings.load()

        sb.appendLine("Call Recorder diagnostics")
        sb.appendLine("time: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
        sb.appendLine("version: " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")")
        sb.appendLine("android: " + Build.VERSION.RELEASE + " (sdk " + Build.VERSION.SDK_INT + ")")
        sb.appendLine("device: " + Build.MANUFACTURER + " " + Build.MODEL)
        sb.appendLine("recorderEnabled: " + settings.isRecorderEnabled())
        sb.appendLine("serviceRunning: " + CallRecorderService.isRunning)
        sb.appendLine("shizukuPref: " + settings.isShizukuEnabled())
        sb.appendLine("format: " + config.format.id + "  quality: " + config.quality.id)
        sb.appendLine()

        sb.appendLine("permissions:")
        listOf(
            android.Manifest.permission.RECORD_AUDIO,
            android.Manifest.permission.READ_PHONE_STATE,
            android.Manifest.permission.READ_CALL_LOG,
            android.Manifest.permission.POST_NOTIFICATIONS,
            android.Manifest.permission.READ_MEDIA_AUDIO,
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
        ).forEach { permission ->
            val granted = ContextCompat.checkSelfPermission(context, permission) ==
                PackageManager.PERMISSION_GRANTED
            sb.appendLine("  " + permission.substringAfterLast('.') + ": " + granted)
        }
        sb.appendLine()

        sb.appendLine("storage:")
        sb.appendLine("  folderUri: " + (config.storageFolderUri ?: "none"))
        val permitted = try {
            config.storageFolderUri?.let { stored ->
                context.contentResolver.persistedUriPermissions.any {
                    it.uri == Uri.parse(stored) && it.isReadPermission
                }
            } ?: false
        } catch (e: Exception) {
            false
        }
        sb.appendLine("  folderPermission: " + permitted)
        val localDir = File(context.filesDir, "recordings")
        sb.appendLine("  privateDir: " + localDir.absolutePath)
        sb.appendLine("  privateFiles: " + (localDir.listFiles()?.size ?: 0))
        sb.appendLine()

        sb.appendLine("last crash:")
        sb.appendLine(CrashLogger.read(context) ?: "  none")
        return sb.toString()
    }
}
