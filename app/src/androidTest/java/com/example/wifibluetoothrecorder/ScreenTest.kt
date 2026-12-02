package com.example.wifibluetoothrecorder

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.tabs.TabLayout
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView

@RunWith(AndroidJUnit4::class)
class ScreenTest {
    @Test fun mainScreenShowsSummaryHistoryAndCsvActions() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<TextView>(R.id.elapsedValue).text.isNotBlank())
                assertTrue(activity.findViewById<TextView>(R.id.wifiValue).contentDescription.contains("Wi-Fi"))
                assertTrue(activity.findViewById<TextView>(R.id.bluetoothValue).contentDescription.contains("Bluetooth"))
                assertTrue(activity.findViewById<TextView>(R.id.distanceValue).contentDescription.isNotBlank())
                assertTrue(activity.findViewById<View>(R.id.historyButton).isClickable)
                assertTrue(activity.findViewById<TextView>(R.id.databaseSizeValue).contentDescription.toString().contains("Database size"))
                assertTrue(activity.findViewById<View>(R.id.manageStorageButton).isEnabled)
                assertTrue(activity.findViewById<Button>(R.id.exportButton).text.contains("CSV"))
                assertFalse(activity.findViewById<Button>(R.id.stopButton).isEnabled)
            }
        }
    }
    @Test fun historyAndMapScreensOpenWithoutRadioPermissions() {
        ActivityScenario.launch(HistoryActivity::class.java).use { scenario ->
            scenario.onActivity { assertFalse(it.isFinishing) }
        }
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val id=RecordingStore.get(context).start()
        RecordingStore.get(context).finish(id)
        val intent=android.content.Intent(context,RecordingMapActivity::class.java).putExtra("recording_id",id)
        ActivityScenario.launch<RecordingMapActivity>(intent).use { scenario ->
            scenario.onActivity {
                assertFalse(it.isFinishing)
                val tabs=it.findViewById<TabLayout>(R.id.recordingTabs)
                assertEquals(4,tabs.tabCount)
                tabs.getTabAt(1)!!.select()
                assertEquals(View.VISIBLE,it.findViewById<View>(R.id.listPanel).visibility)
                assertEquals(View.GONE,it.findViewById<View>(R.id.mapPanel).visibility)
            }
            scenario.recreate()
            scenario.onActivity { assertEquals(1,it.findViewById<TabLayout>(R.id.recordingTabs).selectedTabPosition) }
        }
    }

    @Test fun dismissingRecordingDisclosureLeavesRecordingIdle() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.findViewById<Button>(R.id.startButton).performClick() }
            instrumentation.awaitDialogText(R.string.recording_disclosure_title)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            scenario.onActivity { assertFalse(it.findViewById<Button>(R.id.stopButton).isEnabled) }
        }
    }

    @Test fun openingMapAndDismissingTileDisclosureKeepNetworkDisabled() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val store = RecordingStore.get(context)
        val id = store.start()
        store.append(id, listOf(Observation(100L, "wifi", latitude = 1.0, longitude = 2.0)))
        store.finish(id)

        val intent = Intent(context, RecordingMapActivity::class.java).putExtra("recording_id", id)
        ActivityScenario.launch<RecordingMapActivity>(intent).use { scenario ->
            scenario.awaitScreen("Online tiles control did not appear") {
                it.findViewById<Button>(R.id.onlineTilesButton).isShown
            }
            scenario.onActivity {
                assertFalse(it.mapView().useDataConnection())
                it.findViewById<Button>(R.id.onlineTilesButton).performClick()
                assertFalse(it.mapView().useDataConnection())
            }
            instrumentation.awaitDialogText(R.string.online_tiles_disclosure)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            scenario.onActivity { assertFalse(it.mapView().useDataConnection()) }
        }
    }

    private fun Instrumentation.awaitDialogText(textId: Int) {
        val text = targetContext.getString(textId)
        val deadline = SystemClock.elapsedRealtime() + 5_000L
        do {
            val matches = uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text)
            if (!matches.isNullOrEmpty()) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("Dialog did not show: $text")
    }

    @Test fun wifiTabLoadsWhileTheCsvDestinationIsBlocked() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val store = RecordingStore.get(context)
        val id = store.start()
        store.append(id, listOf(Observation(100L, "wifi", latitude = 1.0, longitude = 2.0)))
        store.finish(id)
        store.finish(store.start())

        val uri = Uri.parse("content://com.example.wifibluetoothrecorder.test.blocking-export/recording.csv")
        val resolver = context.contentResolver
        resolver.call(uri, "reset", null, null)
        val filter = IntentFilter(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addDataType("text/csv")
        }
        val monitor = instrumentation.addMonitor(
            filter, Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri)), true
        )
        val intent = Intent(context, RecordingMapActivity::class.java).putExtra("recording_id", id)
        try {
            ActivityScenario.launch<RecordingMapActivity>(intent).use { scenario ->
                scenario.onActivity { it.mapView().setUseDataConnection(false) }
                scenario.awaitScreen("Map did not enable export") { it.findViewById<Button>(R.id.exportRecordingButton).isEnabled }
                scenario.onActivity { it.findViewById<Button>(R.id.exportRecordingButton).performClick() }
                assertTrue("Export never reached the destination", resolver.call(uri, "await_open", null, null)?.getBoolean("opened") == true)

                scenario.onActivity { it.findViewById<TabLayout>(R.id.recordingTabs).getTabAt(1)!!.select() }
                scenario.awaitScreen("Wi-Fi observations did not load during export") { activity ->
                    val list = activity.findViewById<RecyclerView>(R.id.recordsList)
                    activity.findViewById<View>(R.id.listPanel).visibility == View.VISIBLE &&
                        list.visibility == View.VISIBLE && list.adapter?.itemCount == 1
                }

                resolver.call(uri, "release", null, null)
                val csv = resolver.call(uri, "await_csv", null, null)?.getString("csv")
                assertNotNull("Export did not finish after the destination was released", csv)
                val rows = csv!!.lineSequence().filter { it.isNotEmpty() }.toList()
                assertEquals(2, rows.size)
                assertTrue(rows[1].startsWith("\"$id\","))
                assertTrue(rows[1].contains("\"100\",\"wifi\""))
            }
        } finally {
            resolver.call(uri, "release", null, null)
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test fun restoredListTabDefersFittingMapBoundsUntilTheMapIsShown() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = RecordingStore.get(context)
        val points = listOf(GeoPoint(40.71, -74.00), GeoPoint(40.72, -73.99))
        val id = store.start()
        store.append(id, points.map { Observation(100L, "wifi", latitude = it.latitude, longitude = it.longitude) })
        store.finish(id)

        val intent = Intent(context, RecordingMapActivity::class.java).putExtra("recording_id", id)
        ActivityScenario.launch<RecordingMapActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                activity.mapView().setUseDataConnection(false)
                activity.findViewById<TabLayout>(R.id.recordingTabs).getTabAt(1)!!.select()
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                activity.mapView().setUseDataConnection(false)
                assertEquals(1, activity.findViewById<TabLayout>(R.id.recordingTabs).selectedTabPosition)
            }
            scenario.awaitScreen("Map data did not load behind the restored tab") {
                it.findViewById<Button>(R.id.exportRecordingButton).isEnabled
            }
            scenario.onActivity { activity ->
                assertEquals(0, activity.mapView().width)
                assertEquals(2.0, activity.mapView().zoomLevelDouble, 0.0)
                activity.findViewById<TabLayout>(R.id.recordingTabs).getTabAt(0)!!.select()
            }
            scenario.awaitScreen("Map did not fit both points after layout") { activity ->
                val map = activity.mapView()
                map.width > 0 && map.height > 0 && map.zoomLevelDouble in 10.0..18.0 && points.all { point ->
                    val pixel = map.projection.toPixels(point, null)
                    pixel.x in 0 until map.width && pixel.y in 0 until map.height
                }
            }
        }
    }

    private fun RecordingMapActivity.mapView() = findViewById<FrameLayout>(R.id.mapHost).getChildAt(0) as MapView

    private fun ActivityScenario<RecordingMapActivity>.awaitScreen(
        failure: String,
        condition: (RecordingMapActivity) -> Boolean
    ) {
        val deadline = SystemClock.elapsedRealtime() + 25_000L
        do {
            var matched = false
            onActivity { matched = condition(it) }
            if (matched) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail(failure)
    }

    @Test fun launcherUsesPocketDriverLabelAndAdaptiveIcon() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("PocketDriver",context.applicationInfo.loadLabel(context.packageManager).toString())
        assertTrue(context.applicationInfo.loadIcon(context.packageManager) is android.graphics.drawable.AdaptiveIconDrawable)
    }
}
