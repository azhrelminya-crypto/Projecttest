package com.example.data.remote

import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.Visit
import com.example.domain.repository.AuthSessionProvider
import com.example.security.VisitValidationError
import com.example.security.VisitValidationResult
import com.example.security.VisitValidator
import com.google.firebase.Timestamp
import java.util.Date

sealed interface VisitMappingResult {
    /**
     * Bound payload envelope tied to the exact [verifiedUid] and [verifiedSessionEpoch]
     * verified at mapping time. Cannot be consumed directly without passing the final
     * pre-write validation gate [VisitFirestoreMapper.authorizePayloadForWrite].
     */
    class Success internal constructor(
        val visitId: String,
        val verifiedUid: String,
        val verifiedEmployeeId: String,
        val verifiedInternalEmail: String,
        val verifiedSessionEpoch: Long,
        private val rawPayload: Map<String, Any>
    ) : VisitMappingResult {
        internal fun extractDefensivePayloadCopy(): Map<String, Any> = LinkedHashMap(rawPayload)
    }

    data class Rejected(
        val errors: List<VisitValidationError>,
        val message: String
    ) : VisitMappingResult
}

sealed interface VisitWriteAuthorizationResult {
    data class Authorized(
        val payload: Map<String, Any>,
        val verifiedUid: String,
        val verifiedSessionEpoch: Long
    ) : VisitWriteAuthorizationResult

    data class Rejected(
        val errors: List<VisitValidationError>,
        val message: String
    ) : VisitWriteAuthorizationResult
}

/**
 * Pure local-to-Firestore payload mapper for visits.
 * Does NOT open any Firestore connection or execute any network write.
 * Queries [AuthSessionProvider.getCurrentSession] live at payload construction time,
 * requires a matching Source.SERVER-verified [AuthOutcome.Success], an explicit
 * [assignmentStatus], and a valid [trustedServerTimeMillis] (never substituting device clock).
 * Excludes local-only fields such as [Visit.syncStatus] and preserves original [Visit.createdAt].
 *
 * Pre-write gate notice: calling [authorizePayloadForWrite] immediately before a future
 * Firestore write verifies live session ownership (`uid`, `sessionEpoch`, `ServerVerified`),
 * but client-side checks do NOT make verification and Firestore write atomic; Firestore Security
 * Rules (`firestore.rules`) remain the final authoritative defense on the server.
 */
object VisitFirestoreMapper {

    fun toFirestorePayload(
        visit: Visit,
        authOutcome: AuthOutcome?,
        authSessionProvider: AuthSessionProvider,
        assignmentStatus: String?,
        trustedServerTimeMillis: Long?
    ): VisitMappingResult {
        val currentSession = authSessionProvider.getCurrentSession()
        val validation = VisitValidator.validateForSync(
            visit = visit,
            authOutcome = authOutcome,
            currentAuthSession = currentSession,
            assignmentStatus = assignmentStatus,
            trustedServerTimeMillis = trustedServerTimeMillis
        )

        if (validation is VisitValidationResult.Invalid) {
            return VisitMappingResult.Rejected(
                errors = validation.errors,
                message = validation.message
            )
        }

        val proof = ((authOutcome as? AuthOutcome.Success)?.verificationState
            as? AuthVerificationState.ServerVerified)
            ?: return VisitMappingResult.Rejected(
                errors = listOf(VisitValidationError.SERVER_REVERIFICATION_REQUIRED),
                message = "يتطلب تجهيز الحمولة إثبات تحقق سحابي صالح من Source.SERVER."
            )

        val uid = visit.uid!!
        val assignmentId = visit.assignmentId!!
        val status = visit.status!!
        val isExempted = visit.isExempted!!
        val createdAtMillis = visit.createdAt!!

        // Exact 18 keys required by firestore.rules (/visits/{visitId}) — syncStatus is strictly excluded.
        // createdAt preserves the original visit creation timestamp.
        val payload = linkedMapOf<String, Any>(
            "visitId" to visit.visitId,
            "uid" to uid,
            "employeeId" to visit.employeeId,
            "supervisorName" to visit.supervisorName.trim(),
            "administrationId" to visit.administrationId,
            "schoolId" to visit.schoolId,
            "schoolName" to visit.schoolName.trim(),
            "planId" to visit.planId,
            "assignmentId" to assignmentId,
            "visitDate" to visit.visitDate,
            "latitude" to visit.latitude,
            "longitude" to visit.longitude,
            "gpsAccuracyMeters" to visit.gpsAccuracyMeters,
            "googleMapsUrl" to visit.googleMapsUrl,
            "notes" to visit.notes,
            "status" to status,
            "isExempted" to isExempted,
            "createdAt" to Timestamp(Date(createdAtMillis))
        )

        return VisitMappingResult.Success(
            visitId = visit.visitId,
            verifiedUid = proof.uid,
            verifiedEmployeeId = proof.employeeId,
            verifiedInternalEmail = proof.internalEmail,
            verifiedSessionEpoch = proof.sessionEpoch,
            rawPayload = payload
        )
    }

    /**
     * Final pre-write validation gate for future sync layers to invoke immediately before
     * executing a Firestore write. Does NOT perform any Firestore write itself.
     */
    fun authorizePayloadForWrite(
        prepared: VisitMappingResult.Success,
        authOutcome: AuthOutcome?,
        authSessionProvider: AuthSessionProvider
    ): VisitWriteAuthorizationResult {
        val currentSession = authSessionProvider.getCurrentSession()
        val rawPayload = prepared.extractDefensivePayloadCopy()
        val validation = VisitValidator.validatePreparedPayloadForWrite(
            preparedUid = prepared.verifiedUid,
            preparedEmployeeId = prepared.verifiedEmployeeId,
            preparedInternalEmail = prepared.verifiedInternalEmail,
            preparedSessionEpoch = prepared.verifiedSessionEpoch,
            preparedVisitId = prepared.visitId,
            payload = rawPayload,
            authOutcome = authOutcome,
            currentAuthSession = currentSession
        )

        if (validation is VisitValidationResult.Invalid) {
            return VisitWriteAuthorizationResult.Rejected(
                errors = validation.errors,
                message = validation.message
            )
        }

        return VisitWriteAuthorizationResult.Authorized(
            payload = rawPayload,
            verifiedUid = prepared.verifiedUid,
            verifiedSessionEpoch = prepared.verifiedSessionEpoch
        )
    }
}
