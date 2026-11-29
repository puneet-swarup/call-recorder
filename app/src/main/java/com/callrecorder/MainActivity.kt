package com.callrecorder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.callrecorder.model.RecordingFormat
import com.callrecorder.recorder.MediaRecorderAudioRecorder
import com.callrecorder.settings.SettingsRepository
import com.callrecorder.update.UpdateChecker
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Home screen: the list of recordings, the way the original app worked.
 * Everything configurable lives behind the menu button, in SettingsActivity.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var settings: SettingsRepository

    private lateinit var toolbar: androidx.appcompat.widget.Toolbar
    private lateinit var storageText: TextView
    private lateinit var fabRecord: com.google.android.material.floatingactionbutton.FloatingActionButton
    private lateinit var recordingsContainer: LinearLayout
    private lateinit var recordingsEmpty: TextView
    private lateinit var emptyState: View
    private lateinit var btnChooseFolderHome: Button

    private var player: MediaPlayer? = null
    private var rendered: List<Item> = emptyList()
    private val playButtons = HashMap<String, Button>()
    private var scanMediaCount = -1
    private var scanFolderState = "not chosen"
    private var scanMediaPermission = false
    private var playingKey: String? = null

    private var testRecorder: MediaRecorderAudioRecorder? = null
    private var testFile: File? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private data class Item(
        val key: String,
        val name: String,
        val date: String,
        val size: String,
        val file: File?,
        val uri: Uri?,
    )

    private val folderPicker = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            settings.save(settings.load().copy(storageFolderUri = uri.toString()))
            toast(getString(R.string.storage_choose))
        } catch (e: Exception) {
            toast(getString(R.string.playback_error))
        }
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = SettingsRepository(this)
        setContentView(R.layout.activity_main)
        bindViews()
        wireListeners()
        requestPermissionsIfNeeded()
        if (intent?.getBooleanExtra(EXTRA_CHECK_UPDATES, false) == true) {
            checkForUpdates()
        }
        showLastCrashIfAny()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopTestRecording()
        releasePlayer()
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun bindViews() {
        toolbar = findViewById(R.id.toolbar)
        storageText = findViewById(R.id.storageText)
        fabRecord = findViewById(R.id.fabRecord)
        recordingsContainer = findViewById(R.id.recordingsContainer)
        recordingsEmpty = findViewById(R.id.recordingsEmpty)
        emptyState = findViewById(R.id.emptyState)
        btnChooseFolderHome = findViewById(R.id.btnChooseFolderHome)
        setSupportActionBar(toolbar)
    }

    private fun wireListeners() {
        fabRecord.setOnClickListener { onToggleClicked() }
        btnChooseFolderHome.setOnClickListener { folderPicker.launch(null) }
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menu.add(0, MENU_TOGGLE, 0, R.string.btn_start)
        menu.add(0, MENU_SHIZUKU, 1, R.string.menu_shizuku)
        menu.add(0, MENU_TEST, 2, R.string.menu_test)
        menu.add(0, MENU_SHARE, 3, R.string.menu_share_all)
        menu.add(0, MENU_UPDATE, 4, R.string.menu_check_updates)
        menu.add(0, MENU_SPEAKER, 5, R.string.menu_speaker)
        menu.add(0, MENU_DIAGNOSTICS, 6, R.string.menu_diagnostics)
        menu.add(0, MENU_SETTINGS, 6, R.string.menu_settings)
        return true
    }

    override fun onPrepareOptionsMenu(menu: android.view.Menu): Boolean {
        menu.findItem(MENU_TOGGLE)?.setTitle(
            if (settings.isRecorderEnabled()) R.string.btn_stop else R.string.btn_start,
        )
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean = when (item.itemId) {
        MENU_TOGGLE -> { onToggleClicked(); true }
        MENU_SHIZUKU -> {
            val now = !settings.isShizukuEnabled()
            settings.setShizukuEnabled(now)
            val message = when {
                !now -> getString(R.string.shizuku_off)
                com.callrecorder.shizuku.ShizukuRecorder(this).let { it.isSupported && it.hasPermission } ->
                    getString(R.string.shizuku_ready)
                else -> getString(R.string.shizuku_unavailable)
            }
            showStatus(message)
            true
        }
        MENU_TEST -> {
            if (testRecorder == null) startTestRecording() else stopTestRecording()
            true
        }
        MENU_SHARE -> { shareAll(); true }
        MENU_UPDATE -> { checkForUpdates(); true }
        MENU_SPEAKER -> {
            val now = !settings.isForceSpeaker()
            settings.setForceSpeaker(now)
            showStatus(getString(if (now) R.string.speaker_on else R.string.speaker_off))
            true
        }
        MENU_DIAGNOSTICS -> {
            val report = Diagnostics.report(this)
            val clipboard = getSystemService(android.content.ClipboardManager::class.java)
            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("diagnostics", report))
            showStatus(report)
            true
        }
        MENU_SETTINGS -> { startActivity(Intent(this, SettingsActivity::class.java)); true }
        else -> super.onOptionsItemSelected(item)
    }

    private fun onToggleClicked() {
        val nowEnabled = !settings.isRecorderEnabled()
        settings.setRecorderEnabled(nowEnabled)
        if (nowEnabled) {
            CallRecorderService.arm(this)
            if (!isAccessibilityServiceEnabled()) {
                showAccessibilityPrompt()
            }
        } else {
            stopService(Intent(this, CallRecorderService::class.java))
        }
        refresh()
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expected = packageName + "/" + com.callrecorder.call.CallAudioAccessibilityService::class.java.name
        val enabled = android.provider.Settings.Secure.getString(
            contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun showAccessibilityPrompt() {
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.accessibility_title)
            .setMessage(R.string.accessibility_message)
            .setPositiveButton(R.string.accessibility_open_settings) { _, _ ->
                try {
                    startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } catch (_: Exception) {
                    toast(getString(R.string.accessibility_open_settings))
                }
            }
            .setNegativeButton(R.string.accessibility_later, null)
            .show()
    }

    // ------------------------------------------------------------- recordings

    private fun refresh() {
        storageText.text = freeSpaceText()
        invalidateOptionsMenu()
        scanMediaPermission = hasExternalAudioPermission()
        val local = collectLocal()
        buildList(local)
        ioExecutor.execute {
            val found = mutableListOf<Item>()
            val folder = try {
                collectFromChosenFolder()
            } catch (e: Throwable) {
                scanFolderState = "error: " + (e.message ?: e.javaClass.simpleName)
                emptyList()
            }
            if (settings.load().storageFolderUri == null) {
                scanFolderState = "not chosen"
            } else if (folder.isEmpty() && !scanFolderState.startsWith("error")) {
                scanFolderState = "0 audio files (permission may have been lost)"
            } else if (folder.isNotEmpty()) {
                scanFolderState = folder.size.toString() + " files"
            }
            found.addAll(folder)
            val media = try {
                collectExternal()
            } catch (e: Throwable) {
                scanMediaCount = -1
                emptyList()
            }
            scanMediaCount = media.size
            found.addAll(media)
            val seen = HashSet<String>()
            val unique = found.filter { seen.add(it.key) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                buildList(local + unique)
                updateEmptyMessage()
            }
        }
    }

    private fun buildList(items: List<Item>) {
        val capped = items.take(150)
        rendered = capped
        playButtons.clear()
        recordingsContainer.removeAllViews()
        emptyState.visibility = if (capped.isEmpty()) View.VISIBLE else View.GONE
        if (capped.isEmpty()) updateEmptyMessage()
        capped.forEach { item ->
            // One bad row must not take the whole screen down with it.
            try {
                recordingsContainer.addView(buildRow(item))
            } catch (e: Throwable) {
                android.util.Log.w("MainActivity", "could not render " + item.name, e)
            }
        }
    }

    /** Says why nothing is listed instead of leaving a blank screen. */
    private fun updateEmptyMessage() {
        val media = if (scanMediaCount < 0) "error" else scanMediaCount.toString()
        val permission = if (scanMediaPermission) "granted" else "DENIED"
        recordingsEmpty.text = getString(R.string.recordings_empty) +
            "\n\nMedia index: " + media + " (permission " + permission + ")" +
            "\nFolder: " + scanFolderState +
            "\nPrivate: " + collectLocal().size
    }

    private fun buildRow(item: Item): View {
        val playing = playingKey == item.key
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 20, 16, 20)
            isClickable = true
            setOnClickListener { togglePlay(item) }
        }

        val line1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        line1.addView(TextView(this).apply {
            text = item.name
            textSize = 18f
            setTextColor(0xFF1A1A1A.toInt())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        line1.addView(TextView(this).apply {
            text = if (playing) "\u25A0" else "\u25B6"
            textSize = 14f
            setPadding(12, 0, 0, 0)
        })
        row.addView(line1)

        val line2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, 6, 0, 0)
        }
        line2.addView(View(this).apply {
            setBackgroundColor(0xFF00C853.toInt())
            layoutParams = LinearLayout.LayoutParams(14, 14).apply { marginEnd = 12 }
        })
        line2.addView(TextView(this).apply {
            text = item.date
            textSize = 12f
            setTextColor(0xFF888888.toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        line2.addView(TextView(this).apply {
            text = item.size
            textSize = 12f
            setTextColor(0xFF888888.toInt())
        })
        row.addView(line2)

        return row
    }

    private fun collectLocal(): List<Item> {
        val dir = File(filesDir, "recordings")
        val files = dir.listFiles { f -> f.isFile && !f.name.startsWith(".") } ?: emptyArray()
        return files.sortedByDescending { it.lastModified() }.map { file ->
            Item(
                key = file.absolutePath,
                name = file.name,
                date = describeDate(file.lastModified()),
                size = describeSize(file.length()),
                file = file,
                uri = null,
            )
        }
    }

    /**
     * Recordings already on the phone, including the ones carried over from the
     * previous handset. MediaStore indexes them, so no folder permission is needed
     * beyond audio read access.
     */
    /** Audio already sitting in the folder the user picked in Settings. */
    private fun collectFromChosenFolder(): List<Item> {
        val treeUri = settings.load().storageFolderUri ?: return emptyList()
        val uri = Uri.parse(treeUri)
        val permitted = contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission
        }
        if (!permitted) {
            // The permission dies with the app's data, so after a reinstall this
            // folder is dead weight: clear it and let the user pick again.
            settings.save(settings.load().copy(storageFolderUri = null))
            return emptyList()
        }
        return com.callrecorder.storage.SafStore.listAudio(this, uri)
            .take(100)
            .mapNotNull { doc ->
                val name = doc.name ?: return@mapNotNull null
                Item(
                    key = doc.uri.toString(),
                    name = name,
                    date = describeDate(doc.lastModified()),
                    size = describeSize(doc.length()),
                    file = null,
                    uri = doc.uri,
                )
            }
    }

    private fun collectExternal(): List<Item> {
        if (!hasExternalAudioPermission()) return emptyList()
        val results = mutableListOf<Item>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
        )
        contentResolver.query(collection, projection, null, null, "${MediaStore.Audio.Media.DATE_MODIFIED} DESC")
            ?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
                var count = 0
                while (cursor.moveToNext() && count < 100) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: continue
                    val size = cursor.getLong(sizeCol)
                    val modified = cursor.getLong(dateCol) * 1000
                    val uri = android.content.ContentUris.withAppendedId(collection, id)
                    results.add(
                        Item(
                            key = uri.toString(),
                            name = name,
                            date = describeDate(modified),
                            size = describeSize(size),
                            file = null,
                            uri = uri,
                        ),
                    )
                    count++
                }
            }
        return results
    }

    /**
     * The old filter only matched names containing "call", which missed the
     * previous app's files. Accept anything that looks like a recording.
     */
    private fun looksLikeRecording(name: String): Boolean {
        val lower = name.lowercase()
        if (lower.contains("callrec") || lower.contains("call record") ||
            lower.contains("callrecord") || lower.contains("recorder")
        ) {
            return true
        }
        if (lower.startsWith("call") || lower.contains("_in_") || lower.contains("_out_")) {
            return true
        }
        return Regex("\\d{4}-\\d{2}-\\d{2}[_ ]\\d{2}[-:]\\d{2}").containsMatchIn(name)
    }

    private fun describeDate(modified: Long): String =
        SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.US).format(Date(modified))

    private fun describeSize(size: Long): String {
        val kb = size / 1024
        return if (kb > 1024) String.format(Locale.US, "%.1f MB", kb / 1024.0) else "$kb kB"
    }

    private fun freeSpaceText(): String {
        return try {
            val stat = android.os.StatFs(filesDir.absolutePath)
            val freeGb = stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
            String.format(Locale.US, "%.1f GB free", freeGb)
        } catch (_: Exception) {
            ""
        }
    }

    private fun togglePlay(item: Item) {
        if (playingKey == item.key) {
            releasePlayer()
            refreshPlayIcons()
            return
        }
        releasePlayer()
        val player = MediaPlayer()
        this.player = player
        try {
            if (item.file != null) {
                player.setDataSource(item.file.absolutePath)
            } else {
                player.setDataSource(this, item.uri!!)
            }
            player.setOnPreparedListener {
                it.start()
                playingKey = item.key
                refreshPlayIcons()
            }
            player.setOnCompletionListener {
                releasePlayer()
                refreshPlayIcons()
            }
            player.setOnErrorListener { _, what, extra ->
                releasePlayer()
                refreshPlayIcons()
                toast(getString(R.string.playback_error) + " (" + what + "/" + extra + ")")
                true
            }
            player.prepareAsync()
        } catch (e: Exception) {
            releasePlayer()
            refreshPlayIcons()
            toast(getString(R.string.playback_error) + ": " + (e.message ?: e.javaClass.simpleName))
        }
    }

    /** Updates the arrows in place; never rebuilds the list, which used to blank it. */
    private fun refreshPlayIcons() {
        playButtons.forEach { (key, button) ->
            button.text = if (playingKey == key) "\u25A0" else "\u25B6"
        }
    }

    private fun currentItems(): List<Item> = rendered

    private fun releasePlayer() {
        try {
            player?.release()
        } catch (_: Exception) {
        }
        player = null
        playingKey = null
    }

    private fun shareAll() {
        val files = collectLocal().mapNotNull { it.file }.take(20)
        if (files.isEmpty()) {
            toast(getString(R.string.recordings_empty))
            return
        }
        val uris = ArrayList(files.map {
            androidx.core.content.FileProvider.getUriForFile(this, packageName + ".recordings", it)
        })
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "audio/*"
                putExtra(Intent.EXTRA_STREAM, uris[0])
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "audio/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.sharing_title)))
        } catch (_: Exception) {
            toast(getString(R.string.sharing_no_app))
        }
    }

    // ------------------------------------------------------------------ updates

    private fun checkForUpdates() {
        toast(getString(R.string.updates_checking))
        ioExecutor.execute {
            val fetcher = UpdateChecker.Fetcher { url: String -> httpGet(url) }
            val result = try {
                UpdateChecker(BuildConfig.VERSION_NAME, fetcher).check()
            } catch (e: Exception) {
                UpdateChecker.Result.Failure(e.message ?: "unknown")
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is UpdateChecker.Result.UpdateAvailable -> offerUpdate(result)
                    is UpdateChecker.Result.UpToDate -> showStatus(
                        getString(R.string.updates_up_to_date) + "\n\n" +
                            "Installed: " + BuildConfig.VERSION_NAME +
                            " (" + BuildConfig.VERSION_CODE + ")\n" +
                            "Latest release: " + result.latestVersion,
                    )
                    is UpdateChecker.Result.NoReleases -> showStatus(getString(R.string.updates_no_releases))
                    is UpdateChecker.Result.Failure -> showStatus(
                        getString(R.string.updates_error) + "\n\n" + result.reason,
                    )
                }
            }
        }
    }

    /** A black screen is usually a crash; show what it was instead of guessing. */
    private fun showLastCrashIfAny() {
        val trace = CrashLogger.read(this) ?: return
        val view = TextView(this).apply {
            text = trace
            textSize = 11f
            setPadding(24, 16, 24, 16)
            setTextIsSelectable(true)
        }
        val scroll = android.widget.ScrollView(this).apply { addView(view) }
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.crash_title)
            .setView(scroll)
            .setPositiveButton(R.string.crash_copy) { _, _ ->
                val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("crash", trace))
                CrashLogger.clear(this)
            }
            .setNegativeButton(R.string.crash_dismiss) { _, _ -> CrashLogger.clear(this) }
            .show()
    }

    private fun showStatus(message: String) {
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.notification_title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun offerUpdate(update: UpdateChecker.Result.UpdateAvailable) {
        val message = if (update.apkUrl == null) {
            getString(R.string.updates_available, update.latestVersion) + "\n" +
                getString(R.string.updates_no_apk)
        } else {
            getString(R.string.updates_available, update.latestVersion)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.notification_title)
            .setMessage(message)
            .setPositiveButton(R.string.updates_install) { _, _ ->
                if (update.apkUrl != null) downloadAndInstall(update.apkUrl) else openUrl(update.releaseUrl)
            }
            .setNegativeButton(R.string.accessibility_later, null)
            .show()
    }

    private fun downloadAndInstall(url: String) {
        toast(getString(R.string.updates_downloading))
        ioExecutor.execute {
            val file = try {
                val dir = File(cacheDir, "updates").apply { mkdirs() }
                val target = File(dir, "call-recorder-update.apk")
                val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                connection.connectTimeout = 15_000
                connection.readTimeout = 30_000
                connection.instanceFollowRedirects = true
                connection.setRequestProperty("User-Agent", "call-recorder")
                connection.inputStream.use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                connection.disconnect()
                target
            } catch (e: Exception) {
                runOnUiThread { toast(getString(R.string.updates_error) + " " + (e.message ?: "")) }
                return@execute
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                launchInstaller(file)
            }
        }
    }

    /**
     * Android will not install an APK without the user turning on "install unknown
     * apps" for this app, so ask for that first and come back.
     */
    private fun launchInstaller(file: File) {
        if (android.os.Build.VERSION.SDK_INT >= 26 &&
            !packageManager.canRequestPackageInstalls()
        ) {
            toast(getString(R.string.updates_allow_install))
            try {
                startActivity(
                    Intent(
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + packageName),
                    ),
                )
            } catch (_: Exception) {
                toast(getString(R.string.updates_error))
            }
            return
        }
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                this,
                packageName + ".recordings",
                file,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            toast(getString(R.string.updates_error) + " " + (e.message ?: ""))
        }
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            toast(getString(R.string.updates_error))
        }
    }

    private fun httpGet(url: String): String {
        val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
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

    // ---------------------------------------------------------- test recording

    private fun startTestRecording() {
        try {
            val dir = File(filesDir, "recordings").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(Date())
            val file = File(dir, "test_" + stamp + ".wav")
            val recorder = MediaRecorderAudioRecorder()
            recorder.start(settings.load().copy(format = RecordingFormat.WAV_PCM), file)
            testRecorder = recorder
            testFile = file
            toast(getString(R.string.notification_recording))
            handler.postDelayed({ stopTestRecording() }, 5000)
        } catch (e: Exception) {
            toast(getString(R.string.test_recording_failed) + ": " + (e.message ?: ""))
            testRecorder = null
        }
    }

    private fun stopTestRecording() {
        val recorder = testRecorder ?: return
        testRecorder = null
        handler.removeCallbacksAndMessages(null)
        try {
            recorder.stop()
        } catch (_: Exception) {
        }
        testFile = null
        refresh()
    }

    // ---------------------------------------------------------------- plumbing

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun hasExternalAudioPermission(): Boolean {
        val permission = if (android.os.Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasPermissions(): Boolean =
        requiredPermissions().all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

    private fun requiredPermissions(): List<String> {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
        )
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        return perms
    }

    private fun requestPermissionsIfNeeded() {
        val missing = requiredPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), PERMISSION_REQUEST_CODE)
        } else {
            refresh()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    companion object {
        private const val PERMISSION_REQUEST_CODE = 1001
        const val EXTRA_CHECK_UPDATES = "check_updates"
        private const val MENU_TOGGLE = 1
        private const val MENU_SHIZUKU = 2
        private const val MENU_TEST = 6
        private const val MENU_SHARE = 3
        private const val MENU_UPDATE = 4
        private const val MENU_SPEAKER = 8
        private const val MENU_DIAGNOSTICS = 7
        private const val MENU_SETTINGS = 5
    }
}
