package com.example.domain.repository

import com.example.domain.model.Administration
import com.example.domain.model.AuthFailureReason
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanHistory
import com.example.domain.model.School
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.SignOutResult
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitApproval
import com.example.security.VisitValidationError
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

data class AuthenticatedAuthSession(
    val uid: String,
    val email: String?,
    val sessionEpoch: Long
) {
    init {
        require(uid.isNotBlank()) { "AuthenticatedAuthSession requires a non-blank uid." }
        require(sessionEpoch > 0L) { "AuthenticatedAuthSession requires a positive sessionEpoch." }
    }
}

enum class AuthSessionReadBlockReason {
    UNAUTHENTICATED,
    PENDING_VERIFICATION,
    AUTH_OPERATION_IN_PROGRESS
}

sealed interface AuthSessionSnapshot {
    data class Authenticated(val session: AuthenticatedAuthSession) : AuthSessionSnapshot
    data class Blocked(val reason: AuthSessionReadBlockReason) : AuthSessionSnapshot
}

fun interface AuthSessionProvider {
    fun getCurrentSession(): AuthenticatedAuthSession?

    fun getSessionSnapshot(): AuthSessionSnapshot {
        val session = getCurrentSession()
        return if (session != null) {
            AuthSessionSnapshot.Authenticated(session)
        } else {
            AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)
        }
    }
}

data class VerifiedSessionCommitHandle(
    val user: User,
    val proof: AuthVerificationState.ServerVerified,
    val isStillOwned: suspend () -> Boolean,
    val confirmCommit: suspend () -> Boolean
)

interface AuthRemoteGateway {
    suspend fun signInAndVerify(rawEmployeeId: String, password: String): AuthOutcome

    suspend fun signInAndVerify(
        rawEmployeeId: String,
        password: String,
        onServerVerifiedBeforeCommit: (suspend (VerifiedSessionCommitHandle) -> AuthOutcome)?
    ): AuthOutcome {
        val outcome = signInAndVerify(rawEmployeeId, password)
        if (onServerVerifiedBeforeCommit != null && outcome is AuthOutcome.Success) {
            val proof = outcome.verificationState as? AuthVerificationState.ServerVerified
                ?: return AuthOutcome.Failure(
                    reason = AuthFailureReason.UNKNOWN_ERROR,
                    message = "تعذر التحقق من إثبات الجلسة السحابي."
                )
            return onServerVerifiedBeforeCommit(
                VerifiedSessionCommitHandle(
                    user = outcome.user,
                    proof = proof,
                    isStillOwned = { true },
                    confirmCommit = { true }
                )
            )
        }
        return outcome
    }

    suspend fun verifyCurrentSession(): AuthOutcome?

    suspend fun verifyCurrentSession(
        onServerVerifiedBeforeCommit: (suspend (VerifiedSessionCommitHandle) -> AuthOutcome)?
    ): AuthOutcome? {
        val outcome = verifyCurrentSession() ?: return null
        if (onServerVerifiedBeforeCommit != null && outcome is AuthOutcome.Success) {
            val proof = outcome.verificationState as? AuthVerificationState.ServerVerified
                ?: return AuthOutcome.Failure(
                    reason = AuthFailureReason.UNKNOWN_ERROR,
                    message = "تعذر التحقق من إثبات الجلسة السحابي."
                )
            return onServerVerifiedBeforeCommit(
                VerifiedSessionCommitHandle(
                    user = outcome.user,
                    proof = proof,
                    isStillOwned = { true },
                    confirmCommit = { true }
                )
            )
        }
        return outcome
    }
    fun getCurrentSession(): AuthenticatedAuthSession?
    fun getCurrentSessionSnapshot(): AuthSessionSnapshot {
        val session = getCurrentSession()
        return if (session != null) {
            AuthSessionSnapshot.Authenticated(session)
        } else {
            AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)
        }
    }
    suspend fun reserveSignOut(): Long
    suspend fun completeReservedSignOut(signOutOperationSeq: Long): SignOutResult
    suspend fun safeSignOut(): SignOutResult
    suspend fun safeSignOutIfMatches(
        expectedUid: String,
        expectedEmail: String?,
        expectedSessionEpoch: Long
    ): Boolean
    fun isSessionOwnedOrEndedWithoutReplacement(
        expectedUid: String,
        expectedSessionEpoch: Long
    ): Boolean
}

