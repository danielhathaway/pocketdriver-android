package com.example.wifibluetoothrecorder

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.util.concurrent.Executors

internal class RecordingCsvExporter {
    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun export(context: Context, uri: Uri, recordingId: Long? = null, canStart: () -> Boolean = { true }) {
        val app = context.applicationContext
        worker.execute {
            if (!canStart()) return@execute
            val message = try {
                val stream = app.contentResolver.openOutputStream(uri) ?: error("Cannot open destination")
                stream.bufferedWriter(Charsets.UTF_8).use { RecordingStore.get(app).export(it, recordingId) }
                app.getString(R.string.export_success)
            } catch (e: Exception) {
                app.getString(R.string.export_error, e.message)
            }
            mainHandler.post { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
        }
    }

    fun close() = worker.shutdown()
}
