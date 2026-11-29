package com.callrecorder

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves the last uncaught exception so the app can show it on the next launch.
 * Without a cable there is no other way to see why the screen went black.
 */
object CrashLogger {

    private const val FILE_NAME = "last-crash.txt"

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val stack = StringWriter()
                throwable.printStackTrace(PrintWriter(stack))
                val stamp = SimpleDateFormat("dd MMM yyyy HH:mm:ss", Locale.US).format(Date())
                file(app).writeText(stamp + "\n" + thread.name + "\n\n" + stack.toString())
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun read(context: Context): String? {
        val f = file(context.applicationContext)
        return if (f.exists()) f.readText() else null
    }

    fun clear(context: Context) {
        try {
            file(context.applicationContext).delete()
        } catch (_: Throwable) {
        }
    }

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)
}
