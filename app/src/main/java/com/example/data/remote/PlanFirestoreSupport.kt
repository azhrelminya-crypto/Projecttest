package com.example.data.remote

import android.util.Log
import com.example.domain.model.AuthFailureReason
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.PlanHistory
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.isAnySupervisor
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.security.EmployeeIdAuthMapper
import com.example.security.PlanDateUtils
import com.example.security.PlanValidationError
import com.example.security.PlanValidator
import com.example.security.RemoteUserSnapshotData
import com.example.security.UserProfileValidationResult
import com.example.security.UserProfileValidator
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.security.MessageDigest
import java.util.Date
import java.util.Locale
import java.util.UUID

class PlanRemotePermissionException(message: String) : SecurityException(message)

class PlanRemoteNetworkException(message: String, cause: Throwable? = null) : Exception(message, cause)

class PlanRemoteConflictException(message: String, cause: Throwable? = null) : Exception(message, cause)

class PlanRemoteValidationException(
    message: String,
    val validationErrors: List<PlanValidationError> = emptyList(),
    val diagnosticReason: String? = null
) : IllegalArgumentException(message)

class PlanRemoteServerException(message: String, cause: Throwable? = null) : Exception(message, cause)

class PartialZonePlanCreationException(
    val planId: String,
    val committedCount: Int,
    val totalCount: Int,
    val failedChunkIndex: Int,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

internal data class RawMonthlyPlanDocument(
    val documentId: String,
    val planId: String?,
    val monthRaw: Any?,
    val yearRaw: Any?,
    val administrationId: String?,
    val supervisorId: String?,
    val status: String?,
    val versionRaw: Any?,
    val hasAdminNotesField: Boolean,
    val adminNotesRaw: Any?,
    val createdBy: String?,
    val rawCreatedAt: Any?,
    val rawUpdatedAt: Any?
)

internal data class RawPlanAssignmentDocument(
    val documentId: String,
    val assignmentId: String?,
    val planId: String?,
    val administrationId: String?,
    val supervisorId: String?,
    val schoolId: String?,
    val targetDateRaw: Any?,
    val status: String?,
    val versionRaw: Any?,
    val hasCompletedVisitIdField: Boolean,
    val completedVisitIdRaw: Any?,
    val rawUpdatedAt: Any?
)

internal data class RawPlanHistoryDocument(
    val documentId: String,
    val historyId: String?,
    val planId: String?,
    val administrationId: String?,
    val action: String?,
    val performedBy: String?,
    val details: String?,
    val rawCreatedAt: Any?
)

internal data class RawAssignmentLockDocument(
    val documentId: String,
    val assignmentId: String?,
    val administrationId: String?,
    val supervisorId: String?,
    val schoolId: String?,
    val dayKey: String? = null,
    val targetDate: Long?,
    val active: Boolean? = null,
    val rawUpdatedAt: Any?
)

internal data class RawMonthlyPlanLockDocument(
    val documentId: String,
    val planId: String?,
    val administrationId: String?,
    val supervisorId: String?,
    val month: Int?,
    val year: Int?,
    val active: Boolean? = null,
    val rawUpdatedAt: Any?
)

internal data class RawPlanSchoolLockDocument(
    val documentId: String,
    val planId: String?,
    val assignmentId: String?,
    val administrationId: String?,
    val supervisorId: String?,
    val schoolId: String?,
    val active: Boolean? = null,
    val rawUpdatedAt: Any?
)

internal data class RawAdministrationReference(
    val exists: Boolean,
    val administrationId: String?,
    val isActive: Boolean?
)

internal data class RawSchoolReference(
    val exists: Boolean,
    val schoolId: String?,
    val administrationId: String?,
    val isActive: Boolean?,
    val type: String? = null
)

internal data class RawExceptionRequestStatusRecord(
    val exceptionId: String,
    val status: String?
)

internal interface PlanTransactionScope {
    fun getMonthlyPlan(planId: String): RawMonthlyPlanDocument?
    fun getPlanAssignment(assignmentId: String): RawPlanAssignmentDocument?
    fun getPlanHistory(historyId: String): RawPlanHistoryDocument?
    fun getAdministration(administrationId: String): RawAdministrationReference
    fun getUser(employeeId: String): RemoteUserSnapshotData
    fun getSchool(schoolId: String): RawSchoolReference
    fun getAssignmentLock(lockId: String): RawAssignmentLockDocument?
    fun setAssignmentLock(lockId: String, data: Map<String, Any>)
    fun getMonthlyPlanLock(lockId: String): RawMonthlyPlanLockDocument?
    fun setMonthlyPlanLock(lockId: String, data: Map<String, Any>)
    fun getPlanSchoolLock(lockId: String): RawPlanSchoolLockDocument? = null
    fun setPlanSchoolLock(lockId: String, data: Map<String, Any>) {}

    fun setMonthlyPlan(planId: String, data: Map<String, Any>)
    fun updateMonthlyPlan(planId: String, data: Map<String, Any>)
    fun setPlanAssignment(assignmentId: String, data: Map<String, Any>)
    fun updatePlanAssignment(assignmentId: String, data: Map<String, Any>)
    fun setPlanHistory(historyId: String, data: Map<String, Any>)
    fun exceptionRequestExists(exceptionId: String): Boolean = false
    fun setExceptionRequest(exceptionId: String, data: Map<String, Any>) {}
    fun setExceptionRequestLock(assignmentId: String, data: Map<String, Any>) {}
}

internal interface PlanFirestoreGateway {
    suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData
    suspend fun getMonthlyPlanDocument(planId: String): RawMonthlyPlanDocument?
    suspend fun listMonthlyPlanDocuments(
        administrationId: String?,
        supervisorId: String?
    ): List<RawMonthlyPlanDocument>

    suspend fun getPlanAssignmentDocument(assignmentId: String): RawPlanAssignmentDocument?
    suspend fun listPlanAssignmentDocuments(
        planId: String?,
        administrationId: String?,
        supervisorId: String?
    ): List<RawPlanAssignmentDocument>

    suspend fun listPlanHistoryDocuments(
        planId: String?,
        administrationId: String?
    ): List<RawPlanHistoryDocument>

    suspend fun listExceptionRequestStatusesForAssignment(
        administrationId: String,
        assignmentId: String,
        supervisorId: String
    ): List<RawExceptionRequestStatusRecord> = emptyList()

    suspend fun findMonthlyPlanLockForOwner(
        lockId: String,
        administrationId: String,
        supervisorId: String
    ): RawMonthlyPlanLockDocument? = null

    suspend fun findAssignmentLockForOwner(
        lockId: String,
        administrationId: String,
        supervisorId: String
    ): RawAssignmentLockDocument? = null

    suspend fun findPlanSchoolLockForOwner(
        lockId: String,
        administrationId: String,
        supervisorId: String
    ): RawPlanSchoolLockDocument? = null

    suspend fun getAdministrationReference(administrationId: String): RawAdministrationReference =
        runTransaction { it.getAdministration(administrationId) }

    suspend fun getSchoolReference(schoolId: String): RawSchoolReference =
        runTransaction { it.getSchool(schoolId) }

    suspend fun getUserReference(employeeId: String): RemoteUserSnapshotData =
        runTransaction { it.getUser(employeeId) }

    suspend fun <T> runTransaction(block: (PlanTransactionScope) -> T): T
}

private class FirebasePlanTransactionScope(
    private val firestore: FirebaseFirestore,
    private val transaction: Transaction
) : PlanTransactionScope {

    override fun getMonthlyPlan(planId: String): RawMonthlyPlanDocument? {
        val snap = transaction.get(firestore.collection("monthly_plans").document(planId))
        return if (snap.exists()) mapSnapshotToRawMonthlyPlan(snap) else null
    }

    override fun getPlanAssignment(assignmentId: String): RawPlanAssignmentDocument? {
        val snap = transaction.get(firestore.collection("plan_assignments").document(assignmentId))
        return if (snap.exists()) mapSnapshotToRawPlanAssignment(snap) else null
    }

    override fun getPlanHistory(historyId: String): RawPlanHistoryDocument? {
        val snap = transaction.get(firestore.collection("plan_history").document(historyId))
        return if (snap.exists()) mapSnapshotToRawPlanHistory(snap) else null
    }

    override fun getAdministration(administrationId: String): RawAdministrationReference {
        val snap = transaction.get(firestore.collection("administrations").document(administrationId))
        return RawAdministrationReference(
            exists = snap.exists(),
            administrationId = snap.get("administrationId") as? String,
            isActive = snap.get("isActive") as? Boolean
        )
    }

    override fun getUser(employeeId: String): RemoteUserSnapshotData {
        val snap = transaction.get(firestore.collection("users").document(employeeId))
        return mapSnapshotToRemoteUser(snap)
    }

    override fun getSchool(schoolId: String): RawSchoolReference {
        val snap = transaction.get(firestore.collection("schools").document(schoolId))
        return RawSchoolReference(
            exists = snap.exists(),
            schoolId = snap.get("schoolId") as? String,
            administrationId = snap.get("administrationId") as? String,
            isActive = snap.get("isActive") as? Boolean,
            type = snap.get("type") as? String
        )
    }

    override fun setMonthlyPlan(planId: String, data: Map<String, Any>) {
        transaction.set(firestore.collection("monthly_plans").document(planId), data)
    }

    override fun updateMonthlyPlan(planId: String, data: Map<String, Any>) {
        transaction.update(firestore.collection("monthly_plans").document(planId), data)
    }

    override fun setPlanAssignment(assignmentId: String, data: Map<String, Any>) {
        transaction.set(firestore.collection("plan_assignments").document(assignmentId), data)
    }

    override fun updatePlanAssignment(assignmentId: String, data: Map<String, Any>) {
        transaction.update(firestore.collection("plan_assignments").document(assignmentId), data)
    }

    override fun setPlanHistory(historyId: String, data: Map<String, Any>) {
        transaction.set(firestore.collection("plan_history").document(historyId), data)
    }

    override fun getAssignmentLock(lockId: String): RawAssignmentLockDocument? {
        val snap = transaction.get(firestore.collection("plan_assignment_locks").document(lockId))
        return if (snap.exists()) mapSnapshotToRawAssignmentLock(snap) else null
    }

    override fun setAssignmentLock(lockId: String, data: Map<String, Any>) {
        transaction.set(firestore.collection("plan_assignment_locks").document(lockId), data)
    }

    override fun getMonthlyPlanLock(lockId: String): RawMonthlyPlanLockDocument? {
        val snap = transaction.get(firestore.collection("monthly_plan_locks").document(lockId))
        return if (snap.exists()) mapSnapshotToRawMonthlyPlanLock(snap) else null
    }

    override fun setMonthlyPlanLock(lockId: String, data: Map<String, Any>) {
        transaction.set(firestore.collection("monthly_plan_locks").document(lockId), data)
    }

    override fun getPlanSchoolLock(lockId: String): RawPlanSchoolLockDocument? {
        val snap = transaction.get(firestore.collection("plan_school_locks").document(lockId))
        return if (snap.exists()) mapSnapshotToRawPlanSchoolLock(snap) else null
    }

    override fun setPlanSchoolLock(lockId: String, data: Map<String, Any>) {
        transaction.set(firestore.collection("plan_school_locks").document(lockId), data)
    }

    override fun exceptionRequestExists(exceptionId: String): Boolean {
        return transaction.get(firestore.collection("exception_requests").document(exceptionId)).exists()
    }

    override fun setExceptionRequest(exceptionId: String, data: Map<String, Any>) {
        transaction.set(firestore.collection("exception_requests").document(exceptionId), data)
    }

    override fun setExceptionRequestLock(assignmentId: String, data: Map<String, Any>) {
        transaction.set(
            firestore.collection(PlanFirestoreSupport.COLLECTION_EXCEPTION_REQUEST_LOCKS).document(assignmentId),
            data
        )
    }
}

internal class FirebasePlanFirestoreGateway(
    private val firestore: FirebaseFirestore
) : PlanFirestoreGateway {

    override suspend fun getAdministrationReference(administrationId: String): RawAdministrationReference {
        val snap = firestore.collection(PlanFirestoreSupport.COLLECTION_ADMINISTRATIONS)
            .document(administrationId)
            .get(Source.SERVER)
            .await()
        return RawAdministrationReference(
            exists = snap.exists(),
            administrationId = snap.get("administrationId") as? String,
            isActive = snap.get("isActive") as? Boolean
        )
    }

    override suspend fun getSchoolReference(schoolId: String): RawSchoolReference {
        val snap = firestore.collection("schools")
            .document(schoolId)
            .get(Source.SERVER)
            .await()
        return RawSchoolReference(
            exists = snap.exists(),
            schoolId = snap.get("schoolId") as? String,
            administrationId = snap.get("administrationId") as? String,
            isActive = snap.get("isActive") as? Boolean,
            type = snap.get("type") as? String
        )
    }

    override suspend fun getUserReference(employeeId: String): RemoteUserSnapshotData {
        val snap = firestore.collection(PlanFirestoreSupport.COLLECTION_USERS)
            .document(employeeId)
            .get(Source.SERVER)
            .await()
        return mapSnapshotToRemoteUser(snap)
    }

    override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData {
        val snapshot = firestore.collection("users")
            .document(employeeId)
            .get(Source.SERVER)
            .await()
        return mapSnapshotToRemoteUser(snapshot)
    }

    override suspend fun getMonthlyPlanDocument(planId: String): RawMonthlyPlanDocument? {
        val snapshot = firestore.collection("monthly_plans")
            .document(planId)
            .get(Source.SERVER)
            .await()
        return if (snapshot.exists()) mapSnapshotToRawMonthlyPlan(snapshot) else null
    }

    override suspend fun listMonthlyPlanDocuments(
        administrationId: String?,
        supervisorId: String?
    ): List<RawMonthlyPlanDocument> {
        var query: Query = firestore.collection("monthly_plans")
        if (!administrationId.isNullOrBlank()) {
            query = query.whereEqualTo("administrationId", administrationId)
        }
        if (!supervisorId.isNullOrBlank()) {
            query = query.whereEqualTo("supervisorId", supervisorId)
        }
        val snapshot = query.get(Source.SERVER).await()
        return snapshot.documents.map(::mapSnapshotToRawMonthlyPlan)
    }

    override suspend fun getPlanAssignmentDocument(assignmentId: String): RawPlanAssignmentDocument? {
        val snapshot = firestore.collection("plan_assignments")
            .document(assignmentId)
            .get(Source.SERVER)
            .await()
        return if (snapshot.exists()) mapSnapshotToRawPlanAssignment(snapshot) else null
    }

    override suspend fun listPlanAssignmentDocuments(
        planId: String?,
        administrationId: String?,
        supervisorId: String?
    ): List<RawPlanAssignmentDocument> {
        var query: Query = firestore.collection("plan_assignments")
        if (!administrationId.isNullOrBlank()) {
            query = query.whereEqualTo("administrationId", administrationId)
        }
        if (!supervisorId.isNullOrBlank()) {
            query = query.whereEqualTo("supervisorId", supervisorId)
        }
        if (!planId.isNullOrBlank()) {
            query = query.whereEqualTo("planId", planId)
        }
        val snapshot = query.get(Source.SERVER).await()
        return snapshot.documents.map(::mapSnapshotToRawPlanAssignment)
    }

    override suspend fun listPlanHistoryDocuments(
        planId: String?,
        administrationId: String?
    ): List<RawPlanHistoryDocument> {
        var query: Query = firestore.collection("plan_history")
        if (!administrationId.isNullOrBlank()) {
            query = query.whereEqualTo("administrationId", administrationId)
        }
        if (!planId.isNullOrBlank()) {
            query = query.whereEqualTo("planId", planId)
        }
        val snapshot = query.get(Source.SERVER).await()
        return snapshot.documents.map(::mapSnapshotToRawPlanHistory)
    }

    override suspend fun listExceptionRequestStatusesForAssignment(
        administrationId: String,
        assignmentId: String,
        supervisorId: String
    ): List<RawExceptionRequestStatusRecord> {
        val snapshot = firestore.collection("exception_requests")
            .whereEqualTo("administrationId", administrationId)
            .whereEqualTo("supervisorId", supervisorId)
            .get(Source.SERVER)
            .await()
        return snapshot.documents
            .filter { (it.get("assignmentId") as? String)?.trim() == assignmentId }
            .map { doc ->
                RawExceptionRequestStatusRecord(
                    exceptionId = (doc.get("exceptionId") as? String)?.trim() ?: doc.id,
                    status = (doc.get("status") as? String)?.trim()
                )
            }
    }

    override suspend fun findMonthlyPlanLockForOwner(
        lockId: String,
        administrationId: String,
        supervisorId: String
    ): RawMonthlyPlanLockDocument? {
        val snapshot = firestore.collection(PlanFirestoreSupport.COLLECTION_MONTHLY_PLAN_LOCKS)
            .whereEqualTo("administrationId", administrationId)
            .whereEqualTo("supervisorId", supervisorId)
            .whereEqualTo("lockId", lockId)
            .limit(1)
            .get(Source.SERVER)
            .await()
        return snapshot.documents.firstOrNull()?.let(::mapSnapshotToRawMonthlyPlanLock)
    }

    override suspend fun findAssignmentLockForOwner(
        lockId: String,
        administrationId: String,
        supervisorId: String
    ): RawAssignmentLockDocument? {
        val snapshot = firestore.collection("plan_assignment_locks")
            .whereEqualTo("administrationId", administrationId)
            .whereEqualTo("supervisorId", supervisorId)
            .whereEqualTo("lockId", lockId)
            .limit(1)
            .get(Source.SERVER)
            .await()
        return snapshot.documents.firstOrNull()?.let(::mapSnapshotToRawAssignmentLock)
    }

    override suspend fun findPlanSchoolLockForOwner(
        lockId: String,
        administrationId: String,
        supervisorId: String
    ): RawPlanSchoolLockDocument? {
        val snapshot = firestore.collection(PlanFirestoreSupport.COLLECTION_PLAN_SCHOOL_LOCKS)
            .whereEqualTo("administrationId", administrationId)
            .whereEqualTo("supervisorId", supervisorId)
            .whereEqualTo("lockId", lockId)
            .limit(1)
            .get(Source.SERVER)
            .await()
        return snapshot.documents.firstOrNull()?.let(::mapSnapshotToRawPlanSchoolLock)
    }

    override suspend fun <T> runTransaction(block: (PlanTransactionScope) -> T): T {
        return firestore.runTransaction { tx ->
            block(FirebasePlanTransactionScope(firestore, tx))
        }.await()
    }
}

internal fun mapSnapshotToRemoteUser(snapshot: DocumentSnapshot): RemoteUserSnapshotData {
    return RemoteUserSnapshotData(
        exists = snapshot.exists(),
        uid = snapshot.get("uid") as? String,
        employeeId = snapshot.get("employeeId") as? String,
        fullName = snapshot.get("fullName"),
        roleRaw = snapshot.get("role") as? String,
        administrationId = snapshot.get("administrationId") as? String,
        specialization = snapshot.get("specialization"),
        phone = snapshot.get("phone"),
        internalEmail = snapshot.get("internalEmail") as? String,
        isActive = snapshot.get("isActive") as? Boolean,
        isApproved = snapshot.get("isApproved") as? Boolean,
        rawCreatedAt = snapshot.get("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE),
        rawUpdatedAt = snapshot.get("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    )
}

internal fun mapSnapshotToRawMonthlyPlan(doc: DocumentSnapshot): RawMonthlyPlanDocument {
    return RawMonthlyPlanDocument(
        documentId = doc.id,
        planId = doc.get("planId") as? String,
        monthRaw = doc.get("month"),
        yearRaw = doc.get("year"),
        administrationId = doc.get("administrationId") as? String,
        supervisorId = doc.get("supervisorId") as? String,
        status = doc.get("status") as? String,
        versionRaw = doc.get("version"),
        hasAdminNotesField = doc.contains("adminNotes"),
        adminNotesRaw = doc.get("adminNotes"),
        createdBy = doc.get("createdBy") as? String,
        rawCreatedAt = doc.get("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE),
        rawUpdatedAt = doc.get("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    )
}

internal fun mapSnapshotToRawPlanAssignment(doc: DocumentSnapshot): RawPlanAssignmentDocument {
    return RawPlanAssignmentDocument(
        documentId = doc.id,
        assignmentId = doc.get("assignmentId") as? String,
        planId = doc.get("planId") as? String,
        administrationId = doc.get("administrationId") as? String,
        supervisorId = doc.get("supervisorId") as? String,
        schoolId = doc.get("schoolId") as? String,
        targetDateRaw = doc.get("targetDate"),
        status = doc.get("status") as? String,
        versionRaw = doc.get("version"),
        hasCompletedVisitIdField = doc.contains("completedVisitId"),
        completedVisitIdRaw = doc.get("completedVisitId"),
        rawUpdatedAt = doc.get("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    )
}

internal fun mapSnapshotToRawPlanHistory(doc: DocumentSnapshot): RawPlanHistoryDocument {
    return RawPlanHistoryDocument(
        documentId = doc.id,
        historyId = doc.get("historyId") as? String,
        planId = doc.get("planId") as? String,
        administrationId = doc.get("administrationId") as? String,
        action = doc.get("action") as? String,
        performedBy = doc.get("performedBy") as? String,
        details = doc.get("details") as? String,
        rawCreatedAt = doc.get("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    )
}

internal fun mapSnapshotToRawAssignmentLock(doc: DocumentSnapshot): RawAssignmentLockDocument {
    return RawAssignmentLockDocument(
        documentId = doc.id,
        assignmentId = doc.get("assignmentId") as? String,
        administrationId = doc.get("administrationId") as? String,
        supervisorId = doc.get("supervisorId") as? String,
        schoolId = doc.get("schoolId") as? String,
        dayKey = doc.get("dayKey") as? String,
        targetDate = PlanFirestoreSupport.coerceStrictLong(doc.get("targetDate")),
        active = doc.get("active") as? Boolean,
        rawUpdatedAt = doc.get("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    )
}

internal fun mapSnapshotToRawMonthlyPlanLock(doc: DocumentSnapshot): RawMonthlyPlanLockDocument {
    return RawMonthlyPlanLockDocument(
        documentId = doc.id,
        planId = doc.get("planId") as? String,
        administrationId = doc.get("administrationId") as? String,
        supervisorId = doc.get("supervisorId") as? String,
        month = PlanFirestoreSupport.coerceStrictInt(doc.get("month")),
        year = PlanFirestoreSupport.coerceStrictInt(doc.get("year")),
        active = doc.get("active") as? Boolean,
        rawUpdatedAt = doc.get("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    )
}

internal fun mapSnapshotToRawPlanSchoolLock(doc: DocumentSnapshot): RawPlanSchoolLockDocument {
    return RawPlanSchoolLockDocument(
        documentId = doc.id,
        planId = doc.get("planId") as? String,
        assignmentId = doc.get("assignmentId") as? String,
        administrationId = doc.get("administrationId") as? String,
        supervisorId = doc.get("supervisorId") as? String,
        schoolId = doc.get("schoolId") as? String,
        active = doc.get("active") as? Boolean,
        rawUpdatedAt = doc.get("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    )
}

internal object PlanFirestoreSupport {
    const val COLLECTION_MONTHLY_PLANS = "monthly_plans"
    const val COLLECTION_PLAN_ASSIGNMENTS = "plan_assignments"
    const val COLLECTION_PLAN_HISTORY = "plan_history"
    const val COLLECTION_MONTHLY_PLAN_LOCKS = "monthly_plan_locks"
    const val COLLECTION_PLAN_SCHOOL_LOCKS = "plan_school_locks"
    const val COLLECTION_EXCEPTION_REQUEST_LOCKS = "exception_request_locks"
    const val COLLECTION_ADMINISTRATIONS = "administrations"
    const val COLLECTION_USERS = "users"

    fun coerceStrictInt(raw: Any?): Int? {
        return when (raw) {
            is Int -> raw
            is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) raw.toInt() else null
            else -> null
        }
    }

    fun coerceStrictLong(raw: Any?): Long? {
        return when (raw) {
            is Long -> raw
            is Int -> raw.toLong()
            else -> null
        }
    }

    fun coerceTimestampMillis(raw: Any?): Long? {
        return when (raw) {
            is Timestamp -> raw.toDate().time
            is Date -> raw.time
            is Number -> raw.toLong()
            else -> null
        }?.takeIf { it > 0L }
    }

    fun generateHistoryId(): String {
        return "hist_${UUID.randomUUID().toString().replace("-", "").take(24)}"
    }

    fun validateAndMapMonthlyPlan(doc: RawMonthlyPlanDocument): Result<MonthlyPlan> {
        val docId = doc.documentId.trim()
        val planId = doc.planId?.trim()
            ?: return Result.failure(
                PlanRemoteValidationException(
                    message = "بيانات الخطة الحالية على الخادم غير مكتملة.",
                    validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                )
            )
        if (docId != planId || !PlanValidator.isValidId(planId)) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "معرّف الخطة الشهرية المخزن على الخادم غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                )
            )
        }

        val month = coerceStrictInt(doc.monthRaw)?.takeIf { it in 1..12 }
            ?: return Result.failure(
                PlanRemoteValidationException(
                    message = "قيمة الشهر المخزنة في الخطة غير صالحة.",
                    validationErrors = listOf(PlanValidationError.INVALID_MONTH)
                )
            )
        val year = coerceStrictInt(doc.yearRaw)?.takeIf { it in 2024..2100 }
            ?: return Result.failure(
                PlanRemoteValidationException(
                    message = "قيمة السنة المخزنة في الخطة غير صالحة.",
                    validationErrors = listOf(PlanValidationError.INVALID_YEAR)
                )
            )

        val administrationId = doc.administrationId?.trim()
            ?: return Result.failure(
                PlanRemoteValidationException(
                    message = "بيانات الخطة الحالية على الخادم غير مكتملة.",
                    validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                )
            )
        if (!PlanValidator.isValidNonAllAdministrationId(administrationId)) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "معرّف الإدارة التعليمية المخزن في الخطة غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_ADMINISTRATION_ID)
                )
            )
        }

        val supervisorId = doc.supervisorId
            ?: return Result.failure(
                PlanRemoteValidationException(
                    message = "بيانات الخطة الحالية على الخادم غير مكتملة (معرّف الموجه مفقود).",
                    validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                )
            )
        if (!EmployeeIdAuthMapper.isValidNormalizedId(supervisorId)) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "معرّف الموجه المخزن في الخطة (supervisorId) غير صالح؛ يجب أن يكون بأحرف إنجليزية صغيرة وأرقام أو (_) أو (-) فقط (3-40 حرفًا).",
                    validationErrors = listOf(PlanValidationError.INVALID_SUPERVISOR_ID)
                )
            )
        }

        val status = doc.status?.trim()
            ?: return Result.failure(
                PlanRemoteValidationException(
                    message = "بيانات الخطة الحالية على الخادم غير مكتملة.",
                    validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                )
            )
        if (status !in MonthlyPlanStatus.ALL) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "حالة الخطة المخزنة على الخادم غير صالحة.",
                    validationErrors = listOf(PlanValidationError.INVALID_PLAN_STATUS)
                )
            )
        }

        val version = coerceStrictInt(doc.versionRaw)?.takeIf { it >= 1 }
            ?: return Result.failure(
                PlanRemoteValidationException(
                    message = "رقم إصدار الخطة المخزن على الخادم غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_VERSION)
                )
            )

        val adminNotes = if (doc.hasAdminNotesField) {
            val noteStr = doc.adminNotesRaw as? String
                ?: return Result.failure(
                    PlanRemoteValidationException(
                        message = "ملاحظات الإدارة المخزنة في الخطة غير صالحة.",
                        validationErrors = listOf(PlanValidationError.INVALID_ADMIN_NOTES)
                    )
                )
            if (noteStr.length > 500) {
                return Result.failure(
                    PlanRemoteValidationException(
                        message = "ملاحظات الإدارة المخزنة في الخطة تتجاوز الحد المسموح (500 حرف).",
                        validationErrors = listOf(PlanValidationError.INVALID_ADMIN_NOTES)
                    )
                )
            }
            noteStr
        } else {
            null
        }

        val createdBy = doc.createdBy
            ?: return Result.failure(
                PlanRemoteValidationException(
                    message = "بيانات الخطة الحالية على الخادم غير مكتملة (معرّف منشئ الخطة مفقود).",
                    validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                )
            )
        if (!EmployeeIdAuthMapper.isValidNormalizedId(createdBy)) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "معرّف منشئ الخطة المخزن في الخطة (createdBy) غير صالح؛ يجب أن يكون بأحرف إنجليزية صغيرة وأرقام أو (_) أو (-) فقط (3-40 حرفًا).",
                    validationErrors = listOf(PlanValidationError.INVALID_CREATED_BY)
                )
            )
        }

        val createdAt = coerceTimestampMillis(doc.rawCreatedAt)
            ?: return Result.failure(
                PlanRemoteValidationException(
                    message = "بيانات الخطة الحالية على الخادم غير مكتملة.",
                    validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                )
            )
        val updatedAt = coerceTimestampMillis(doc.rawUpdatedAt)
            ?: return Result.failure(
                PlanRemoteValidationException(
                    message = "بيانات الخطة الحالية على الخادم غير مكتملة.",
                    validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                )
            )

        return Result.success(
            MonthlyPlan(
                planId = planId,
                month = month,
                year = year,
                administrationId = administrationId,
                supervisorId = supervisorId,
                status = status,
                version = version,
                adminNotes = adminNotes,
                createdBy = createdBy,
                createdAt = createdAt,
                updatedAt = updatedAt
            )
        )
    }

    fun mapDocumentToMonthlyPlan(doc: RawMonthlyPlanDocument): MonthlyPlan? {
        return validateAndMapMonthlyPlan(doc).getOrNull()
    }

    fun mapDocumentToPlanAssignment(doc: RawPlanAssignmentDocument): PlanAssignment? {
        val docId = doc.documentId.trim()
        val assignmentId = doc.assignmentId?.trim() ?: return null
        if (docId != assignmentId || !PlanValidator.isValidId(assignmentId)) return null

        val planId = doc.planId?.trim() ?: return null
        if (!PlanValidator.isValidId(planId)) return null

        val administrationId = doc.administrationId?.trim() ?: return null
        if (!PlanValidator.isValidNonAllAdministrationId(administrationId)) return null

        val supervisorId = doc.supervisorId ?: return null
        if (!EmployeeIdAuthMapper.isValidNormalizedId(supervisorId)) return null

        val schoolId = doc.schoolId?.trim() ?: return null
        if (!PlanValidator.isValidId(schoolId)) return null

        val targetDate = coerceStrictLong(doc.targetDateRaw)?.takeIf { it > 0L } ?: return null

        val status = doc.status?.trim() ?: return null
        if (status !in PlanAssignmentStatus.ALL) return null

        val version = coerceStrictInt(doc.versionRaw)?.takeIf { it >= 1 } ?: return null

        val completedVisitId = if (doc.hasCompletedVisitIdField) {
            val visitIdStr = (doc.completedVisitIdRaw as? String)?.trim() ?: return null
            if (!PlanValidator.isValidId(visitIdStr)) return null
            visitIdStr
        } else {
            null
        }

        val updatedAt = coerceTimestampMillis(doc.rawUpdatedAt) ?: return null

        return PlanAssignment(
            assignmentId = assignmentId,
            planId = planId,
            administrationId = administrationId,
            supervisorId = supervisorId,
            schoolId = schoolId,
            targetDate = targetDate,
            status = status,
            version = version,
            completedVisitId = completedVisitId,
            updatedAt = updatedAt
        )
    }

    fun mapDocumentToPlanHistory(doc: RawPlanHistoryDocument): PlanHistory? {
        val docId = doc.documentId.trim()
        val historyId = doc.historyId?.trim() ?: return null
        if (docId != historyId || !PlanValidator.isValidId(historyId)) return null

        val planId = doc.planId?.trim() ?: return null
        if (!PlanValidator.isValidId(planId)) return null

        val administrationId = doc.administrationId?.trim() ?: return null
        if (!PlanValidator.isValidNonAllAdministrationId(administrationId)) return null

        val action = doc.action?.trim() ?: return null
        if (action.length !in 2..80) return null

        val performedBy = doc.performedBy?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (!EmployeeIdAuthMapper.isValidNormalizedId(performedBy)) return null

        val details = doc.details ?: return null
        if (details.length > 1000) return null

        val createdAt = coerceTimestampMillis(doc.rawCreatedAt) ?: return null

        return PlanHistory(
            historyId = historyId,
            planId = planId,
            administrationId = administrationId,
            action = action,
            performedBy = performedBy,
            details = details,
            createdAt = createdAt
        )
    }

    suspend fun verifyCallerFromServer(
        authSessionProvider: AuthSessionProvider,
        gateway: PlanFirestoreGateway
    ): User {
        val session = when (val snapshot = authSessionProvider.getSessionSnapshot()) {
            is AuthSessionSnapshot.Authenticated -> snapshot.session
            is AuthSessionSnapshot.Blocked -> {
                val message = when (snapshot.reason) {
                    AuthSessionReadBlockReason.PENDING_VERIFICATION ->
                        "جلسة المصادقة الحالية قيد التحقق السحابي؛ يرجى الانتظار قبل الوصول إلى الخطط."
                    AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS ->
                        "توجد عملية مصادقة قيد التنفيذ حاليًا؛ تعذر الوصول إلى الخطط الآن."
                    AuthSessionReadBlockReason.UNAUTHENTICATED ->
                        "يجب تسجيل الدخول بحساب معتمد للوصول إلى الخطط الشهرية."
                }
                throw PlanRemotePermissionException(message)
            }
        }

        val employeeId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email)
            ?: throw PlanRemotePermissionException("بريد جلسة المصادقة غير صالح.")
        val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(employeeId)
        if (EmployeeIdAuthMapper.normalizeEmailOrNull(session.email) != expectedEmail) {
            throw PlanRemotePermissionException("بريد جلسة المصادقة لا يطابق الصيغة المؤسسية المعتمدة.")
        }

        val profileSnapshot = gateway.getCallerProfileDocument(employeeId)
        val validation = UserProfileValidator.validate(
            data = profileSnapshot,
            expectedAuthUid = session.uid,
            expectedEmployeeId = employeeId,
            expectedInternalEmail = expectedEmail
        )
        return when (validation) {
            is UserProfileValidationResult.Valid -> validation.user
            is UserProfileValidationResult.Invalid -> {
                throw PlanRemotePermissionException(validation.message)
            }
        }
    }

    fun requireWriteAuthority(caller: User, targetAdministrationId: String) {
        if (!PlanValidator.isValidNonAllAdministrationId(targetAdministrationId)) {
            throw PlanRemoteValidationException(
                message = "معرّف الإدارة التعليمية غير صالح.",
                validationErrors = listOf(PlanValidationError.INVALID_ADMINISTRATION_ID)
            )
        }
        when (caller.role) {
            UserRole.GENERAL_ADMIN -> Unit
            UserRole.ADMINISTRATION_MANAGER -> {
                if (caller.administrationId != targetAdministrationId) {
                    throw PlanRemotePermissionException(
                        "مدير الإدارة لا يملك صلاحية التعديل أو الإنشاء لإدارة تعليمية أخرى."
                    )
                }
            }
            UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> {
                throw PlanRemotePermissionException(
                    "الموجه لا يملك صلاحية تنفيذ هذا التعديل الإداري على الخطط أو سجل التغييرات."
                )
            }
        }
    }

    fun validateActiveAdministrationInTransaction(
        tx: PlanTransactionScope,
        administrationId: String
    ) {
        if (administrationId == OrgConstants.MINYA_AZHARI_ZONE_ID) {
            // منطقة المنيا الأزهرية كيان تنظيمي مشرف مستقل وليست إدارة تعليمية عادية في /administrations.
            return
        }
        val adminRef = tx.getAdministration(administrationId)
        if (!adminRef.exists || adminRef.administrationId != administrationId) {
            val reason = "ADMINISTRATION_NOT_FOUND"
            Log.w("PlanDiagnostic", "Administration validation failed [$reason]: exists=${adminRef.exists}")
            throw PlanRemoteValidationException(
                message = "الإدارة التعليمية المحددة غير موجودة على الخادم.",
                validationErrors = listOf(PlanValidationError.INVALID_ADMINISTRATION_ID),
                diagnosticReason = reason
            )
        }
        if (adminRef.isActive != true) {
            val reason = "ADMINISTRATION_INACTIVE"
            Log.w("PlanDiagnostic", "Administration validation failed [$reason]: isActive=${adminRef.isActive}")
            throw PlanRemoteValidationException(
                message = "الإدارة التعليمية المحددة غير نشطة.",
                validationErrors = listOf(PlanValidationError.INVALID_ADMINISTRATION_ID),
                diagnosticReason = reason
            )
        }
    }

    fun validateSupervisorInTransaction(
        tx: PlanTransactionScope,
        supervisorId: String,
        expectedAdministrationId: String
    ) {
        val snapshot = tx.getUser(supervisorId)
        val docExists = snapshot.exists
        if (!docExists) {
            val reason = "SUPERVISOR_DOCUMENT_MISSING"
            Log.w(
                "PlanDiagnostic",
                "Supervisor validation failed [$reason]: docExists=false, profileValid=false, roleMatch=false, adminMatch=false, isActive=false, isApproved=false, canBeAssigned=false"
            )
            throw PlanRemoteValidationException(
                message = "حساب الموجه المحدد غير موجود على الخادم.",
                validationErrors = listOf(PlanValidationError.INVALID_SUPERVISOR_ID),
                diagnosticReason = reason
            )
        }
        val expectedRole = if (expectedAdministrationId == OrgConstants.MINYA_AZHARI_ZONE_ID) {
            UserRole.GENERAL_SUPERVISOR
        } else {
            UserRole.SUPERVISOR
        }
        val uid = snapshot.uid?.trim().orEmpty()
        val email = EmployeeIdAuthMapper.normalizeEmailOrNull(snapshot.internalEmail).orEmpty()
        if (uid.isEmpty() || email.isEmpty()) {
            val reason = "SUPERVISOR_PROFILE_INVALID"
            val isActive = snapshot.isActive == true
            val isApproved = snapshot.isApproved == true
            val roleMatch = snapshot.roleRaw == expectedRole.name
            val adminMatch = snapshot.administrationId == expectedAdministrationId
            Log.w(
                "PlanDiagnostic",
                "Supervisor validation failed [$reason]: docExists=true, profileValid=false, roleMatch=$roleMatch, adminMatch=$adminMatch, isActive=$isActive, isApproved=$isApproved, canBeAssigned=false"
            )
            throw PlanRemoteValidationException(
                message = "بيانات حساب الموجه غير مكتملة.",
                validationErrors = listOf(PlanValidationError.INVALID_SUPERVISOR_ID),
                diagnosticReason = reason
            )
        }
        val validated = UserProfileValidator.validate(
            data = snapshot,
            expectedAuthUid = uid,
            expectedEmployeeId = supervisorId,
            expectedInternalEmail = EmployeeIdAuthMapper.deriveInternalEmail(supervisorId)
        )
        if (validated is UserProfileValidationResult.Invalid) {
            val reason = when (validated.reason) {
                AuthFailureReason.ACCOUNT_INACTIVE -> "SUPERVISOR_INACTIVE"
                AuthFailureReason.ACCOUNT_NOT_APPROVED -> "SUPERVISOR_NOT_APPROVED"
                AuthFailureReason.UNKNOWN_ROLE -> "SUPERVISOR_ROLE_MISMATCH"
                AuthFailureReason.INVALID_ADMINISTRATION -> "SUPERVISOR_ADMINISTRATION_MISMATCH"
                else -> "SUPERVISOR_PROFILE_INVALID"
            }
            val roleMatch = snapshot.roleRaw == expectedRole.name
            val adminMatch = snapshot.administrationId == expectedAdministrationId
            val isActive = snapshot.isActive == true
            val isApproved = snapshot.isApproved == true
            Log.w(
                "PlanDiagnostic",
                "Supervisor validation failed [$reason]: docExists=true, profileValid=false, roleMatch=$roleMatch, adminMatch=$adminMatch, isActive=$isActive, isApproved=$isApproved, canBeAssigned=false, profileFailure=${validated.reason.name}"
            )
            throw PlanRemoteValidationException(
                message = "حساب الموجه غير نشط أو غير معتمد أو بياناته غير صالحة.",
                validationErrors = listOf(PlanValidationError.INVALID_SUPERVISOR_ID),
                diagnosticReason = reason
            )
        }
        val user = (validated as UserProfileValidationResult.Valid).user

        val roleMatch = user.role == expectedRole
        val adminMatch = user.administrationId == expectedAdministrationId
        val isActive = user.isActive
        val isApproved = user.isApproved
        val canBeAssigned = PlanValidator.canSupervisorBeAssignedToPlan(
            role = user.role,
            supervisorAdministrationId = user.administrationId,
            isActive = user.isActive,
            isApproved = user.isApproved,
            targetAdministrationId = expectedAdministrationId
        )

        if (!canBeAssigned) {
            val reason = when {
                !roleMatch -> "SUPERVISOR_ROLE_MISMATCH"
                !adminMatch -> "SUPERVISOR_ADMINISTRATION_MISMATCH"
                !isActive -> "SUPERVISOR_INACTIVE"
                !isApproved -> "SUPERVISOR_NOT_APPROVED"
                else -> "OTHER_VALIDATION_FAILURE"
            }
            Log.w(
                "PlanDiagnostic",
                "Supervisor validation failed [$reason]: docExists=true, profileValid=true, roleMatch=$roleMatch, adminMatch=$adminMatch, isActive=$isActive, isApproved=$isApproved, canBeAssigned=false"
            )
            throw PlanRemoteValidationException(
                message = "الموجه المحدد لا يتبع الإدارة نفسها أو لا يحمل دور موجه نشط ومعتمد.",
                validationErrors = listOf(PlanValidationError.INVALID_SUPERVISOR_ID),
                diagnosticReason = reason
            )
        }

        Log.d(
            "PlanDiagnostic",
            "Supervisor validation passed: docExists=true, profileValid=true, roleMatch=true, adminMatch=true, isActive=true, isApproved=true, canBeAssigned=true"
        )
    }

    fun validateSchoolInTransaction(
        tx: PlanTransactionScope,
        schoolId: String,
        expectedAdministrationId: String,
        requireInstituteOnly: Boolean = false
    ) {
        val school = tx.getSchool(schoolId)
        if (!school.exists || school.schoolId != schoolId) {
            val reason = "SCHOOL_NOT_FOUND"
            Log.w("PlanDiagnostic", "School validation failed [$reason]: exists=${school.exists}")
            throw PlanRemoteValidationException(
                message = if (requireInstituteOnly) "المعهد المحدد غير موجود على الخادم." else "المدرسة المحددة غير موجودة على الخادم.",
                validationErrors = listOf(PlanValidationError.INVALID_SCHOOL_ID),
                diagnosticReason = reason
            )
        }
        if (school.administrationId != expectedAdministrationId) {
            val reason = "SCHOOL_ADMINISTRATION_MISMATCH"
            Log.w("PlanDiagnostic", "School validation failed [$reason]: schoolAdminMatch=${school.administrationId == expectedAdministrationId}")
            throw PlanRemoteValidationException(
                message = "المؤسسة التعليمية المحددة تتبع إدارة تعليمية مختلفة عن الإدارة المحددة للتكليف.",
                validationErrors = listOf(PlanValidationError.INVALID_SCHOOL_ID),
                diagnosticReason = reason
            )
        }
        if (school.isActive != true) {
            val reason = "SCHOOL_INACTIVE"
            Log.w("PlanDiagnostic", "School validation failed [$reason]: isActive=${school.isActive}")
            throw PlanRemoteValidationException(
                message = if (requireInstituteOnly) "المعهد المحدد غير نشط." else "المدرسة المحددة غير نشطة.",
                validationErrors = listOf(PlanValidationError.INVALID_SCHOOL_ID),
                diagnosticReason = reason
            )
        }
        if (requireInstituteOnly && school.type != OrgConstants.INSTITUTE_TYPE) {
            val reason = "SCHOOL_NOT_INSTITUTE"
            Log.w("PlanDiagnostic", "School validation failed [$reason]: type=${school.type}")
            throw PlanRemoteValidationException(
                message = "لا يمكن إسناد مدرسة للموجه العام؛ يُسمح بالمعاهد (INSTITUTE) فقط.",
                validationErrors = listOf(PlanValidationError.INVALID_SCHOOL_ID),
                diagnosticReason = reason
            )
        }
    }

    fun buildMonthlyPlanCreatePayload(plan: MonthlyPlan, creatorEmployeeId: String): Map<String, Any> {
        val map = linkedMapOf<String, Any>(
            "planId" to plan.planId,
            "month" to plan.month,
            "year" to plan.year,
            "administrationId" to plan.administrationId,
            "supervisorId" to plan.supervisorId,
            "status" to plan.status,
            "version" to 1,
            "createdBy" to creatorEmployeeId,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        if (plan.adminNotes != null) {
            map["adminNotes"] = plan.adminNotes
        }
        return map
    }

    private fun sha256Hex(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun getAssignmentLockId(administrationId: String, supervisorId: String, schoolId: String, targetDateMillis: Long): String {
        val dayKey = PlanDateUtils.toCanonicalUtcDayKeyString(targetDateMillis)
        val canonical = "${administrationId.trim()}|${supervisorId.trim().lowercase(Locale.ROOT)}|${schoolId.trim()}|$dayKey"
        return "aslock_${sha256Hex(canonical).take(48)}"
    }

    fun getMonthlyPlanLockId(administrationId: String, supervisorId: String, year: Int, month: Int): String {
        val canonical = "${administrationId.trim()}|${supervisorId.trim().lowercase(Locale.ROOT)}|$year|$month"
        return "mplock_${sha256Hex(canonical).take(48)}"
    }

    fun getPlanSchoolLockId(planId: String, schoolId: String): String {
        return "pslock:${planId.trim()}:${schoolId.trim()}"
    }

    fun buildPlanSchoolLockClaimPayload(
        lockId: String,
        assignmentId: String,
        planId: String,
        administrationId: String,
        supervisorId: String,
        schoolId: String
    ): Map<String, Any> {
        return linkedMapOf(
            "lockId" to lockId,
            "assignmentId" to assignmentId,
            "planId" to planId,
            "administrationId" to administrationId,
            "supervisorId" to supervisorId,
            "schoolId" to schoolId,
            "active" to true,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    fun buildPlanSchoolLockReleasePayload(
        lockId: String,
        existingLock: RawPlanSchoolLockDocument
    ): Map<String, Any> {
        return linkedMapOf(
            "lockId" to lockId,
            "assignmentId" to (existingLock.assignmentId ?: ""),
            "planId" to (existingLock.planId ?: ""),
            "administrationId" to (existingLock.administrationId ?: ""),
            "supervisorId" to (existingLock.supervisorId ?: ""),
            "schoolId" to (existingLock.schoolId ?: ""),
            "active" to false,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    fun buildAssignmentLockClaimPayload(
        lockId: String,
        assignmentId: String,
        administrationId: String,
        supervisorId: String,
        schoolId: String,
        targetDateMillis: Long
    ): Map<String, Any> {
        val dayKey = PlanDateUtils.toCanonicalUtcDayKeyString(targetDateMillis)
        return linkedMapOf(
            "lockId" to lockId,
            "assignmentId" to assignmentId,
            "administrationId" to administrationId,
            "supervisorId" to supervisorId,
            "schoolId" to schoolId,
            "dayKey" to dayKey,
            "targetDate" to targetDateMillis,
            "active" to true,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    fun buildAssignmentLockReleasePayload(
        lockId: String,
        existingLock: RawAssignmentLockDocument
    ): Map<String, Any> {
        val dayKey = existingLock.dayKey?.takeIf { it.isNotBlank() }
            ?: PlanDateUtils.toCanonicalUtcDayKeyString(existingLock.targetDate ?: 0L)
        return linkedMapOf(
            "lockId" to lockId,
            "assignmentId" to (existingLock.assignmentId ?: ""),
            "administrationId" to (existingLock.administrationId ?: ""),
            "supervisorId" to (existingLock.supervisorId ?: ""),
            "schoolId" to (existingLock.schoolId ?: ""),
            "dayKey" to dayKey,
            "targetDate" to (existingLock.targetDate ?: 1L),
            "active" to false,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    fun buildMonthlyPlanLockClaimPayload(
        lockId: String,
        plan: MonthlyPlan
    ): Map<String, Any> {
        return linkedMapOf(
            "lockId" to lockId,
            "planId" to plan.planId,
            "administrationId" to plan.administrationId,
            "supervisorId" to plan.supervisorId,
            "month" to plan.month,
            "year" to plan.year,
            "active" to true,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    fun buildMonthlyPlanLockReleasePayload(
        lockId: String,
        existingLock: RawMonthlyPlanLockDocument
    ): Map<String, Any> {
        return linkedMapOf(
            "lockId" to lockId,
            "planId" to (existingLock.planId ?: ""),
            "administrationId" to (existingLock.administrationId ?: ""),
            "supervisorId" to (existingLock.supervisorId ?: ""),
            "month" to (existingLock.month ?: 1),
            "year" to (existingLock.year ?: 2024),
            "active" to false,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    fun buildExceptionRequestLockClaimPayload(
        assignmentId: String,
        exceptionId: String,
        supervisorId: String,
        administrationId: String,
        schoolId: String,
        planId: String
    ): Map<String, Any> {
        return linkedMapOf(
            "assignmentId" to assignmentId,
            "exceptionId" to exceptionId,
            "supervisorId" to supervisorId,
            "administrationId" to administrationId,
            "schoolId" to schoolId,
            "planId" to planId,
            "active" to true,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    fun resolveAdminNotesUpdate(
        existingNotes: String?,
        @Suppress("UNUSED_PARAMETER") adminNotes: String?,
        adminNotesUpdate: com.example.domain.model.AdminNotesUpdate
    ): String? {
        return when (adminNotesUpdate) {
            com.example.domain.model.AdminNotesUpdate.Clear -> null
            is com.example.domain.model.AdminNotesUpdate.Set ->
                adminNotesUpdate.notes.trim().takeIf { it.isNotEmpty() }
            com.example.domain.model.AdminNotesUpdate.Unchanged -> existingNotes
        }
    }

    fun isNetworkFailure(throwable: Throwable?): Boolean {
        if (throwable == null) return false
        return generateSequence(throwable) { it.cause }.any { cause ->
            cause is PlanRemoteNetworkException ||
                cause is UserDirectoryNetworkException ||
                cause is FirebaseNetworkException ||
                (cause is FirebaseFirestoreException && (
                    cause.code == FirebaseFirestoreException.Code.UNAVAILABLE ||
                        cause.code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED
                    ))
        }
    }

    fun buildMonthlyPlanUpdatePayload(
        plan: MonthlyPlan,
        nextVersion: Int,
        existingHasAdminNotes: Boolean
    ): Map<String, Any> {
        val map = linkedMapOf<String, Any>(
            "month" to plan.month,
            "year" to plan.year,
            "supervisorId" to plan.supervisorId,
            "status" to plan.status,
            "version" to nextVersion,
            "updatedAt" to FieldValue.serverTimestamp()
        )
        if (plan.adminNotes != null) {
            map["adminNotes"] = plan.adminNotes
        } else if (existingHasAdminNotes) {
            map["adminNotes"] = FieldValue.delete()
        }
        return map
    }

    fun buildMonthlyPlanStatusUpdatePayload(
        targetStatus: String,
        nextVersion: Int,
        resolvedNotes: String?,
        adminNotesUpdate: com.example.domain.model.AdminNotesUpdate,
        existingHasAdminNotes: Boolean
    ): Map<String, Any> {
        val map = linkedMapOf<String, Any>(
            "status" to targetStatus,
            "version" to nextVersion,
            "updatedAt" to FieldValue.serverTimestamp()
        )
        when (adminNotesUpdate) {
            com.example.domain.model.AdminNotesUpdate.Unchanged -> Unit
            com.example.domain.model.AdminNotesUpdate.Clear -> {
                if (existingHasAdminNotes) {
                    map["adminNotes"] = FieldValue.delete()
                }
            }
            is com.example.domain.model.AdminNotesUpdate.Set -> {
                if (resolvedNotes != null) {
                    map["adminNotes"] = resolvedNotes
                } else if (existingHasAdminNotes) {
                    map["adminNotes"] = FieldValue.delete()
                }
            }
        }
        return map
    }

    fun buildPlanAssignmentCreatePayload(assignment: PlanAssignment): Map<String, Any> {
        return linkedMapOf(
            "assignmentId" to assignment.assignmentId,
            "planId" to assignment.planId,
            "administrationId" to assignment.administrationId!!,
            "supervisorId" to assignment.supervisorId!!,
            "schoolId" to assignment.schoolId,
            "targetDate" to assignment.targetDate,
            "status" to assignment.status,
            "version" to 1,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    fun buildPlanAssignmentUpdatePayload(
        assignment: PlanAssignment,
        nextVersion: Int
    ): Map<String, Any> {
        return linkedMapOf(
            "schoolId" to assignment.schoolId,
            "supervisorId" to assignment.supervisorId!!,
            "targetDate" to assignment.targetDate,
            "status" to assignment.status,
            "version" to nextVersion,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    fun buildPlanHistoryCreatePayload(
        historyId: String,
        planId: String,
        administrationId: String,
        action: String,
        performedBy: String,
        details: String
    ): Map<String, Any> {
        return linkedMapOf(
            "historyId" to historyId,
            "planId" to planId,
            "administrationId" to administrationId,
            "action" to action.trim(),
            "performedBy" to performedBy,
            "details" to details,
            "createdAt" to FieldValue.serverTimestamp()
        )
    }

    fun enforceMonthlyPlanScope(plans: List<MonthlyPlan>, caller: User): List<MonthlyPlan> {
        return when (caller.role) {
            UserRole.GENERAL_ADMIN -> plans
            UserRole.ADMINISTRATION_MANAGER -> plans.filter { it.administrationId == caller.administrationId }
            UserRole.SUPERVISOR -> plans.filter {
                it.administrationId == caller.administrationId && it.supervisorId == caller.employeeId
            }
            UserRole.GENERAL_SUPERVISOR -> plans.filter {
                it.administrationId == OrgConstants.MINYA_AZHARI_ZONE_ID && it.supervisorId == caller.employeeId
            }
        }
    }

    fun enforcePlanAssignmentScope(assignments: List<PlanAssignment>, caller: User): List<PlanAssignment> {
        return when (caller.role) {
            UserRole.GENERAL_ADMIN -> assignments
            UserRole.ADMINISTRATION_MANAGER -> assignments.filter { it.administrationId == caller.administrationId }
            UserRole.SUPERVISOR -> assignments.filter {
                it.administrationId == caller.administrationId && it.supervisorId == caller.employeeId
            }
            UserRole.GENERAL_SUPERVISOR -> assignments.filter {
                it.supervisorId == caller.employeeId && it.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID
            }
        }
    }

    fun enforcePlanHistoryScope(historyList: List<PlanHistory>, caller: User): List<PlanHistory> {
        return when (caller.role) {
            UserRole.GENERAL_ADMIN -> historyList
            UserRole.ADMINISTRATION_MANAGER -> historyList.filter { it.administrationId == caller.administrationId }
            UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> emptyList()
        }
    }

    fun isPermissionDeniedFirestoreException(exception: Throwable): Boolean {
        val firestoreException = generateSequence(exception) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        return firestoreException?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
    }

    fun isNotFoundFirestoreException(exception: Throwable): Boolean {
        val firestoreException = generateSequence(exception) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        return firestoreException?.code == FirebaseFirestoreException.Code.NOT_FOUND
    }

    fun mapSanitizedException(exception: Throwable, resourceLabelAr: String): Exception {
        if (exception is CancellationException) throw exception

        val causes = generateSequence(exception) { it.cause }
        val validationEx = causes.filterIsInstance<PlanRemoteValidationException>().firstOrNull()
        if (validationEx != null) return validationEx

        val permissionEx = causes.filterIsInstance<PlanRemotePermissionException>().firstOrNull()
        if (permissionEx != null) return permissionEx

        val partialZoneEx = causes.filterIsInstance<PartialZonePlanCreationException>().firstOrNull()
        if (partialZoneEx != null) return partialZoneEx

        val conflictEx = causes.filterIsInstance<PlanRemoteConflictException>().firstOrNull()
        if (conflictEx != null) return conflictEx

        val networkEx = causes.filterIsInstance<PlanRemoteNetworkException>().firstOrNull()
        if (networkEx != null) return networkEx

        val firestoreException = causes.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
        val networkException = causes.filterIsInstance<FirebaseNetworkException>().firstOrNull()

        return when {
            firestoreException != null -> when (firestoreException.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED -> {
                    PlanRemotePermissionException(
                        "ليس لديك صلاحية لتنفيذ هذه العملية على $resourceLabelAr."
                    )
                }
                FirebaseFirestoreException.Code.UNAUTHENTICATED -> {
                    PlanRemotePermissionException(
                        "انتهت صلاحية جلسة تسجيل الدخول؛ يرجى إعادة تسجيل الدخول للوصول إلى $resourceLabelAr."
                    )
                }
                FirebaseFirestoreException.Code.UNAVAILABLE,
                FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> {
                    PlanRemoteNetworkException(
                        "تعذر الاتصال بالخادم أثناء معالجة $resourceLabelAr؛ يرجى التحقق من الشبكة والمحاولة مجددًا.",
                        firestoreException
                    )
                }
                FirebaseFirestoreException.Code.ABORTED,
                FirebaseFirestoreException.Code.ALREADY_EXISTS,
                FirebaseFirestoreException.Code.FAILED_PRECONDITION -> {
                    PlanRemoteConflictException(
                        "تعذر إتمام العملية على $resourceLabelAr بسبب تعارض مع نسخة أحدث أو حالة حالية على الخادم.",
                        firestoreException
                    )
                }
                else -> {
                    PlanRemoteServerException(
                        "تعذر إتمام العملية على $resourceLabelAr عبر الخادم حاليًا.",
                        firestoreException
                    )
                }
            }
            networkException != null -> {
                PlanRemoteNetworkException(
                    "تعذر الاتصال بالخادم أثناء معالجة $resourceLabelAr؛ يرجى التحقق من الشبكة والمحاولة مجددًا.",
                    networkException
                )
            }
            exception is SecurityException -> {
                PlanRemotePermissionException("ليس لديك صلاحية للوصول إلى $resourceLabelAr.")
            }
            else -> {
                PlanRemoteServerException("تعذر إتمام العملية على $resourceLabelAr عبر الخادم حاليًا.", exception)
            }
        }
    }
}
