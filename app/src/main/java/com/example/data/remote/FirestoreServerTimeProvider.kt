package com.example.data.remote

import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.security.EmployeeIdAuthMapper
import com.example.security.VisitValidator
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import java.io.IOException

internal data class ServerTimeProbeSnapshot(
    val exists: Boolean,
    val employeeId: String?,
    val uid: String?,
    val probedAtMillis: Long?,
    val isFromCache: Boolean,
    val hasPendingWrites: Boolean
)

internal interface ServerTimeProbeGateway {
    suspend fun writeProbe(employeeId: String, uid: String)
    suspend fun readProbeFromServer(employeeId: String): ServerTimeProbeSnapshot
}

private class FirebaseServerTimeProbeGateway(
    private val firestore: FirebaseFirestore
) : ServerTimeProbeGateway {

    override suspend fun writeProbe(employeeId: String, uid: String) {
        val payload = hashMapOf<String, Any>(
            "employeeId" to employeeId,
            "uid" to uid,
            "probedAt" to FieldValue.serverTimestamp()
        )
        firestore.collection(COLLECTION_SERVER_TIME_PROBES)
            .document(employeeId)
            .set(payload)
            .await()
    }

    override suspend fun readProbeFromServer(employeeId: String): ServerTimeProbeSnapshot {
        val snapshot = firestore.collection(COLLECTION_SERVER_TIME_PROBES)
            .document(employeeId)
            .get(Source.SERVER)
            .await()
        val probedAt = snapshot.getTimestamp("probedAt")
        return ServerTimeProbeSnapshot(
            exists = snapshot.exists(),
            employeeId = snapshot.getString("employeeId"),
            uid = snapshot.getString("uid"),
            probedAtMillis = probedAt?.toDate()?.time,
            isFromCache = snapshot.metadata.isFromCache,
            hasPendingWrites = snapshot.metadata.hasPendingWrites()
        )
    }

    companion object {
        private const val COLLECTION_SERVER_TIME_PROBES = "server_time_probes"
    }
}

/**
 * Firestore-backed [TrustedServerTimeProvider] using a dedicated per-supervisor probe
 * document at `/server_time_probes/{employeeId}`.
 *
 * Writes `FieldValue.serverTimestamp()` (enforced as `incoming().probedAt == request.time` in
 * `firestore.rules`) and immediately reads the committed document back with `Source.SERVER`,
 * rejecting cached snapshots, pending local writes, missing timestamps, or session changes.
 */
