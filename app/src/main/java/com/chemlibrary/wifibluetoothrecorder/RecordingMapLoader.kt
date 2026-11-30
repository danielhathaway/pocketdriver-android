package com.example.wifibluetoothrecorder

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import org.osmdroid.util.GeoPoint
import java.util.concurrent.Executors

internal enum class RecordingTab(@StringRes val label: Int, val type: String? = null) {
    MAP(R.string.tab_map),
    WIFI(R.string.tab_wifi, "wifi"),
    BLUETOOTH(R.string.tab_bluetooth, "bluetooth"),
    GPS(R.string.tab_gps, "location")
}

/** Loads map and tab data off the main thread and delivers results on the main thread. */
internal class RecordingMapLoader(context: Context, private val recordingId: Long) {
    data class GroupSelection(val type: String, val key: String)
    data class MapData(val recording: Recording, val points: List<GeoPoint>)
    data class TabData(val groups: List<SignalGroup>, val vendors: MacVendors?)

    private val app = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tabVersion = 0
    private var closed = false

    fun loadMap(group: GroupSelection?, onResult: (Result<MapData>) -> Unit) {
        read(onResult) { database ->
            val recording = database.recording(recordingId)
                ?: error(app.getString(R.string.recording_not_found, recordingId))
            val points = if (group == null) database.points(recordingId)
            else database.groupPoints(recordingId, group.type, group.key)
            MapData(recording, points.map { GeoPoint(it.latitude, it.longitude) })
        }
    }

    fun loadTab(tab: RecordingTab, onResult: (Result<TabData>) -> Unit) {
        val type = requireNotNull(tab.type)
        val version = ++tabVersion
        read({ result -> if (tabVersion == version) onResult(result) }) { database ->
            val groups = database.groups(recordingId, type)
            val vendors = if (tab == RecordingTab.BLUETOOTH) VendorDirectory.get(app) else null
            TabData(groups, vendors)
        }
    }

    fun clearTab() { tabVersion++ }

    private fun <T> read(onResult: (Result<T>) -> Unit, query: (RecordingStore) -> T) {
        worker.execute {
            val result = try {
                Result.success(query(RecordingStore.get(app)))
            } catch (e: Exception) {
                Result.failure(e)
            }
            mainHandler.post { if (!closed) onResult(result) }
        }
    }

    fun close() {
        closed = true
        worker.shutdown()
    }
}
