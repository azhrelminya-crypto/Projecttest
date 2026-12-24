package com.example.data.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface LocationAcquisitionResult {
    data class Success(
        val latitude: Double,
        val longitude: Double,
        val accuracyMeters: Float
    ) : LocationAcquisitionResult

    data object PermissionDenied : LocationAcquisitionResult
    data object LocationServicesDisabled : LocationAcquisitionResult
    data class Unavailable(val message: String) : LocationAcquisitionResult
}

interface DeviceLocationProvider {
    fun hasLocationPermission(): Boolean
    fun isLocationEnabled(): Boolean
    suspend fun acquireCurrentLocation(): LocationAcquisitionResult
}

internal class FusedDeviceLocationProvider(
    private val context: Context,
    private val fusedClient: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context.applicationContext),
    private val totalTimeoutMillis: Long = 60_000L,
    private val fusedTimeoutMillis: Long = 15_000L,
    private val maxAccuracyMeters: Float = 50f,
    private val maxLocationAgeMillis: Long = 60_000L,
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
    private val customFusedFetcher: (suspend (Int, CancellationTokenSource) -> Location?)? = null,
    private val permissionChecker: (String) -> Boolean = { perm ->
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }
) : DeviceLocationProvider {

    override fun hasLocationPermission(): Boolean {
        return permissionChecker(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private fun hasAnyLocationPermission(): Boolean {
        val fine = permissionChecker(Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = permissionChecker(Manifest.permission.ACCESS_COARSE_LOCATION)
        return fine || coarse
    }

    override fun isLocationEnabled(): Boolean {
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return false
        return LocationManagerCompat.isLocationEnabled(locationManager)
    }

    @SuppressLint("MissingPermission")
    override suspend fun acquireCurrentLocation(): LocationAcquisitionResult {
        if (!hasAnyLocationPermission()) {
            return LocationAcquisitionResult.PermissionDenied
        }
        if (!hasLocationPermission()) {
            return LocationAcquisitionResult.Unavailable(
                "صلاحية الموقع الدقيق (Fine Location) مطلوبة للحصول على إحداثيات GPS دقيقة. الصلاحية التقريبية وحدها غير كافية."
            )
        }
        if (!isLocationEnabled()) {
            return LocationAcquisitionResult.LocationServicesDisabled
        }

        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return LocationAcquisitionResult.Unavailable("خدمة تحديد الموقع غير متوفرة على الجهاز.")

        val startTime = timeProvider()

        // Stage A: Fused location attempt
        val cancellationTokenSource = CancellationTokenSource()
        val fusedResult = try {
            val priority = Priority.PRIORITY_HIGH_ACCURACY
            val fusedTimeout = minOf(fusedTimeoutMillis, totalTimeoutMillis)
            val location = withTimeoutOrNull(fusedTimeout) {
                if (customFusedFetcher != null) {
                    customFusedFetcher(priority, cancellationTokenSource)
                } else {
                    awaitLocationTask(
                        fusedClient.getCurrentLocation(priority, cancellationTokenSource.token)
                    )
                }
            }
            cancellationTokenSource.cancel()
            if (location != null) {
                validateLocationReading(location, startTime)
            } else {
                null
            }
        } catch (e: CancellationException) {
            cancellationTokenSource.cancel()
            throw e
        } catch (e: SecurityException) {
            cancellationTokenSource.cancel()
            return LocationAcquisitionResult.PermissionDenied
        } catch (e: Exception) {
            cancellationTokenSource.cancel()
            null
        }

        if (fusedResult is LocationAcquisitionResult.Success) {
            return fusedResult
        }

        // Stage B: Native GNSS fallback using LocationManager.GPS_PROVIDER
        if (!locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            return LocationAcquisitionResult.Unavailable(
                "مزود خدمة GPS معطل على الجهاز. يرجى تفعيل GPS في الإعدادات لتحديد الموقع بدقة."
            )
        }

        val elapsedSoFar = timeProvider() - startTime
        val remainingTime = totalTimeoutMillis - elapsedSoFar
        if (remainingTime <= 0) {
            return LocationAcquisitionResult.Unavailable(
                "انتهت مهلة التقاط إشارة الأقمار الصناعية (GPS) (60 ثانية) قبل الحصول على قراءة صالحة."
            )
        }

        return try {
            val nativeResult = withTimeoutOrNull(remainingTime) {
                suspendCancellableCoroutine<LocationAcquisitionResult> { continuation ->
                    var locationListener: LocationListener? = null
                    var isCompleted = false

                    val cleanup = {
                        if (!isCompleted) {
                            isCompleted = true
                            locationListener?.let { listener ->
                                try {
                                    locationManager.removeUpdates(listener)
                                } catch (e: Exception) {}
                            }
                        }
                    }

                    locationListener = object : LocationListener {
                        override fun onLocationChanged(location: Location) {
                            if (isCompleted) return
                            val validation = validateLocationReading(location, startTime)
                            if (validation is LocationAcquisitionResult.Success) {
                                cleanup()
                                if (continuation.isActive) {
                                    continuation.resume(validation)
                                }
                            }
                        }

                        override fun onProviderDisabled(provider: String) {
                            if (provider == LocationManager.GPS_PROVIDER && !isCompleted) {
                                cleanup()
                                if (continuation.isActive) {
                                    continuation.resume(
                                        LocationAcquisitionResult.Unavailable("تم إيقاف تشغيل مزود GPS أثناء عملية التقاط الموقع.")
                                    )
                                }
                            }
                        }

                        override fun onProviderEnabled(provider: String) {}

                        @Suppress("DEPRECATION")
                        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                    }

                    val listener = locationListener
                    continuation.invokeOnCancellation {
                        cleanup()
                    }

                    try {
                        locationManager.requestLocationUpdates(
                            LocationManager.GPS_PROVIDER,
                            1000L,
                            0f,
                            listener,
                            Looper.getMainLooper()
                        )
                    } catch (e: SecurityException) {
                        cleanup()
                        if (continuation.isActive) {
                            continuation.resume(LocationAcquisitionResult.PermissionDenied)
                        }
                    } catch (e: Exception) {
                        cleanup()
                        if (continuation.isActive) {
                            continuation.resume(
                                LocationAcquisitionResult.Unavailable(
                                    e.localizedMessage?.takeIf { it.isNotBlank() } ?: "تعذر بدء تشغيل مستشعر GPS."
                                )
                            )
                        }
                    }
                }
            }

            nativeResult ?: LocationAcquisitionResult.Unavailable(
                "انتهت مهلة التقاط إشارة الأقمار الصناعية (GPS) (60 ثانية) قبل الحصول على قراءة صالحة."
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LocationAcquisitionResult.Unavailable(
                e.localizedMessage?.takeIf { it.isNotBlank() } ?: "فشل الحصول على إحداثيات GPS من الأقمار الصناعية."
            )
        }
    }

    private fun validateLocationReading(location: Location, acquisitionStartTime: Long): LocationAcquisitionResult {
        val lat = location.latitude
        val lng = location.longitude
        val accuracy = if (location.hasAccuracy()) location.accuracy else -1f
        val time = location.time

        if (!lat.isFinite() || !lng.isFinite() || lat !in -90.0..90.0 || lng !in -180.0..180.0) {
            return LocationAcquisitionResult.Unavailable("قراءة الإحداثيات المستلمة غير صالحة.")
        }
        if (lat == 0.0 && lng == 0.0) {
            return LocationAcquisitionResult.Unavailable("تعذر التحقق من إحداثيات GPS صالحة (0,0 غير مقبول).")
        }
        if (!accuracy.isFinite() || accuracy < 0f) {
            return LocationAcquisitionResult.Unavailable("تعذر التحقق من دقة قياس GPS.")
        }
        if (accuracy > maxAccuracyMeters) {
            return LocationAcquisitionResult.Unavailable("دقة إشارة GPS غير كافية ($accuracy متر، الحد الأقصى المطلوب $maxAccuracyMeters متر).")
        }
        if (time > 0L) {
            val currentTime = timeProvider()
            val age = currentTime - time
            if (age > maxLocationAgeMillis) {
                return LocationAcquisitionResult.Unavailable("تم رفض موقع مخزن قديم (عمر الموقع ${age / 1000} ثانية).")
            }
            if (age < -10_000L) {
                return LocationAcquisitionResult.Unavailable("وقت موقع GPS مستقبلي غير صالح.")
            }
        }

        return LocationAcquisitionResult.Success(
            latitude = lat,
            longitude = lng,
            accuracyMeters = accuracy
        )
    }

    private suspend fun <T> awaitLocationTask(task: Task<T>): T? {
        return suspendCancellableCoroutine { continuation ->
            task.addOnSuccessListener { result ->
                if (continuation.isActive) {
                    continuation.resume(result)
                }
            }.addOnFailureListener { exception ->
                if (continuation.isActive) {
                    continuation.resumeWithException(exception)
                }
            }.addOnCanceledListener {
                if (continuation.isActive) {
                    continuation.cancel()
                }
            }
        }
    }
}
