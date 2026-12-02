package com.example.wifibluetoothrecorder

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import java.io.File

internal class RecordingMapRenderer(host: FrameLayout) {
    private val map: MapView
    private var active = false
    private var onlineTiles = false
    private var closed = false
    private var pendingCamera: (() -> Unit)? = null
    private val fitCamera = Runnable(::fitCameraIfReady)
    private val onLayout = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
        if (pendingCamera != null) view.post(fitCamera)
    }

    init {
        val context = host.context
        Configuration.getInstance().apply {
            userAgentValue = "PocketDriver (${context.packageName})"
            osmdroidBasePath = File(context.cacheDir, "maps")
            osmdroidTileCache = File(context.cacheDir, "maps/tiles")
        }
        map = MapView(context).apply {
            setUseDataConnection(false)
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(2.0)
        }
        host.addView(map, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        map.addOnLayoutChangeListener(onLayout)
    }

    fun zoomIn() = map.controller.zoomIn()
    fun zoomOut() = map.controller.zoomOut()

    fun showPoints(points: List<GeoPoint>) {
        val markerColor = ContextCompat.getColor(map.context, R.color.app_primary)
        val outlineColor = ContextCompat.getColor(map.context, R.color.app_surface)
        val density = map.resources.displayMetrics.density
        map.overlays.add(object : Overlay() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = markerColor }
            private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = outlineColor }
            private val pixel = Point()

            override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
                if (shadow) return
                val projection = mapView.projection
                for (point in points) {
                    projection.toPixels(point, pixel)
                    canvas.drawCircle(pixel.x.toFloat(), pixel.y.toFloat(), 5f * density, outline)
                    canvas.drawCircle(pixel.x.toFloat(), pixel.y.toFloat(), 3.5f * density, paint)
                }
            }
        })
        pendingCamera = {
            if (points.size == 1) {
                map.controller.setZoom(17.0)
                map.controller.setCenter(points.first())
            } else {
                val padding = minOf((48 * density).toInt(), (map.width - 1) / 2, (map.height - 1) / 2)
                map.zoomToBoundingBox(BoundingBox.fromGeoPoints(points), false, padding, 18.0, null)
            }
        }
        map.post(fitCamera)
    }

    private fun fitCameraIfReady() {
        val camera = pendingCamera ?: return
        if (closed || !active || !map.isShown || !map.isLaidOut || map.width <= 0 || map.height <= 0) return
        pendingCamera = null
        camera()
        map.invalidate()
    }

    fun setActive(active: Boolean) {
        if (this.active == active) return
        this.active = active
        map.setUseDataConnection(active && onlineTiles)
        if (active) {
            map.onResume()
            map.post(fitCamera)
        } else map.onPause()
    }

    fun setOnlineTiles(enabled: Boolean) {
        onlineTiles = enabled
        map.setUseDataConnection(active && enabled)
        map.invalidate()
    }

    fun close() {
        setActive(false)
        closed = true
        pendingCamera = null
        map.removeOnLayoutChangeListener(onLayout)
        map.removeCallbacks(fitCamera)
        map.onDetach()
    }
}
