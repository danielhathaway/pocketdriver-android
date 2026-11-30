package com.example.wifibluetoothrecorder

import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal interface RecordingSessionStore {
    fun start(now: Long = System.currentTimeMillis()): Long
    fun append(id: Long, rows: List<Observation>, distance: Double? = null)
    fun finish(id: Long)
}

/** Serializes a single recording's startup, observation writes, and finalization. */
internal class RecordingSession(
    clock: MeasurementClock,
    private val elapsedNanos: () -> Long,
    private val openStore: () -> RecordingSessionStore,
    private val onReady: () -> Unit,
    private val onFailure: () -> Unit,
    private val writer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
) {
    enum class Phase { IDLE, STARTING, RECORDING, STOPPING }

    data class State(
        val phase: Phase = Phase.IDLE,
        val recordingId: Long? = null,
        val error: String? = null
    )

    // The service can retain just this snapshot after destruction, without retaining the session.
    val status = AtomicReference(State())
    val state: State get() = status.get()

    // The lock serializes state changes and work admission.
    private val lock = Any()
    private var shutdownScheduled = false
    private var periodicFlush: ScheduledFuture<*>? = null

    // These fields are confined to the writer.
    private val signalBuffer = SignalLocationBuffer(clock)
    private var store: RecordingSessionStore? = null
    private var distance = 0.0
    private var previousLocation: TimedLocation? = null

    fun start() {
        synchronized(lock) {
            if (state.phase != Phase.IDLE || shutdownScheduled) return
            status.set(State(Phase.STARTING))
            writer.execute(::open)
        }
    }

    private fun open() {
        val id = try {
            val database = openStore()
            database.start().also { store = database }
        } catch (e: Exception) {
            fail("Cannot open encrypted database: ${e.message}")
            return
        }
        synchronized(lock) {
            if (state.phase == Phase.STOPPING) {
                status.set(state.copy(recordingId = id))
                return
            }
            status.set(State(Phase.RECORDING, recordingId = id))
            periodicFlush = writer.scheduleWithFixedDelay({
                save("Unable to save recording") { database, recordingId -> flushSignals(database, recordingId) }
            }, 1, 1, TimeUnit.SECONDS)
        }
        onReady()
    }

    fun addLocations(locations: List<TimedLocation>) = enqueue { database, id ->
        val rows = mutableListOf<Observation>()
        for (location in locations.sortedBy { it.elapsedNanos }) {
            if (!signalBuffer.addLocation(location)) continue
            val previous = previousLocation
            if (previous == null || location.elapsedNanos > previous.elapsedNanos) {
                if (previous != null) {
                    distance += RecordFormat.distance(
                        TrackPoint(previous.latitude, previous.longitude),
                        TrackPoint(location.latitude, location.longitude)
                    )
                }
                previousLocation = location
            }
            rows += Observation(
                location.timeMillis, "location", latitude = location.latitude, longitude = location.longitude,
                data = JSONObject().put("accuracy_m", location.accuracyMeters)
                    .put("elapsed_realtime_ns", location.elapsedNanos).toString()
            )
        }
        if (rows.isNotEmpty()) database.append(id, rows, distance)
        flushSignals(database, id)
    }

    fun addSignals(signals: List<PendingSignal>) {
        if (signals.isEmpty()) return
        enqueue { database, id ->
            signals.forEach(signalBuffer::add)
            flushSignals(database, id)
        }
    }

    private fun enqueue(block: (RecordingSessionStore, Long) -> Unit) {
        synchronized(lock) {
            val phase = state.phase
            if (phase != Phase.STARTING && phase != Phase.RECORDING) return
            writer.execute { save("Unable to save recording", block) }
        }
    }

    private fun save(message: String, block: (RecordingSessionStore, Long) -> Unit) {
        if (state.error != null) return
        val database = store ?: return
        val id = state.recordingId ?: return
        try {
            block(database, id)
        } catch (e: Exception) {
            fail("$message: ${e.message}")
        }
    }

    private fun flushSignals(database: RecordingSessionStore, id: Long, force: Boolean = false) {
        val rows = signalBuffer.drain(elapsedNanos(), force)
            .map { it.toObservation() }
            .filter { it.hasCoordinates() }
        if (rows.isNotEmpty()) database.append(id, rows)
    }

    private fun fail(message: String) {
        val requestStop = synchronized(lock) {
            if (state.error != null) return
            status.set(state.copy(phase = Phase.STOPPING, error = message))
            !shutdownScheduled
        }
        if (requestStop) onFailure()
    }

    fun stop() {
        synchronized(lock) {
            if (shutdownScheduled) return
            shutdownScheduled = true
            if (state.phase != Phase.IDLE) {
                status.set(state.copy(phase = Phase.STOPPING))
                periodicFlush?.cancel(false)
                // Previously accepted writes run before finalization.
                writer.execute(::finish)
            }
            writer.shutdown()
        }
    }

    private fun finish() {
        save("Unable to finish recording") { database, id -> flushSignals(database, id, force = true) }
        // Even after a failed append, close the session around its last committed data.
        try {
            state.recordingId?.let { store?.finish(it) }
        } catch (e: Exception) {
            fail("Unable to finish recording: ${e.message}")
        } finally {
            store = null
            synchronized(lock) { status.set(State(error = state.error)) }
        }
    }
}
