package com.example.domain.model

enum class UserRole {
    GENERAL_ADMIN,
    ADMINISTRATION_MANAGER,
    SUPERVISOR,
    GENERAL_SUPERVISOR
}

val UserRole.isAnySupervisor: Boolean
    get() = this == UserRole.SUPERVISOR || this == UserRole.GENERAL_SUPERVISOR

object OrgConstants {
    const val MINYA_AZHARI_ZONE_ID = "MINYA_AZHARI_ZONE"
    const val MINYA_AZHARI_ZONE_NAME = "منطقة المنيا الأزهرية"
    const val GENERAL_SUPERVISOR_LABEL_AR = "الموجه العام"
    const val INSTITUTE_TYPE = "INSTITUTE"

    fun roleDisplayName(role: UserRole): String = when (role) {
        UserRole.GENERAL_ADMIN -> "مدير عام"
        UserRole.ADMINISTRATION_MANAGER -> "مدير إدارة"
        UserRole.SUPERVISOR -> "موجه"
        UserRole.GENERAL_SUPERVISOR -> GENERAL_SUPERVISOR_LABEL_AR
    }

    fun formatAdministrationDisplay(
        administrationId: String?,
        administrationsById: Map<String, String> = emptyMap()
    ): String {
        val cleanId = administrationId?.trim().orEmpty()
        return when {
            cleanId.isEmpty() -> "-"
            cleanId == "ALL" -> "جميع الإدارات"
            cleanId == MINYA_AZHARI_ZONE_ID -> MINYA_AZHARI_ZONE_NAME
            else -> administrationsById[cleanId] ?: cleanId
        }
    }
}

enum class AuthFailureReason {
    INVALID_INPUT,
    INVALID_CREDENTIALS,
    NETWORK_UNAVAILABLE,
    PERMISSION_DENIED,
    OPERATION_ABORTED,
    PROFILE_NOT_FOUND,
    UID_MISMATCH,
    EMPLOYEE_ID_MISMATCH,
    EMAIL_MISMATCH,
    ACCOUNT_INACTIVE,
    ACCOUNT_NOT_APPROVED,
    UNKNOWN_ROLE,
    INVALID_ADMINISTRATION,
    AUTH_OPERATION_IN_PROGRESS,
    UNKNOWN_ERROR
}

sealed interface AuthVerificationState {
    /**
     * Verified locally against the last server-verified Room profile while offline.
     * Can NEVER be used for Firestore sync or to mint [ServerVerifiedUser].
     */
    data object OfflineCached : AuthVerificationState

    /**
     * Restricted proof issued ONLY after a live Firestore Source.SERVER read and
     * full profile validation, bound to the verified user identity and session epoch.
     * Note: `internal` restricts construction outside this Gradle module, while within
     * the same module production minting is confined to `AuthRemoteDataSource`.
     */
    class ServerVerified internal constructor(
        val uid: String,
        val employeeId: String,
        val internalEmail: String,
        val sessionEpoch: Long
    ) : AuthVerificationState {
        init {
            require(uid.isNotBlank()) { "ServerVerified requires a non-blank uid." }
            require(employeeId.isNotBlank()) { "ServerVerified requires a non-blank employeeId." }
            require(internalEmail.isNotBlank()) { "ServerVerified requires a non-blank internalEmail." }
            require(sessionEpoch > 0L) { "ServerVerified requires a positive sessionEpoch." }
        }

        override fun equals(other: Any?): Boolean =
            other is ServerVerified &&
                uid == other.uid &&
                employeeId == other.employeeId &&
                internalEmail == other.internalEmail &&
                sessionEpoch == other.sessionEpoch

        override fun hashCode(): Int {
            var result = uid.hashCode()
            result = 31 * result + employeeId.hashCode()
            result = 31 * result + internalEmail.hashCode()
            result = 31 * result + sessionEpoch.hashCode()
            return result
        }

        override fun toString(): String =
            "ServerVerified(uid=$uid, employeeId=$employeeId, sessionEpoch=$sessionEpoch)"
    }
}

sealed interface AuthOutcome {
    data class Success(
        val user: User,
        val verificationState: AuthVerificationState
    ) : AuthOutcome {
        val isServerVerifiedInSession: Boolean
            get() = verificationState is AuthVerificationState.ServerVerified &&
                verificationState.uid == user.uid &&
                verificationState.employeeId == user.employeeId &&
                verificationState.internalEmail == user.internalEmail &&
                verificationState.sessionEpoch > 0L
    }
    data class Failure(val reason: AuthFailureReason, val message: String) : AuthOutcome
}

sealed interface SignOutResult {
    data object Completed : SignOutResult
    data class OperationInProgress(
        val reason: AuthFailureReason = AuthFailureReason.AUTH_OPERATION_IN_PROGRESS,
        val message: String = "توجد عملية مصادقة قيد التنفيذ حاليًا؛ تعذر تأكيد اكتمال تسجيل الخروج بعد."
    ) : SignOutResult
}

data class User(
    val uid: String,
    val employeeId: String,
    val fullName: String,
    val role: UserRole,
    val administrationId: String,
    val specialization: String?,
    val phone: String?,
    val internalEmail: String,
    val isActive: Boolean,
    val isApproved: Boolean,
    val createdAt: Long
)

class ServerVerifiedUser private constructor(
    val user: User
) {
    companion object {
        internal fun fromServerVerification(
            user: User,
            proof: AuthVerificationState.ServerVerified
        ): ServerVerifiedUser {
            require(
                proof.uid.isNotBlank() &&
                    proof.employeeId.isNotBlank() &&
                    proof.internalEmail.isNotBlank() &&
                    proof.uid == user.uid &&
                    proof.employeeId == user.employeeId &&
                    proof.internalEmail == user.internalEmail &&
                    proof.sessionEpoch > 0L
            ) {
                "ServerVerifiedUser requires a matching Source.SERVER verification proof."
            }
            return ServerVerifiedUser(user)
        }
    }
}

