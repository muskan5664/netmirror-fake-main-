package com.example

import com.example.p2p.ParentP2pSessionHub
import com.example.service.LocationAccuracySelector
import com.example.ui.parent.LiveMapSecurity
import com.example.ui.parent.NativeMapMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapAndLocationImprovementsTest {

    @Test
    fun liveMapSecurity_recommendsZoomBasedOnAccuracy() {
        assertEquals(17, LiveMapSecurity.recommendedZoomForAccuracy(10f))
        assertEquals(16, LiveMapSecurity.recommendedZoomForAccuracy(55f))
        assertEquals(15, LiveMapSecurity.recommendedZoomForAccuracy(180f))
        assertEquals(14, LiveMapSecurity.recommendedZoomForAccuracy(500f))
        assertEquals(13, LiveMapSecurity.recommendedZoomForAccuracy(1500f))
        assertEquals(16, LiveMapSecurity.recommendedZoomForAccuracy(0f))
    }

    @Test
    fun nativeMapMath_roundTripsCoordinatesAndBuildsFallbackUrls() {
        val lat = 25.5941
        val lng = 85.1376
        val zoom = 16
        val world = NativeMapMath.latLngToWorld(lat, lng, zoom)
        val back = NativeMapMath.worldToLatLng(world.first, world.second, zoom)
        assertEquals(lat, back.first, 0.0001)
        assertEquals(lng, back.second, 0.0001)

        val tiles = NativeMapMath.computeVisibleTiles(lat, lng, zoom, 1080.0, 1920.0, 256.0)
        assertTrue(tiles.isNotEmpty())
        assertTrue(tiles.all { it.z == zoom && it.wrappedX >= 0 && it.y >= 0 })

        val streetUrls = NativeMapMath.tileUrlCandidates(zoom, tiles.first().wrappedX, tiles.first().y, satellite = false)
        assertEquals(3, streetUrls.size)
        assertTrue(streetUrls.all { it.startsWith("https://") })
        assertTrue(streetUrls.none { it.contains("cartocdn.com") })

        val satUrls = NativeMapMath.tileUrlCandidates(zoom, tiles.first().wrappedX, tiles.first().y, satellite = true)
        assertEquals(3, satUrls.size)
        assertTrue(satUrls.first().contains("World_Imagery"))
        assertTrue(satUrls.none { it.contains("cartocdn.com") })
    }

    @Test
    fun locationAccuracySelector_rejectsCoarseOrStaleCachedFixes() {
        // Fresh and accurate -> accepted
        assertTrue(LocationAccuracySelector.isAcceptableCachedFix(12f, 10_000L))
        // Fresh but coarse cell-tower fix (800m) -> rejected so high-accuracy GPS runs
        assertFalse(LocationAccuracySelector.isAcceptableCachedFix(800f, 5_000L))
        // Accurate but stale (2 minutes old) -> rejected
        assertFalse(LocationAccuracySelector.isAcceptableCachedFix(10f, 120_000L))
        // Invalid accuracy -> rejected
        assertFalse(LocationAccuracySelector.isAcceptableCachedFix(0f, 5_000L))
        assertFalse(LocationAccuracySelector.isAcceptableCachedFix(Float.NaN, 5_000L))
    }

    @Test
    fun locationAccuracySelector_prefersAccurateFixOverNewerCoarseFix() {
        val now = 1_000_000L
        // Candidate is 10s newer but 1200m coarse vs current 12m GPS -> keep current GPS
        assertFalse(
            LocationAccuracySelector.isBetterLocation(
                currentAccuracyMeters = 12f,
                currentTimeMs = now,
                candidateAccuracyMeters = 1200f,
                candidateTimeMs = now + 10_000L
            )
        )
        // Candidate is 20s older but 10m GPS vs current 900m cell tower -> pick candidate GPS
        assertTrue(
            LocationAccuracySelector.isBetterLocation(
                currentAccuracyMeters = 900f,
                currentTimeMs = now,
                candidateAccuracyMeters = 10f,
                candidateTimeMs = now - 20_000L
            )
        )
        // Candidate is much newer (3m) and reasonable accuracy (45m) -> pick candidate
        assertTrue(
            LocationAccuracySelector.isBetterLocation(
                currentAccuracyMeters = 15f,
                currentTimeMs = now,
                candidateAccuracyMeters = 45f,
                candidateTimeMs = now + 180_000L
            )
        )
    }

    @Test
    fun parentP2pSessionHub_usesThreeMinuteGraceTimer() {
        assertEquals(180_000L, ParentP2pSessionHub.DEFAULT_IDLE_PAUSE_DELAY_MS)
    }
}