enum class SaveVisitFailureReason {
    UNAUTHENTICATED,
    PENDING_AUTH_VERIFICATION,
    AUTH_OPERATION_IN_PROGRESS,
    INVALID_AUTH_SESSION,
    VERIFIED_USER_NOT_FOUND,
    USER_IDENTITY_MISMATCH,
    UNAUTHORIZED_USER,
    VALIDATION_FAILED,
    EXISTING_VISIT_IDENTITY_CONFLICT,
    EXISTING_VISIT_IMMUTABLE_FIELD_CONFLICT,
    DUPLICATE_VISIT_ID,
    ACTIVE_VISIT_ALREADY_EXISTS,
    ASSIGNMENT_ALREADY_APPROVED
}

sealed interface SaveVisitResult {
    data object Success : SaveVisitResult
    data class Rejected(
        val reason: SaveVisitFailureReason,
        val message: String,
        val validationErrors: List<VisitValidationError> = emptyList()
    ) : SaveVisitResult
}

data class VisitSyncSummary(
    val totalPending: Int = 0,
    val uploadedCount: Int = 0,
    val deferredUnverifiedServerTime: Int = 0,
    val deferredClockSkew: Int = 0,
    val failedPermanent: Int = 0,
    val failedTransient: Int = 0,
    val authBlocked: Boolean = false,
    val isTrustedServerTimeAvailable: Boolean = false,
    val statusMessage: String = ""
)

interface VisitSyncWorkEnqueuer {
    fun enqueuePendingVisitSyncIfNeeded()
}

interface AuthRepository {
    suspend fun login(
        employeeId: String,
        password: String,
        rememberEmployeeId: Boolean,
        keepSignedIn: Boolean
    ): AuthOutcome

    suspend fun restorePersistentSession(): AuthOutcome?
    suspend fun verifyActiveSession(): AuthOutcome?
    suspend fun signOut(): SignOutResult
    fun getRememberedEmployeeId(): String
    fun isRememberEmployeeIdEnabled(): Boolean
    fun isKeepSignedInEnabled(): Boolean
}

interface UserRepository {
    suspend fun getUser(employeeId: String): User?
    suspend fun saveVerifiedUser(verifiedUser: ServerVerifiedUser)
    suspend fun updateLocalVerificationFlags(
        employeeId: String,
        isActive: Boolean? = null,
        isApproved: Boolean? = null
    )
    fun getUsers(roleFilter: UserRole? = null, administrationFilter: String? = null): Flow<List<User>>
    suspend fun refreshUsers(): Result<Unit>
}

interface SupervisionRepository {
    fun getVisits(): Flow<List<Visit>>
    fun observeVisitApprovals(): Flow<List<VisitApproval>> = flowOf(emptyList())
    suspend fun saveVisit(visit: Visit, assignmentStatus: String? = null): SaveVisitResult
    suspend fun refreshVisits(administrationId: String? = null): Result<Unit> =
        Result.failure(SecurityException("المزامنة السحابية للزيارات غير متاحة."))
    suspend fun submitVisitDecision(
        visit: Visit,
        decision: String,
        notes: String? = null
    ): Result<VisitApproval> = Result.failure(SecurityException("خدمة اعتماد الزيارات غير متاحة."))
    suspend fun syncPendingVisits(): Result<VisitSyncSummary> =
        Result.failure(SecurityException("مزامنة الزيارات غير متاحة."))
    fun isTrustedServerTimeSupported(): Boolean = false
    fun getAdministrations(): Flow<List<Administration>>
    suspend fun refreshAdministrations(): Result<Unit>
    suspend fun saveAdministration(administration: Administration, isNew: Boolean): Result<Unit>
    fun getSchools(administrationId: String? = null): Flow<List<School>>
    suspend fun refreshSchools(administrationId: String? = null): Result<Unit>
    suspend fun saveSchool(school: School, isNew: Boolean): Result<Unit>
    fun getMonthlyPlans(administrationId: String): Flow<List<MonthlyPlan>>
}