data class Administration(
    val administrationId: String,
    val name: String,
    val managerName: String,
    val contactInfo: String,
    val isActive: Boolean
)

data class School(
    val schoolId: String,
    val name: String,
    val type: String, // SCHOOL or INSTITUTE
    val administrationId: String,
    val address: String,
    val latitude: Double,
    val longitude: Double,
    val isActive: Boolean
)

object MonthlyPlanStatus {
    const val DRAFT = "DRAFT"
    const val PENDING_APPROVAL = "PENDING_APPROVAL"
    const val APPROVED = "APPROVED"
    const val IN_PROGRESS = "IN_PROGRESS"
    const val COMPLETED = "COMPLETED"
    const val OVERDUE = "OVERDUE"
    const val CANCELLED = "CANCELLED"

    val ALL = setOf(
        DRAFT,
        PENDING_APPROVAL,
        APPROVED,
        IN_PROGRESS,
        COMPLETED,
        OVERDUE,
        CANCELLED
    )
}

object PlanAssignmentStatus {
    const val UPCOMING = "UPCOMING"
    const val DUE_TODAY = "DUE_TODAY"
    const val OVERDUE = "OVERDUE"
    const val COMPLETED = "COMPLETED"
    const val EXEMPTED = "EXEMPTED"

    val ALL = setOf(
        UPCOMING,
        DUE_TODAY,
        OVERDUE,
        COMPLETED,
        EXEMPTED
    )
}

sealed interface AdminNotesUpdate {
    data object Unchanged : AdminNotesUpdate
    data object Clear : AdminNotesUpdate
    data class Set(val notes: String) : AdminNotesUpdate
}

data class MonthlyPlan(
    val planId: String,
    val month: Int,
    val year: Int,
    val administrationId: String,
    val supervisorId: String,
    val status: String,
    val version: Int,
    val adminNotes: String?,
    val createdBy: String? = null,
    val createdAt: Long? = null,
    val updatedAt: Long? = null
) {
    val hasCompleteFirestoreFields: Boolean
        get() = !createdBy.isNullOrBlank() &&
            createdAt != null &&
            updatedAt != null
}

data class PlanAssignment(
    val assignmentId: String,
    val planId: String,
    val administrationId: String? = null,
    val supervisorId: String? = null,
    val schoolId: String,
    val targetDate: Long,
    val status: String,
    val version: Int? = null,
    val completedVisitId: String? = null,
    val updatedAt: Long? = null
) {
    val hasCompleteFirestoreFields: Boolean
        get() = !administrationId.isNullOrBlank() &&
            !supervisorId.isNullOrBlank() &&
            version != null &&
            updatedAt != null
}

data class PlanHistory(
    val historyId: String,
    val planId: String,
    val administrationId: String,
    val action: String,
    val performedBy: String,
    val details: String,
    val createdAt: Long
)

object VisitStatus {
    const val SUBMITTED = "SUBMITTED"
    const val APPROVED = "APPROVED"
}

object VisitSyncStatus {
    const val LOCAL_ONLY = "LOCAL_ONLY"
    const val PENDING = "PENDING"
    const val SYNCED = "SYNCED"
    const val FAILED = "FAILED"
    const val DUPLICATE_CONFLICT = "DUPLICATE_CONFLICT"
    const val PERMANENT_FAILURE = "PERMANENT_FAILURE"
}

object VisitApprovalDecision {
    const val APPROVED = "APPROVED"
    const val REJECTED = "REJECTED"
}

data class VisitApproval(
    val visitId: String,
    val assignmentId: String,
    val planId: String,
    val schoolId: String,
    val supervisorId: String,
    val administrationId: String,
    val decision: String,
    val notes: String?,
    val approvedBy: String,
    val approvedByUid: String,
    val approvedByRole: String,
    val createdAt: Long
)

data class Visit(
    val visitId: String,
    val uid: String?,
    val employeeId: String,
    val supervisorName: String,
    val administrationId: String,
    val schoolId: String,
    val schoolName: String,
    val planId: String,
    val assignmentId: String?,
    val visitDate: Long,
    val latitude: Double,
    val longitude: Double,
    val gpsAccuracyMeters: Float,
    val googleMapsUrl: String,
    val notes: String,
    val status: String?,
    val isExempted: Boolean?,
    val createdAt: Long?,
    val syncStatus: String // LOCAL_ONLY, PENDING, SYNCED, FAILED
) {
    val hasCompleteFirestoreFields: Boolean
        get() = uid != null &&
            assignmentId != null &&
            status != null &&
            isExempted != null &&
            createdAt != null

    companion object {
        fun createNew(
            visitId: String,
            uid: String,
            employeeId: String,
            supervisorName: String,
            administrationId: String,
            schoolId: String,
            schoolName: String,
            planId: String,
            assignmentId: String,
            visitDate: Long,
            latitude: Double,
            longitude: Double,
            gpsAccuracyMeters: Float,
            googleMapsUrl: String,
            notes: String,
            isExempted: Boolean,
            createdAt: Long,
            syncStatus: String = VisitSyncStatus.PENDING
        ): Visit = Visit(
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
            status = VisitStatus.SUBMITTED,
            isExempted = isExempted,
            createdAt = createdAt,
            syncStatus = syncStatus
        )
    }
}

