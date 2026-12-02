package com.example.wifibluetoothrecorder

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import java.text.DateFormat
import java.util.Date

class RecordingMapActivity : AppCompatActivity() {
    private val exports = RecordingCsvExporter()
    private lateinit var loader: RecordingMapLoader
    private lateinit var renderer: RecordingMapRenderer
    private var recordingId = 0L
    private var selectedTab = RecordingTab.MAP
    private var resumed = false
    private var onlineTiles = false
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) exports.export(this, uri, recordingId)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recordingId = savedInstanceState?.getLong("recording_id") ?: intent.getLongExtra("recording_id", 0)
        if (recordingId <= 0) {
            finish()
            return
        }
        val groupType = intent.getStringExtra("group_type")
        val groupKey = intent.getStringExtra("group_key")
        val group = if (groupType != null && groupKey != null) {
            RecordingMapLoader.GroupSelection(groupType, groupKey)
        } else null
        val restoredTab = savedInstanceState?.getInt("tab_position") ?: 0
        selectedTab = RecordingTab.entries[restoredTab.coerceIn(0, RecordingTab.entries.lastIndex)]

        setContentView(R.layout.activity_recording_map)
        fitSystemBars()
        loader = RecordingMapLoader(this, recordingId)
        renderer = RecordingMapRenderer(findViewById(R.id.mapHost))
        configureMapControls()
        setOnlineTiles(savedInstanceState?.getBoolean("online_tiles") == true)
        configureTabs(group != null)
        loader.loadMap(group) { result -> result.onSuccess(::showMap).onFailure(::showMapError) }
    }

    private fun configureMapControls() {
        findViewById<View>(R.id.mapFrame).clipToOutline = true
        findViewById<MaterialToolbar>(R.id.mapToolbar).apply {
            title = intent.getStringExtra("group_title") ?: getString(R.string.recording_title, recordingId)
            menu.add(R.string.export_recording).apply {
                setIcon(R.drawable.ic_export)
                setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                setOnMenuItemClickListener { chooseExportDestination(); true }
            }
            setNavigationOnClickListener { finish() }
            menu.add(R.string.map_privacy).apply {
                setIcon(R.drawable.ic_info)
                setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                setOnMenuItemClickListener {
                    showPrivacyPolicy()
                    true
                }
            }
        }
        findViewById<Button>(R.id.exportRecordingButton).setOnClickListener { chooseExportDestination() }
        findViewById<View>(R.id.mapAttribution).setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/copyright")))
            } catch (_: ActivityNotFoundException) { }
        }
        findViewById<View>(R.id.zoomInButton).setOnClickListener { renderer.zoomIn() }
        findViewById<View>(R.id.zoomOutButton).setOnClickListener { renderer.zoomOut() }
        findViewById<Button>(R.id.onlineTilesButton).setOnClickListener {
            if (onlineTiles) {
                setOnlineTiles(false)
            } else {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.online_tiles_enable)
                    .setMessage(R.string.online_tiles_disclosure)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.online_tiles_enable) { _, _ -> setOnlineTiles(true) }
                    .show()
            }
        }
    }

    private fun setOnlineTiles(enabled: Boolean) {
        onlineTiles = enabled
        renderer.setOnlineTiles(enabled)
        findViewById<Button>(R.id.onlineTilesButton).setText(
            if (enabled) R.string.online_tiles_disable else R.string.online_tiles_enable
        )
    }

    private fun chooseExportDestination() {
        export.launch("PocketDriver-recording-$recordingId.csv")
    }

    private fun configureTabs(groupOnly: Boolean) {
        findViewById<RecyclerView>(R.id.recordsList).apply {
            layoutManager = LinearLayoutManager(this@RecordingMapActivity)
            itemAnimator = null
        }
        val tabs = findViewById<TabLayout>(R.id.recordingTabs)
        if (groupOnly) {
            tabs.visibility = View.GONE
            findViewById<View>(R.id.mapSummary).visibility = View.GONE
            selectedTab = RecordingTab.MAP
            return
        }
        RecordingTab.entries.forEach { tab -> tabs.addTab(tabs.newTab().setText(tab.label)) }
        tabs.selectTab(tabs.getTabAt(selectedTab.ordinal))
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) { showTab(RecordingTab.entries[tab.position]) }
            override fun onTabUnselected(tab: TabLayout.Tab) { }
            override fun onTabReselected(tab: TabLayout.Tab) {
                val selected = RecordingTab.entries[tab.position]
                if (selected != RecordingTab.MAP) showTab(selected)
            }
        })
        showTab(selectedTab)
    }

    private fun showTab(tab: RecordingTab) {
        selectedTab = tab
        val showMap = tab == RecordingTab.MAP
        findViewById<View>(R.id.mapPanel).visibility = if (showMap) View.VISIBLE else View.GONE
        findViewById<View>(R.id.listPanel).visibility = if (showMap) View.GONE else View.VISIBLE
        renderer.setActive(resumed && showMap)
        if (showMap) {
            loader.clearTab()
            return
        }

        findViewById<View>(R.id.groupsProgress).visibility = View.VISIBLE
        findViewById<View>(R.id.groupsEmpty).visibility = View.GONE
        findViewById<View>(R.id.recordsList).visibility = View.GONE
        findViewById<TextView>(R.id.groupsSummary).setText(R.string.records_loading)
        findViewById<View>(R.id.vendorHint).visibility =
            if (tab == RecordingTab.BLUETOOTH) View.VISIBLE else View.GONE
        loader.loadTab(tab) { result -> result.onSuccess(::showGroups).onFailure(::showGroupsError) }
    }

    private fun showGroups(data: RecordingMapLoader.TabData) {
        val groups = data.groups
        findViewById<View>(R.id.groupsProgress).visibility = View.GONE
        findViewById<TextView>(R.id.groupsSummary).text = getString(
            R.string.groups_summary, UiFormat.number(groups.size.toLong()), UiFormat.number(groups.sumOf { it.count })
        )
        findViewById<RecyclerView>(R.id.recordsList).apply {
            adapter = SignalGroupAdapter(groups, data.vendors, ::openGroup)
            visibility = if (groups.isEmpty()) View.GONE else View.VISIBLE
        }
        findViewById<TextView>(R.id.groupsEmpty).apply {
            setText(R.string.no_groups)
            visibility = if (groups.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun openGroup(group: SignalGroup, name: String, detail: String) {
        startActivity(
            Intent(this, RecordingMapActivity::class.java)
                .putExtra("recording_id", recordingId)
                .putExtra("group_type", group.type)
                .putExtra("group_key", group.key)
                .putExtra("group_title", name)
                .putExtra("group_detail", detail)
        )
    }

    private fun showGroupsError(error: Throwable) {
        findViewById<View>(R.id.groupsProgress).visibility = View.GONE
        findViewById<TextView>(R.id.groupsSummary).setText(R.string.error_title)
        findViewById<TextView>(R.id.groupsEmpty).apply {
            text = getString(R.string.groups_error, error.message)
            visibility = View.VISIBLE
        }
    }

    private fun showMap(data: RecordingMapLoader.MapData) {
        val recording = data.recording
        val points = data.points
        findViewById<View>(R.id.mapProgress).visibility = View.GONE
        findViewById<MaterialToolbar>(R.id.mapToolbar).subtitle = intent.getStringExtra("group_detail")
            ?: DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(recording.started))
        findViewById<TextView>(R.id.mapWifiValue).apply {
            text = UiFormat.number(recording.wifi)
            contentDescription = getString(R.string.wifi_accessibility, text)
        }
        findViewById<TextView>(R.id.mapBluetoothValue).apply {
            text = UiFormat.number(recording.bluetooth)
            contentDescription = getString(R.string.bluetooth_accessibility, text)
        }
        findViewById<TextView>(R.id.mapDistanceValue).apply {
            text = UiFormat.distance(this@RecordingMapActivity, recording.distance)
            contentDescription = getString(R.string.distance_accessibility, text)
        }
        findViewById<TextView>(R.id.mapCountText).text = getString(R.string.map_points, UiFormat.number(points.size.toLong()))
        findViewById<Button>(R.id.exportRecordingButton).isEnabled = true
        if (points.isEmpty()) {
            findViewById<View>(R.id.mapEmptyState).visibility = View.VISIBLE
        } else {
            renderer.showPoints(points)
            findViewById<View>(R.id.onlineTilesButton).visibility = View.VISIBLE
        }
    }

    private fun showMapError(error: Throwable) {
        findViewById<View>(R.id.mapProgress).visibility = View.GONE
        findViewById<View>(R.id.mapCountText).visibility = View.GONE
        findViewById<View>(R.id.mapEmptyState).visibility = View.VISIBLE
        findViewById<TextView>(R.id.mapEmptyTitle).setText(R.string.error_title)
        findViewById<TextView>(R.id.mapEmptyBody).text = getString(R.string.map_error, error.message)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong("recording_id", recordingId)
        outState.putInt("tab_position", selectedTab.ordinal)
        outState.putBoolean("online_tiles", onlineTiles)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (::renderer.isInitialized) renderer.setActive(selectedTab == RecordingTab.MAP)
    }

    override fun onPause() {
        resumed = false
        if (::renderer.isInitialized) renderer.setActive(false)
        super.onPause()
    }

    override fun onDestroy() {
        if (::loader.isInitialized) loader.close()
        if (::renderer.isInitialized) renderer.close()
        exports.close()
        super.onDestroy()
    }
}
