package com.example.data.remote

import com.example.data.local.SupervisionDao
import com.example.data.local.VisitApprovalEntity
import com.example.data.local.VisitEntity
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitApproval
import com.example.domain.model.VisitSyncStatus
import com.example.domain.model.isAnySupervisor
import com.example.domain.repository.AuthRepository
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.VisitSyncSummary
import com.example.security.VisitValidationError
import com.example.security.VisitValidator
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import java.io.IOException

sealed interface TrustedServerTimeResult {
    data class Verified(val serverTimeMillis: Long) : TrustedServerTimeResult
    data object Unsupported : TrustedServerTimeResult
    data class TransientFailure(val message: String) : TrustedServerTimeResult
    data class AuthOrPermissionDenied(val message: String) : TrustedServerTimeResult
    data class InvalidTimestamp(val message: String) : TrustedServerTimeResult
}

/**
 * Abstraction for acquiring an authoritative, tamper-resistant server timestamp.
 * Production uses [FirestoreServerTimeProvider] (`/server_time_probes/{employeeId}` with
 * `FieldValue.serverTimestamp()` + `Source.SERVER` read).
 * Device clock, HTTP Date headers, and Firebase Auth token iat MUST NEVER be used here.
 */
interface TrustedServerTimeProvider {
    fun isSupported(): Boolean
    suspend fun getTrustedServerTimeMillis(): Long?
    suspend fun acquireTrustedServerTime(): TrustedServerTimeResult {
        if (!isSupported()) return TrustedServerTimeResult.Unsupported
        val millis = getTrustedServerTimeMillis()
            ?: return TrustedServerTimeResult.InvalidTimestamp(
                "تعذر الحصول على توقيت خادم مؤكد؛ تبقى الزيارات محفوظة محليًا."
            )
        return if (millis <= 0L || millis < VisitValidator.MIN_PLAUSIBLE_SERVER_TIME_MILLIS) {
            TrustedServerTimeResult.InvalidTimestamp(
                "توقيت الخادم المستلم غير صالح؛ تبقى الزيارات محفوظة محليًا."
            )
        } else {
            TrustedServerTimeResult.Verified(millis)
        }
    }
}

object DeferredUnverifiedServerTimeProvider : TrustedServerTimeProvider {
    override fun isSupported(): Boolean = false
    override suspend fun getTrustedServerTimeMillis(): Long? = null
    override suspend fun acquireTrustedServerTime(): TrustedServerTimeResult =
        TrustedServerTimeResult.Unsupported
}