interface MonthlyPlanRepository {
    fun observeMonthlyPlans(
        administrationId: String? = null,
        supervisorId: String? = null
    ): Flow<List<MonthlyPlan>>

    fun observeMonthlyPlanById(planId: String): Flow<MonthlyPlan?>

    suspend fun refreshMonthlyPlans(
        administrationId: String? = null,
        supervisorId: String? = null
    ): Result<Unit>

    suspend fun fetchMonthlyPlanDetails(planId: String): Result<MonthlyPlan?>

    suspend fun createMonthlyPlan(
        plan: MonthlyPlan,
        details: String = "إنشاء خطة شهرية جديدة",
        historyId: String? = null
    ): Result<MonthlyPlan>

    suspend fun createZonePlanWithAssignments(
        plan: MonthlyPlan,
        assignments: List<PlanAssignment>,
        details: String = "إعداد خطة شهرية للموجه العام",
        historyId: String? = null
    ): Result<Pair<MonthlyPlan, List<PlanAssignment>>> = Result.failure(
        UnsupportedOperationException("Atomic Zone plan creation is not implemented by this repository.")
    )

    suspend fun updateMonthlyPlan(
        plan: MonthlyPlan,
        expectedVersion: Int,
        details: String = "تحديث الخطة الشهرية",
        historyId: String? = null
    ): Result<MonthlyPlan>

    suspend fun changeMonthlyPlanStatus(
        planId: String,
        expectedAdministrationId: String,
        targetStatus: String,
        expectedVersion: Int,
        adminNotes: String? = null,
        details: String = "تغيير حالة الخطة الشهرية إلى $targetStatus",
        historyId: String? = null,
        adminNotesUpdate: com.example.domain.model.AdminNotesUpdate = com.example.domain.model.AdminNotesUpdate.Unchanged
    ): Result<MonthlyPlan>
}

interface PlanAssignmentRepository {
    fun observeAssignments(
        planId: String? = null,
        administrationId: String? = null,
        supervisorId: String? = null
    ): Flow<List<PlanAssignment>>

    suspend fun refreshAssignments(
        planId: String? = null,
        administrationId: String? = null,
        supervisorId: String? = null
    ): Result<Unit>

    suspend fun fetchAssignmentsForPlan(planId: String): Result<List<PlanAssignment>>

    suspend fun createAssignment(
        assignment: PlanAssignment,
        details: String = "إضافة تكليف مدرسة إلى الخطة الشهرية",
        historyId: String? = null
    ): Result<PlanAssignment>

    suspend fun updateAssignment(
        assignment: PlanAssignment,
        expectedVersion: Int,
        details: String = "تحديث بيانات التكليف",
        historyId: String? = null
    ): Result<PlanAssignment>
}

interface PlanHistoryRepository {
    fun observePlanHistory(
        planId: String? = null,
        administrationId: String? = null
    ): Flow<List<PlanHistory>>

    suspend fun refreshPlanHistory(
        planId: String? = null,
        administrationId: String? = null
    ): Result<Unit>
}

interface ExceptionRequestRepository {
    suspend fun submitExceptionRequest(
        administrationId: String,
        schoolId: String,
        reason: String,
        planId: String? = null,
        assignmentId: String? = null,
        exceptionId: String? = null
    ): Result<String>
}

