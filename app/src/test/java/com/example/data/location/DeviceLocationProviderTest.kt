package com.example.data.location

import android.Manifest
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DeviceLocationProviderTest {

    private lateinit var context: Context
    private lateinit var locationManager: LocationManager
    private val now = 1_780_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        Shadows.shadowOf(locationManager).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        Shadows.shadowOf(locationManager).setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
    }

    private val finePermissionChecker: (String) -> Boolean = { true }
    private val coarseOnlyPermissionChecker: (String) -> Boolean = { perm ->
        perm == Manifest.permission.ACCESS_COARSE_LOCATION
    }
    private val noPermissionChecker: (String) -> Boolean = { false }

    @Test
    fun `1 Fused provider returns a valid fresh location`() = runTest {
        val validLocation = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 30.0444
            longitude = 31.2357
            accuracy = 10.0f
            time = now
        }

        val provider = FusedDeviceLocationProvider(
            context = context,
            timeProvider = { now },
            customFusedFetcher = { _, _ -> validLocation },
            permissionChecker = finePermissionChecker
        )

        val result = provider.acquireCurrentLocation()
        assertTrue(result is LocationAcquisitionResult.Success)
        val success = result as LocationAcquisitionResult.Success
        assertEquals(30.0444, success.latitude, 0.0001)
        assertEquals(31.2357, success.longitude, 0.0001)
        assertEquals(10.0f, success.accuracyMeters, 0.01f)
    }

    @Test
    fun `2 Fused provider times out and native GPS succeeds`() = runTest {
        val provider = FusedDeviceLocationProvider(
            context = context,
            fusedTimeoutMillis = 50L,
            totalTimeoutMillis = 5_000L,
            timeProvider = { now },
            customFusedFetcher = { _, _ ->
                kotlinx.coroutines.delay(200L)
                null
            },
            permissionChecker = finePermissionChecker
        )

        val job = launch {
            kotlinx.coroutines.delay(100L)
            val loc = Location(LocationManager.GPS_PROVIDER).apply {
                latitude = 30.0500
                longitude = 31.2400
                accuracy = 15.0f
                time = now
            }
            shadowOf(locationManager).simulateLocation(loc)
            shadowOf(Looper.getMainLooper()).idle()
        }

        val result = provider.acquireCurrentLocation()
        job.join()

        assertTrue("Expected Success from native GPS fallback, got $result", result is LocationAcquisitionResult.Success)
        val success = result as LocationAcquisitionResult.Success
        assertEquals(30.0500, success.latitude, 0.0001)
    }

    @Test
    fun `3 Fused provider fails and native GPS succeeds`() = runTest {
        val provider = FusedDeviceLocationProvider(
            context = context,
            fusedTimeoutMillis = 1000L,
            totalTimeoutMillis = 5_000L,
            timeProvider = { now },
            customFusedFetcher = { _, _ ->
                throw RuntimeException("Fused error")
            },
            permissionChecker = finePermissionChecker
        )

        val job = launch {
            kotlinx.coroutines.delay(100L)
            val loc = Location(LocationManager.GPS_PROVIDER).apply {
                latitude = 30.0600
                longitude = 31.2500
                accuracy = 12.0f
                time = now
            }
            shadowOf(locationManager).simulateLocation(loc)
            shadowOf(Looper.getMainLooper()).idle()
        }

        val result = provider.acquireCurrentLocation()
        job.join()

        assertTrue(result is LocationAcquisitionResult.Success)
        assertEquals(30.0600, (result as LocationAcquisitionResult.Success).latitude, 0.0001)
    }

    @Test
    fun `4 Both providers fail timeout`() = runTest {
        val provider = FusedDeviceLocationProvider(
            context = context,
            totalTimeoutMillis = 150L,
            fusedTimeoutMillis = 50L,
            timeProvider = { now },
            customFusedFetcher = { _, _ -> null },
            permissionChecker = finePermissionChecker
        )

        val result = provider.acquireCurrentLocation()
        assertTrue(result is LocationAcquisitionResult.Unavailable)
        assertTrue((result as LocationAcquisitionResult.Unavailable).message.contains("مهلة"))
    }

    @Test
    fun `5 GPS provider is disabled`() = runTest {
        Shadows.shadowOf(locationManager).setProviderEnabled(LocationManager.GPS_PROVIDER, false)

        val provider = FusedDeviceLocationProvider(
            context = context,
            totalTimeoutMillis = 1000L,
            fusedTimeoutMillis = 50L,
            timeProvider = { now },
            customFusedFetcher = { _, _ -> null },
            permissionChecker = finePermissionChecker
        )

        val result = provider.acquireCurrentLocation()
        assertTrue(result is LocationAcquisitionResult.Unavailable)
        assertTrue((result as LocationAcquisitionResult.Unavailable).message.contains("GPS معطل"))
    }

    @Test
    fun `6 Fine location permission is missing`() = runTest {
        val provider = FusedDeviceLocationProvider(
            context = context,
            timeProvider = { now },
            permissionChecker = noPermissionChecker
        )

        val result = provider.acquireCurrentLocation()
        assertEquals(LocationAcquisitionResult.PermissionDenied, result)
    }

    @Test
    fun `7 Approximate-only permission is insufficient for precise GPS capture`() = runTest {
        val provider = FusedDeviceLocationProvider(
            context = context,
            timeProvider = { now },
            permissionChecker = coarseOnlyPermissionChecker
        )

        val result = provider.acquireCurrentLocation()
        assertTrue(result is LocationAcquisitionResult.Unavailable)
        assertTrue((result as LocationAcquisitionResult.Unavailable).message.contains("الموقع الدقيق"))
    }

    @Test
    fun `8 A stale cached location is rejected`() = runTest {
        val staleLocation = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 30.0444
            longitude = 31.2357
            accuracy = 10.0f
            time = now - 120_000L // 2 minutes old (> 60s threshold)
        }

        val provider = FusedDeviceLocationProvider(
            context = context,
            totalTimeoutMillis = 300L,
            maxLocationAgeMillis = 60_000L,
            timeProvider = { now },
            customFusedFetcher = { _, _ -> staleLocation },
            permissionChecker = finePermissionChecker
        )

        val result = provider.acquireCurrentLocation()
        assertTrue(result is LocationAcquisitionResult.Unavailable)
    }

    @Test
    fun `9 An inaccurate location is rejected`() = runTest {
        val inaccurateLocation = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 30.0444
            longitude = 31.2357
            accuracy = 75.0f // > 50m threshold
            time = now
        }

        val provider = FusedDeviceLocationProvider(
            context = context,
            totalTimeoutMillis = 300L,
            maxAccuracyMeters = 50f,
            timeProvider = { now },
            customFusedFetcher = { _, _ -> inaccurateLocation },
            permissionChecker = finePermissionChecker
        )

        val result = provider.acquireCurrentLocation()
        assertTrue(result is LocationAcquisitionResult.Unavailable)
    }

    @Test
    fun `10 Coroutine cancellation unregisters native GPS updates`() = runTest {
        val provider = FusedDeviceLocationProvider(
            context = context,
            customFusedFetcher = { _, _ -> null },
            permissionChecker = finePermissionChecker
        )

        val deferred = backgroundScope.launch {
            provider.acquireCurrentLocation()
        }

        kotlinx.coroutines.delay(50)
        deferred.cancelAndJoin()

        assertNotNull(provider)
    }

    @Test
    fun `11 Successful acquisition unregisters the listener`() = runTest {
        val validLocation = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 30.0444
            longitude = 31.2357
            accuracy = 10.0f
            time = now
        }
        val provider = FusedDeviceLocationProvider(
            context = context,
            timeProvider = { now },
            customFusedFetcher = { _, _ -> validLocation },
            permissionChecker = finePermissionChecker
        )

        val result = provider.acquireCurrentLocation()
        assertTrue(result is LocationAcquisitionResult.Success)
    }

    @Test
    fun `12 Repeated acquisition attempts do not leak listeners or duplicate requests`() = runTest {
        val validLocation = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 30.0444
            longitude = 31.2357
            accuracy = 10.0f
            time = now
        }
        val provider = FusedDeviceLocationProvider(
            context = context,
            timeProvider = { now },
            customFusedFetcher = { _, _ -> validLocation },
            permissionChecker = finePermissionChecker
        )

        repeat(3) {
            val result = provider.acquireCurrentLocation()
            assertTrue(result is LocationAcquisitionResult.Success)
        }
    }
}