class FirestoreServerTimeProvider internal constructor(
    private val gateway: ServerTimeProbeGateway,
    private val authSessionProvider: AuthSessionProvider,
    private val probeTimeoutMillis: Long = DEFAULT_PROBE_TIMEOUT_MILLIS
) : TrustedServerTimeProvider {

    constructor(
        firestore: FirebaseFirestore,
        authSessionProvider: AuthSessionProvider,
        probeTimeoutMillis: Long = DEFAULT_PROBE_TIMEOUT_MILLIS
    ) : this(
        gateway = FirebaseServerTimeProbeGateway(firestore),
        authSessionProvider = authSessionProvider,
        probeTimeoutMillis = probeTimeoutMillis
    )

    override fun isSupported(): Boolean = true

    override suspend fun getTrustedServerTimeMillis(): Long? {
        return (acquireTrustedServerTime() as? TrustedServerTimeResult.Verified)?.serverTimeMillis
    }

    override suspend fun acquireTrustedServerTime(): TrustedServerTimeResult {
        val initialSession = resolveAuthenticatedSession()
            ?: return sessionBlockedResult()
        val employeeId = extractVerifiedEmployeeId(initialSession)
            ?: return TrustedServerTimeResult.AuthOrPermissionDenied(
                "بريد جلسة المصادقة غير صالح لفحص توقيت الخادم."
            )
        val probePath = "server_time_probes/$employeeId"

        return try {
            val snapshot = withTimeout(probeTimeoutMillis) {
                gateway.writeProbe(employeeId = employeeId, uid = initialSession.uid)

                val postWriteSession = resolveAuthenticatedSession()
                if (!isSameActiveSession(initialSession, postWriteSession)) {
                    throw SessionChangedDuringProbeException()
                }

                val serverSnapshot = gateway.readProbeFromServer(employeeId = employeeId)

                val postReadSession = resolveAuthenticatedSession()
                if (!isSameActiveSession(initialSession, postReadSession)) {
                    throw SessionChangedDuringProbeException()
                }

                serverSnapshot
            }

            if (!snapshot.exists) {
                return TrustedServerTimeResult.InvalidTimestamp(
                    "تعذر العثور على سجل فحص توقيت الخادم المؤكد؛ تبقى الزيارات محفوظة محليًا."
                )
            }
            if (snapshot.isFromCache || snapshot.hasPendingWrites) {
                return TrustedServerTimeResult.InvalidTimestamp(
                    "توقيت فحص الخادم المستلم غير مؤكد من الخادم الفعلي؛ تبقى الزيارات محفوظة محليًا."
                )
            }
            if (snapshot.employeeId != employeeId || snapshot.uid != initialSession.uid) {
                return TrustedServerTimeResult.AuthOrPermissionDenied(
                    "بيانات مستند فحص توقيت الخادم لا تطابق هوية الموجه الحالية."
                )
            }

            val serverMillis = snapshot.probedAtMillis
            if (serverMillis == null ||
                serverMillis <= 0L ||
                serverMillis < VisitValidator.MIN_PLAUSIBLE_SERVER_TIME_MILLIS
            ) {
                return TrustedServerTimeResult.InvalidTimestamp(
                    "توقيت الخادم المستلم من الفحص غير صالح أو مفقود؛ تبقى الزيارات محفوظة محليًا."
                )
            }

            TrustedServerTimeResult.Verified(serverMillis)
        } catch (_: SessionChangedDuringProbeException) {
            TrustedServerTimeResult.AuthOrPermissionDenied(
                "تغيرت جلسة المصادقة أثناء فحص توقيت الخادم؛ تبقى الزيارات محفوظة محليًا."
            )
        } catch (e: TimeoutCancellationException) {
            handleFirestoreError(e, OperationType.WRITE, probePath)
            TrustedServerTimeResult.TransientFailure(
                "انتهت مهلة الاتصال بالخادم أثناء فحص التوقيت؛ تبقى الزيارات محفوظة محليًا."
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            handleFirestoreError(e, OperationType.WRITE, probePath)
            TrustedServerTimeResult.AuthOrPermissionDenied(
                e.message ?: "تم رفض فحص توقيت الخادم أمنيًا؛ تبقى الزيارات محفوظة محليًا."
            )
        } catch (e: FirebaseFirestoreException) {
            handleFirestoreError(e, OperationType.WRITE, probePath)
            when (e.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED,
                FirebaseFirestoreException.Code.UNAUTHENTICATED ->
                    TrustedServerTimeResult.AuthOrPermissionDenied(
                        "تم رفض فحص توقيت الخادم من Firestore؛ تحقق من تفعيل واعتماد الحساب."
                    )
                FirebaseFirestoreException.Code.UNAVAILABLE,
                FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
                FirebaseFirestoreException.Code.ABORTED,
                FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED ->
                    TrustedServerTimeResult.TransientFailure(
                        "تعذر الوصول إلى Firestore لفحص توقيت الخادم؛ تبقى الزيارات محفوظة محليًا."
                    )
                else ->
                    TrustedServerTimeResult.TransientFailure(
                        "تعذر إتمام فحص توقيت الخادم مؤقتًا؛ تبقى الزيارات محفوظة محليًا."
                    )
            }
        } catch (e: FirebaseNetworkException) {
            handleFirestoreError(e, OperationType.WRITE, probePath)
            TrustedServerTimeResult.TransientFailure(
                "لا يتوفر اتصال بالإنترنت لفحص توقيت الخادم؛ تبقى الزيارات محفوظة محليًا."
            )
        } catch (e: IOException) {
            handleFirestoreError(e, OperationType.WRITE, probePath)
            TrustedServerTimeResult.TransientFailure(
                "تعذر الاتصال بالشبكة أثناء فحص توقيت الخادم؛ تبقى الزيارات محفوظة محليًا."
            )
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, probePath)
            TrustedServerTimeResult.InvalidTimestamp(
                "تعذر التحقق من توقيت الخادم الموثوق؛ تبقى الزيارات محفوظة محليًا."
            )
        }
    }

    private fun resolveAuthenticatedSession(): AuthenticatedAuthSession? {
        return (authSessionProvider.getSessionSnapshot() as? AuthSessionSnapshot.Authenticated)?.session
    }

    private fun sessionBlockedResult(): TrustedServerTimeResult.AuthOrPermissionDenied {
        val message = when (val snapshot = authSessionProvider.getSessionSnapshot()) {
            is AuthSessionSnapshot.Blocked -> when (snapshot.reason) {
                AuthSessionReadBlockReason.PENDING_VERIFICATION ->
                    "جلسة المصادقة قيد التحقق السحابي؛ تعذر فحص توقيت الخادم."
                AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS ->
                    "توجد عملية مصادقة قيد التنفيذ حاليًا؛ تعذر فحص توقيت الخادم."
                AuthSessionReadBlockReason.UNAUTHENTICATED ->
                    "لا توجد جلسة مصادقة نشطة لفحص توقيت الخادم."
            }
            is AuthSessionSnapshot.Authenticated ->
                "لا توجد جلسة مصادقة نشطة لفحص توقيت الخادم."
        }
        return TrustedServerTimeResult.AuthOrPermissionDenied(message)
    }

    private fun extractVerifiedEmployeeId(session: AuthenticatedAuthSession): String? {
        val employeeId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email) ?: return null
        val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(employeeId)
        return if (EmployeeIdAuthMapper.normalizeEmailOrNull(session.email) == expectedEmail) {
            employeeId
        } else {
            null
        }
    }

    private fun isSameActiveSession(
        expected: AuthenticatedAuthSession,
        actual: AuthenticatedAuthSession?
    ): Boolean {
        return actual != null &&
            actual.uid == expected.uid &&
            actual.email == expected.email &&
            actual.sessionEpoch == expected.sessionEpoch
    }

    private class SessionChangedDuringProbeException : RuntimeException()

    companion object {
        const val DEFAULT_PROBE_TIMEOUT_MILLIS = 15_000L
    }
}
