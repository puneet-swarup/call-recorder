package com.callrecorder

import android.view.View
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Launches the real activity on the JVM. This is the closest thing to a device
 * test available here: it catches missing views, theme attribute failures and
 * crashes during onCreate, which is where the last three bugs lived.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MainActivityTest {

    @Test
    fun activityStartsAndBindsItsViews() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertNotNull("toolbar missing", activity.findViewById(R.id.toolbar))
        assertNotNull("storage line missing", activity.findViewById(R.id.storageText))
        assertNotNull("recordings list missing", activity.findViewById(R.id.recordingsContainer))
        assertNotNull("empty state missing", activity.findViewById(R.id.recordingsEmpty))
        assertNotNull("record button missing", activity.findViewById(R.id.fabRecord))
    }

    @Test
    fun listsRecordingsAlreadyOnDisk() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = java.io.File(context.filesDir, "recordings").apply { mkdirs() }
        dir.resolve("2026-01-01_10-00-00_IN_9999999999.wav").writeBytes(ByteArray(4096))
        dir.resolve("2026-01-02_11-30-00_OUT_9999999999.wav").writeBytes(ByteArray(2048))

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val container = activity.findViewById<LinearLayout>(R.id.recordingsContainer)
        assertEquals("both recordings should be listed", 2, container.childCount)
        assertEquals("empty state should be hidden", View.GONE, activity.findViewById<View>(R.id.emptyState).visibility)
    }

    @Test
    fun toolbarMenuOffersTheExpectedActions() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val menu = androidx.appcompat.view.menu.MenuBuilder(activity)
        activity.onCreateOptionsMenu(menu)
        assertTrue("menu should have at least 5 entries", menu.size() >= 5)
        val titles = (0 until menu.size()).map { menu.getItem(it).title.toString() }
        assertTrue("settings missing: $titles", titles.any { it.contains("Settings") })
        assertTrue("update check missing: $titles", titles.any { it.contains("update", ignoreCase = true) })
    }

    @Test
    fun settingsScreenStarts() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        assertNotNull(activity.findViewById(R.id.formatGroup))
        assertNotNull(activity.findViewById(R.id.qualityGroup))
        assertNotNull(activity.findViewById(R.id.storagePath))
    }
}
