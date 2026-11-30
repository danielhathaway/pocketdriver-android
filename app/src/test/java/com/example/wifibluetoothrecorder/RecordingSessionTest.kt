package com.example.wifibluetoothrecorder

import com.example.wifibluetoothrecorder.RecordingSession.Phase
import com.example.wifibluetoothrecorder.RecordingSession.State
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit.SECONDS

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class RecordingSessionTest {
    private val writer = ScheduledThreadPoolExecutor(1)
    private val store = FakeStore()
    private val ready = CountDownLatch(1)
    private val failed = CountDownLatch(1)
    private var openStore: () -> RecordingSessionStore = { store }
    private val session = RecordingSession(
        clock = MeasurementClock(10_000_000_000L, 100_000L),
        elapsedNanos = { 12_000_000_000L },
        openStore = { openStore() },
        onReady = ready::countDown,
        onFailure = failed::countDown,
        writer = writer
    )

    @After fun stopWriter() {
        session.stop()
        assertTrue("writer did not terminate", writer.awaitTermination(5, SECONDS))
    }

    @Test fun startupPublishesTheIdAndOpensOnlyOneRecording() {
        val opening = CountDownLatch(1)
        val finishOpening = CountDownLatch(1)
        store.beforeStart = {
            opening.countDown()
            await(finishOpening)
        }

        session.start()
        try {
            await(opening)
            assertEquals(State(Phase.STARTING), session.state)
            assertEquals(1L, ready.count)
            session.start()
        } finally {
            finishOpening.countDown()
        }

        await(ready)
        assertEquals(State(Phase.RECORDING, 7L), session.state)
        stopWriter()
        assertEquals(listOf("start", "finish"), store.events)
        assertEquals(State(), session.state)
    }

    @Test fun stopDuringStartupFinishesTheOpenedRecordingWithoutStartingCapture() {
        val opening = CountDownLatch(1)
        val finishOpening = CountDownLatch(1)
        store.beforeStart = {
            opening.countDown()
            await(finishOpening)
        }

        session.start()
        try {
            await(opening)
            session.addLocations(listOf(fix()))
            session.stop()
            assertEquals(State(Phase.STOPPING), session.state)
            session.addLocations(listOf(fix(12, 2.0)))
        } finally {
            finishOpening.countDown()
        }

        stopWriter()
        assertEquals(listOf("start", "append:location", "finish"), store.events)
        assertEquals(1L, ready.count)
        assertEquals(State(), session.state)
    }

    @Test fun shutdownDrainsAcceptedWritesAndFlushesOnlyLocatedSignalsBeforeFinish() {
        session.start()
        await(ready)
        session.addLocations(listOf(fix(11, 1.0), fix()))
        session.addSignals(listOf(wifi(11_500_000_000L), wifi(2_000_000_000L)))
        writer.submit {}.get(5, SECONDS)
        assertEquals(listOf("start", "append:location"), store.events)

        stopWriter()

        assertEquals(listOf("start", "append:location", "append:wifi", "finish"), store.events)
        assertEquals(listOf(100_000L, 101_000L, 101_500L), store.rows.map { it.time })
        val signal = store.rows.last()
        assertEquals(1.0, signal.latitude!!, 0.0)
        assertEquals("nearest", JSONObject(signal.data).getString("location_match"))
        assertEquals(RecordFormat.distance(TrackPoint(0.0, 0.0), TrackPoint(1.0, 0.0)), store.distance!!, 0.0)
        assertEquals(State(), session.state)
    }

    @Test fun databaseOpenFailureRequestsStopWithoutStartingCapture() {
        openStore = { error("key unavailable") }

        session.start()
        await(failed)

        val error = "Cannot open encrypted database: key unavailable"
        assertEquals(State(Phase.STOPPING, error = error), session.state)
        stopWriter()
        assertEquals(1L, ready.count)
        assertTrue(store.events.isEmpty())
        assertEquals(State(error = error), session.state)
    }

    @Test fun appendFailureStopsFurtherWritesAndPreservesTheOriginalError() {
        val appending = CountDownLatch(1)
        val finishAppend = CountDownLatch(1)
        store.beforeAppend = {
            appending.countDown()
            await(finishAppend)
            error("disk full")
        }
        store.beforeFinish = { error("database unavailable") }

        session.start()
        await(ready)
        session.addLocations(listOf(fix()))
        try {
            await(appending)
            session.addLocations(listOf(fix(11, 1.0)))
        } finally {
            finishAppend.countDown()
        }
        await(failed)

        val error = "Unable to save recording: disk full"
        assertEquals(State(Phase.STOPPING, 7L, error), session.state)
        session.addLocations(listOf(fix(12, 2.0)))
        stopWriter()
        assertEquals(listOf("start", "append:location", "finish"), store.events)
        assertTrue(store.rows.isEmpty())
        assertEquals(State(error = error), session.state)
    }

    @Test fun finalFlushFailureStillAttemptsToFinishAndReportsTheError() {
        store.beforeAppend = { rows -> if (rows.first().type == "wifi") error("disk full") }
        session.start()
        await(ready)
        session.addLocations(listOf(fix()))
        session.addSignals(listOf(wifi(10_500_000_000L)))

        stopWriter()

        assertEquals(listOf("start", "append:location", "append:wifi", "finish"), store.events)
        assertEquals(listOf("location"), store.rows.map { it.type })
        assertEquals(1L, failed.count)
        assertEquals(State(error = "Unable to finish recording: disk full"), session.state)
    }

    private fun await(latch: CountDownLatch) {
        assertTrue("writer did not reach checkpoint", latch.await(5, SECONDS))
    }

    private fun fix(second: Long = 10, latitude: Double = 0.0) =
        TimedLocation(second * 1_000_000_000L, 90_000L + second * 1_000L, latitude, 0.0, 5.0)

    private fun wifi(measuredNanos: Long) = PendingSignal(
        "wifi", "", "{}", measuredNanos, 12_000_000_000L, 102_000L, "wifi_scan"
    )

    private class FakeStore : RecordingSessionStore {
        val events = mutableListOf<String>()
        val rows = mutableListOf<Observation>()
        var distance: Double? = null
        var beforeStart: () -> Unit = {}
        var beforeAppend: (List<Observation>) -> Unit = {}
        var beforeFinish: () -> Unit = {}

        override fun start(now: Long): Long {
            events += "start"
            beforeStart()
            return 7L
        }

        override fun append(id: Long, rows: List<Observation>, distance: Double?) {
            assertEquals(7L, id)
            events += "append:${rows.first().type}"
            beforeAppend(rows)
            this.rows += rows
            if (distance != null) this.distance = distance
        }

        override fun finish(id: Long) {
            assertEquals(7L, id)
            events += "finish"
            beforeFinish()
        }
    }
}
