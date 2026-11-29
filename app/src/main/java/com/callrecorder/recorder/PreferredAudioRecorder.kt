package com.callrecorder.recorder

import android.content.Context
import android.util.Log
import com.callrecorder.model.RecorderConfig
import com.callrecorder.model.RecordingFormat
import com.callrecorder.shizuku.ShizukuRecorder
import java.io.File

/**
 * Picks the Shizuku (shell-identity) path when it is available and authorised,
 * and falls back to the plain MediaRecorder path otherwise, mid-call and without
 * losing the recording.
 */
class PreferredAudioRecorder(
    context: Context,
    private val shizukuPreferred: () -> Boolean,
) : AudioRecorder {

    private val shizuku = ShizukuRecorder(context.applicationContext)
    private val shizukuRecorder = ShizukuAudioRecorder(shizuku)
    private val media = MediaRecorderAudioRecorder()

    private var usingShizuku = false

    override var isRecording: Boolean = false
        private set

    @Volatile
    var lastUsedSourceName: String? = null
        private set

    fun willUseShizuku(): Boolean = try {
        shizukuPreferred() && shizuku.isSupported && shizuku.hasPermission
    } catch (e: Throwable) {
        false
    }

    fun prepare() {
        if (willUseShizuku()) {
            Thread({ shizuku.bind() }, "shizuku-bind").start()
        }
    }

    override fun start(config: RecorderConfig, outputFile: File) {
        if (willUseShizuku()) {
            try {
                shizukuRecorder.start(config, outputFile)
                usingShizuku = true
                isRecording = true
                lastUsedSourceName = shizukuRecorder.lastUsedSourceName
                Log.i(TAG, "recording through Shizuku (" + lastUsedSourceName + ")")
                return
            } catch (e: Throwable) {
                Log.w(TAG, "Shizuku capture failed, falling back to MediaRecorder", e)
                try {
                    shizukuRecorder.stop()
                } catch (_: Throwable) {
                }
                usingShizuku = false
            }
        }
        media.start(config, outputFile)
        isRecording = true
        lastUsedSourceName = media.lastUsedSourceName
    }

    override fun stop() {
        if (usingShizuku) shizukuRecorder.stop() else media.stop()
        usingShizuku = false
        isRecording = false
    }

    fun maxAmplitude(): Int =
        if (usingShizuku) shizukuRecorder.maxAmplitude() else media.maxAmplitude()

    fun release() {
        try {
            shizuku.unbind()
        } catch (_: Throwable) {
        }
    }

    fun forcedFormat(config: RecorderConfig): RecordingFormat =
        if (willUseShizuku()) RecordingFormat.WAV_PCM else config.format

    companion object {
        private const val TAG = "PreferredRecorder"
    }
}