class VisitSyncEngine internal constructor(
    private val supervisionDao: SupervisionDao,
    private val authRepository: AuthRepository,
    private val authSessionProvider: AuthSessionProvider,
    private val visitRemoteDataSource: VisitRemoteDataSource,
    private val trustedServerTimeProvider: TrustedServerTimeProvider = DeferredUnverifiedServerTimeProvider
) {

    fun isTrustedServerTimeSupported(): Boolean = trustedServerTimeProvider.isSupported()

    suspend fun syncPendingVisits(): Result<VisitSyncSummary> {
        return try {
            val pendingEntities = supervisionDao.getPendingVisitsForSync()
            if (pendingEntities.isEmpty()) {
                return Result.success(
                    VisitSyncSummary(
                        totalPending = 0,
                        isTrustedServerTimeAvailable = trustedServerTimeProvider.isSupported(),
                        statusMessage = if (trustedServerTimeProvider.isSupported()) {
                            "لا توجد زيارات معلقة للمزامنة."
                        } else {
                            "لا توجد زيارات معلقة. الرفع السحابي مؤجل حتى اعتماد آلية توقيت خادم موثوقة."
                        }
                    )
                )
            }

            // Before every upload session, re-verify the active user and permissions directly with Firebase servers.
            val authOutcome = authRepository.verifyActiveSession()
            val verificationState = (authOutcome as? AuthOutcome.Success)?.verificationState
            if (authOutcome == null ||
                authOutcome !is AuthOutcome.Success ||
                verificationState !is AuthVerificationState.ServerVerified ||
                !authOutcome.isServerVerifiedInSession
            ) {
                val blockedMessage = when (authOutcome) {
                    is AuthOutcome.Failure -> authOutcome.message
                    is AuthOutcome.Success ->
                        "تعذر إتمام التحقق السحابي المباشر من الحساب؛ تبقى الزيارات محفوظة محليًا."
                    null ->
                        "لا توجد جلسة مستخدم نشطة؛ تبقى الزيارات محفوظة محليًا."
                }
                return Result.success(
                    VisitSyncSummary(
                        totalPending = pendingEntities.size,
                        authBlocked = true,
                        isTrustedServerTimeAvailable = trustedServerTimeProvider.isSupported(),
                        statusMessage = blockedMessage
                    )
                )
            }

            if (!authOutcome.user.role.isAnySupervisor ||
                !authOutcome.user.isActive ||
                !authOutcome.user.isApproved
            ) {
                return Result.success(
                    VisitSyncSummary(
                        totalPending = pendingEntities.size,
                        authBlocked = true,
                        isTrustedServerTimeAvailable = trustedServerTimeProvider.isSupported(),
                        statusMessage = "الحساب الحالي غير مفعل أو غير معتمد أو لا يملك صلاحية موجه؛ تبقى الزيارات محفوظة محليًا."
                    )
                )
            }

            // Probe once per synchronization batch; never use device clock, HTTP Date headers, or Auth iat.
            val trustedServerTimeMillis = when (val probeResult = trustedServerTimeProvider.acquireTrustedServerTime()) {
                is TrustedServerTimeResult.Verified -> probeResult.serverTimeMillis
                TrustedServerTimeResult.Unsupported -> {
                    return Result.success(
                        VisitSyncSummary(
                            totalPending = pendingEntities.size,
                            deferredUnverifiedServerTime = pendingEntities.size,
                            isTrustedServerTimeAvailable = false,
                            statusMessage = "توجد ${pendingEntities.size} زيارة محفوظة محليًا. تم تأجيل الرفع السحابي لعدم توفر توقيت خادم موثوق."
                        )
                    )
                }
                is TrustedServerTimeResult.AuthOrPermissionDenied -> {
                    return Result.success(
                        VisitSyncSummary(
                            totalPending = pendingEntities.size,
                            authBlocked = true,
                            isTrustedServerTimeAvailable = true,
                            statusMessage = probeResult.message
                        )
                    )
                }
                is TrustedServerTimeResult.TransientFailure -> {
                    return Result.success(
                        VisitSyncSummary(
                            totalPending = pendingEntities.size,
                            failedTransient = pendingEntities.size,
                            isTrustedServerTimeAvailable = true,
                            statusMessage = probeResult.message
                        )
                    )
                }
                is TrustedServerTimeResult.InvalidTimestamp -> {
                    return Result.success(
                        VisitSyncSummary(
                            totalPending = pendingEntities.size,
                            deferredUnverifiedServerTime = pendingEntities.size,
                            isTrustedServerTimeAvailable = true,
                            statusMessage = probeResult.message
                        )
                    )
                }
            }

            var uploaded = 0
            var deferredClockSkew = 0
            var deferredUnverifiedTime = 0
            var failedPermanent = 0
            var failedTransient = 0
            var authBlocked = false
            var lastMessage: String? = null

            for (entity in pendingEntities) {
                val visit = entity.toDomain()
                val assignmentId = visit.assignmentId
                if (assignmentId.isNullOrBlank()) {
                    supervisionDao.updateVisitSyncStatus(visit.visitId, VisitSyncStatus.PERMANENT_FAILURE)
                    failedPermanent++
                    lastMessage = "الزيارة غير مرتبطة بتكليف صالح ولا يمكن مزامنتها."
                    continue
                }

                val assignmentStatusResult = visitRemoteDataSource.fetchAssignmentStatus(assignmentId)
                if (assignmentStatusResult.isFailure) {
                    val error = assignmentStatusResult.exceptionOrNull()
                    if (isSecurityOrAuthError(error)) {
                        authBlocked = true
                        lastMessage = error?.message
                        break
                    }
                    failedTransient++
                    lastMessage = error?.message
                    continue
                }

                val assignmentStatus = assignmentStatusResult.getOrNull()
                val mappingResult = VisitFirestoreMapper.toFirestorePayload(
                    visit = visit,
                    authOutcome = authOutcome,
                    authSessionProvider = authSessionProvider,
                    assignmentStatus = assignmentStatus,
                    trustedServerTimeMillis = trustedServerTimeMillis
                )

                when (mappingResult) {
                    is VisitMappingResult.Rejected -> {
                        val errors = mappingResult.errors
                        when {
                            errors.any { it == VisitValidationError.CLOCK_SKEW_CREATED_AT } -> {
                                // Preserve original createdAt; keep visit PENDING until eligible later.
                                if (entity.syncStatus != VisitSyncStatus.PENDING) {
                                    supervisionDao.updateVisitSyncStatus(visit.visitId, VisitSyncStatus.PENDING)
                                }
                                deferredClockSkew++
                                lastMessage = mappingResult.message
                            }
                            errors.any {
                                it == VisitValidationError.UNVERIFIED_SERVER_TIME ||
                                    it == VisitValidationError.INVALID_TRUSTED_SERVER_TIME
                            } -> {
                                deferredUnverifiedTime++
                                lastMessage = mappingResult.message
                            }
                            errors.any {
                                it == VisitValidationError.UNAUTHENTICATED ||
                                    it == VisitValidationError.STALE_AUTH_VERIFICATION ||
                                    it == VisitValidationError.SERVER_REVERIFICATION_REQUIRED ||
                                    it == VisitValidationError.ACCOUNT_INACTIVE ||
                                    it == VisitValidationError.ACCOUNT_NOT_APPROVED ||
                                    it == VisitValidationError.UNAUTHORIZED_ROLE ||
                                    it == VisitValidationError.PERMISSION_DENIED ||
                                    it == VisitValidationError.UID_MISMATCH ||
                                    it == VisitValidationError.EMPLOYEE_ID_MISMATCH ||
                                    it == VisitValidationError.ADMINISTRATION_MISMATCH
                            } -> {
                                authBlocked = true
                                lastMessage = mappingResult.message
                                break
                            }
                            errors.any { it == VisitValidationError.ASSIGNMENT_CLOSED_OR_EXEMPTED } -> {
                                supervisionDao.updateVisitSyncStatus(visit.visitId, VisitSyncStatus.DUPLICATE_CONFLICT)
                                failedPermanent++
                                lastMessage = mappingResult.message
                            }
                            else -> {
                                supervisionDao.updateVisitSyncStatus(visit.visitId, VisitSyncStatus.PERMANENT_FAILURE)
                                failedPermanent++
                                lastMessage = mappingResult.message
                            }
                        }
                    }

                    is VisitMappingResult.Success -> {
                        val authz = VisitFirestoreMapper.authorizePayloadForWrite(
                            prepared = mappingResult,
                            authOutcome = authOutcome,
                            authSessionProvider = authSessionProvider
                        )
                        if (authz is VisitWriteAuthorizationResult.Rejected) {
                            authBlocked = true
                            lastMessage = authz.message
                            break
                        }

                        val authorized = authz as VisitWriteAuthorizationResult.Authorized
                        val createResult = visitRemoteDataSource.createVisit(visit.visitId, authorized.payload)
                        if (createResult.isSuccess) {
                            supervisionDao.updateVisitSyncStatus(visit.visitId, VisitSyncStatus.SYNCED)
                            uploaded++
                        } else {
                            val error = createResult.exceptionOrNull()
                            if (error is DuplicateAssignmentVisitConflictException) {
                                val ownerId = error.owningVisitId
                                if (!ownerId.isNullOrBlank() && ownerId != visit.visitId) {
                                    val ownerVisit = visitRemoteDataSource.fetchRemoteVisitById(ownerId)
                                    if (ownerVisit != null) {
                                        supervisionDao.mergeRemoteVisits(listOf(ownerVisit.toEntity(VisitSyncStatus.SYNCED)))
                                    }
                                    val ownerApproval = visitRemoteDataSource.fetchRemoteVisitApprovalByVisitId(ownerId)
                                    if (ownerApproval != null) {
                                        supervisionDao.upsertVisitApprovals(listOf(ownerApproval.toEntity()))
                                    }
                                }
                                supervisionDao.updateVisitSyncStatus(visit.visitId, VisitSyncStatus.DUPLICATE_CONFLICT)
                                failedPermanent++
                                lastMessage = error.message
                            } else if (isTransientFailure(error)) {
                                failedTransient++
                                lastMessage = error?.message
                            } else if (isSecurityOrAuthError(error)) {
                                authBlocked = true
                                lastMessage = error?.message
                                break
                            } else {
                                supervisionDao.updateVisitSyncStatus(visit.visitId, VisitSyncStatus.PERMANENT_FAILURE)
                                failedPermanent++
                                lastMessage = error?.message
                            }
                        }
                    }
                }
                if (authBlocked) break
            }

            Result.success(
                VisitSyncSummary(
                    totalPending = pendingEntities.size,
                    uploadedCount = uploaded,
                    deferredUnverifiedServerTime = deferredUnverifiedTime,
                    deferredClockSkew = deferredClockSkew,
                    failedPermanent = failedPermanent,
                    failedTransient = failedTransient,
                    authBlocked = authBlocked,
                    isTrustedServerTimeAvailable = true,
                    statusMessage = lastMessage ?: buildSuccessSummaryMessage(
                        uploaded = uploaded,
                        deferredClockSkew = deferredClockSkew,
                        failedTransient = failedTransient,
                        failedPermanent = failedPermanent
                    )
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun buildSuccessSummaryMessage(
        uploaded: Int,
        deferredClockSkew: Int,
        failedTransient: Int,
        failedPermanent: Int
    ): String {
        return when {
            uploaded > 0 && deferredClockSkew == 0 && failedTransient == 0 && failedPermanent == 0 ->
                "تمت مزامنة $uploaded زيارة إلى الخادم بنجاح."
            deferredClockSkew > 0 ->
                "تم تأجيل مزامنة $deferredClockSkew زيارة لأن وقت الإنشاء الأصلي متقدم عن توقيت الخادم، وبقيت محفوظة محليًا."
            failedTransient > 0 ->
                "تعذر رفع $failedTransient زيارة مؤقتًا وستبقى محفوظة محليًا لإعادة المحاولة."
            failedPermanent > 0 ->
                "تعذر رفع $failedPermanent زيارة لعدم استيفاء شروط الاعتماد أو التكليف."
            else -> "اكتمل فحص المزامنة."
        }
    }

    private fun isRecoveryAuthOnlyError(error: Throwable?): Boolean {
        if (error is SecurityException) return true
        return (error as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.UNAUTHENTICATED
    }

    private fun isTransientFailure(error: Throwable?): Boolean {
        if (error is VisitCreateRecoveryPermissionException) return false
        if (error is VisitCreateWithRecoveryFailureException) {
            if (isSecurityOrAuthError(error.originalCreateException) ||
                isRecoveryAuthOnlyError(error.recoveryException) ||
                error.additionalRecoveryErrors.any { isRecoveryAuthOnlyError(it.exception) }
            ) {
                return false
            }
            return isTransientFailure(error.originalCreateException) ||
                isTransientFailure(error.recoveryException) ||
                error.additionalRecoveryErrors.any { isTransientFailure(it.exception) }
        }
        if (error is IOException) return true
        if (error is FirebaseFirestoreException) {
            return error.code == FirebaseFirestoreException.Code.UNAVAILABLE ||
                error.code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ||
                error.code == FirebaseFirestoreException.Code.ABORTED ||
                error.code == FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED
        }
        return false
    }

    private fun isSecurityOrAuthError(error: Throwable?): Boolean {
        if (error is VisitCreateRecoveryPermissionException) return true
        if (error is VisitCreateWithRecoveryFailureException) {
            return isSecurityOrAuthError(error.originalCreateException) ||
                isRecoveryAuthOnlyError(error.recoveryException) ||
                error.additionalRecoveryErrors.any { isRecoveryAuthOnlyError(it.exception) }
        }
        if (error is SecurityException) return true
        if (error is FirebaseFirestoreException) {
            return error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                error.code == FirebaseFirestoreException.Code.UNAUTHENTICATED
        }
        return false
    }

    private fun VisitEntity.toDomain(): Visit = Visit(
        visitId = visitId,
        uid = uid,
        employeeId = employeeId,
        supervisorName = supervisorName,
        administrationId = administrationId,
        schoolId = schoolId,
        schoolName = schoolName,
        planId = planId,
        assignmentId = assignmentId,
        visitDate = visitDate,
        latitude = latitude,
        longitude = longitude,
        gpsAccuracyMeters = gpsAccuracyMeters,
        googleMapsUrl = googleMapsUrl,
        notes = notes,
        status = status,
        isExempted = isExempted,
        createdAt = createdAt,
        syncStatus = syncStatus
    )

    private fun Visit.toEntity(overrideSyncStatus: String = syncStatus): VisitEntity = VisitEntity(
        visitId = visitId,
        uid = uid,
        employeeId = employeeId,
        supervisorName = supervisorName,
        administrationId = administrationId,
        schoolId = schoolId,
        schoolName = schoolName,
        planId = planId,
        assignmentId = assignmentId,
        visitDate = visitDate,
        latitude = latitude,
        longitude = longitude,
        gpsAccuracyMeters = gpsAccuracyMeters,
        googleMapsUrl = googleMapsUrl,
        notes = notes,
        status = status,
        isExempted = isExempted,
        createdAt = createdAt,
        syncStatus = overrideSyncStatus
    )

    private fun VisitApproval.toEntity(): VisitApprovalEntity = VisitApprovalEntity(
        visitId = visitId,
        assignmentId = assignmentId,
        planId = planId,
        schoolId = schoolId,
        supervisorId = supervisorId,
        administrationId = administrationId,
        decision = decision,
        notes = notes,
        approvedBy = approvedBy,
        approvedByUid = approvedByUid,
        approvedByRole = approvedByRole,
        createdAt = createdAt
    )
}
