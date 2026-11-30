package com.example.wifibluetoothrecorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecordingMapLoaderTest {
    @Test fun supersededTabReadsAreSkippedBeforeTheyReachTheStore() {
        val queries = CopyOnWriteArrayList<String>()
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val latestStarted = CountDownLatch(1)
        val loader = RecordingMapLoader(RuntimeEnvironment.getApplication(), recordingId = 42L) { _, _, type ->
            queries += type
            if (queries.size == 1) {
                firstStarted.countDown()
                assertTrue("First query was never released", releaseFirst.await(10, SECONDS))
            }
            if (type == "location") latestStarted.countDown()
            emptyList()
        }

        try {
            loader.loadTab(RecordingTab.WIFI) {}
            assertTrue("First query did not start", firstStarted.await(10, SECONDS))
            loader.loadTab(RecordingTab.BLUETOOTH) {}
            loader.loadTab(RecordingTab.WIFI) {}
            loader.loadTab(RecordingTab.GPS) {}
            releaseFirst.countDown()

            assertTrue("Latest query did not start", latestStarted.await(10, SECONDS))
            assertEquals(listOf("wifi", "location"), queries.toList())
        } finally {
            releaseFirst.countDown()
            loader.close()
        }
    }
}
