package com.example.data.remote

import com.example.domain.model.OrgConstants
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitApproval
import com.example.domain.model.VisitApprovalDecision
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.security.EmployeeIdAuthMapper
import com.example.security.UserProfileValidationResult
import com.example.security.UserProfileValidator
import com.example.security.VisitValidator
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.util.Locale

class DuplicateAssignmentVisitConflictException(
    val assignmentId: String,
    val owningVisitId: String? = null,
    val isAssignmentCompletedOrApproved: Boolean = false,
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

data class VisitRecoveryErrorRecord(
    val operationType: OperationType,
    val path: String,
    val exception: Throwable
) {
    val firestoreCode: FirebaseFirestoreException.Code?
        get() = (exception as? FirebaseFirestoreException)?.code
}

open class VisitCreateWithRecoveryFailureException(
    val originalCreateException: Throwable,
    val recoveryException: Throwable,
    val originalOperation: OperationType = OperationType.CREATE,
    val recoveryOperation: OperationType = OperationType.GET,
    val originalPath: String,
    val recoveryPath: String,
    val additionalRecoveryErrors: List<VisitRecoveryErrorRecord> = emptyList(),
    code: FirebaseFirestoreException.Code =
        (originalCreateException as? FirebaseFirestoreException)?.code
            ?: (recoveryException as? FirebaseFirestoreException)?.code
            ?: FirebaseFirestoreException.Code.UNKNOWN,
    message: String = "تعذر إنشاء الزيارة وتعذر إكمال خطوة الاستعادة."
) : FirebaseFirestoreException(message, code, originalCreateException) {
    init {
        if (recoveryException !== originalCreateException) {
            addSuppressed(recoveryException)
        }
        additionalRecoveryErrors.forEach { extra ->
            if (extra.exception !== originalCreateException && extra.exception !== recoveryException) {
                addSuppressed(extra.exception)
            }
        }
    }

    val originalFirestoreCode: Code?
        get() = (originalCreateException as? FirebaseFirestoreException)?.code

    val recoveryFirestoreCode: Code?
        get() = (recoveryException as? FirebaseFirestoreException)?.code
}

class VisitCreateRecoveryPermissionException(
    originalCreateException: Throwable,
    recoveryException: Throwable,
    originalOperation: OperationType = OperationType.CREATE,
    recoveryOperation: OperationType = OperationType.GET,
    originalPath: String,
    recoveryPath: String,
    additionalRecoveryErrors: List<VisitRecoveryErrorRecord> = emptyList(),
    message: String = "تعذر إكمال استعادة إنشاء الزيارة بسبب قيود الصلاحيات."
) : VisitCreateWithRecoveryFailureException(
    originalCreateException = originalCreateException,
    recoveryException = recoveryException,
    originalOperation = originalOperation,
    recoveryOperation = recoveryOperation,
    originalPath = originalPath,
    recoveryPath = recoveryPath,
    additionalRecoveryErrors = additionalRecoveryErrors,
    code = FirebaseFirestoreException.Code.PERMISSION_DENIED,
    message = message
)

internal data class RawVisitDocument(
    val documentId: String,
    val visitId: String?,
    val uid: String?,
    val employeeId: String?,
    val supervisorName: String?,
    val administrationId: String?,
    val schoolId: String?,
    val schoolName: String?,
    val planId: String?,
    val assignmentId: String?,
    val visitDate: Long?,
    val latitude: Double?,
    val longitude: Double?,
    val gpsAccuracyMeters: Float?,
    val googleMapsUrl: String?,
    val notes: String?,
    val status: String?,
    val isExempted: Boolean?,
    val createdAtMillis: Long?
)

internal data class RawAssignmentVisitLockDocument(
    val assignmentId: String,
    val visitId: String?,
    val administrationId: String?,
    val supervisorId: String?,
    val schoolId: String?,
    val active: Boolean?
)

internal data class RawVisitApprovalDocument(
    val documentId: String,
    val visitId: String?,
    val assignmentId: String?,
    val planId: String?,
    val schoolId: String?,
    val supervisorId: String?,
    val administrationId: String?,
    val decision: String?,
    val notes: String?,
    val approvedBy: String?,
    val approvedByUid: String?,
    val approvedByRole: String?,
    val createdAtMillis: Long?
)

internal data class RawAssignmentRelations(
    val exists: Boolean,
    val assignmentId: String,
    val administrationId: String? = null,
    val supervisorId: String? = null,
    val schoolId: String? = null,
    val planId: String? = null,
    val status: String? = null,
    val completedVisitId: String? = null
)

internal enum class VisitCreateRemoteStatus {
    CREATED,
    ALREADY_EXISTS_MATCHING
}

internal interface VisitFirestoreGateway {
    suspend fun queryVisits(
        administrationId: String?,
        supervisorEmployeeId: String?
    ): List<RawVisitDocument>

    suspend fun queryVisitApprovals(
        administrationId: String?,
        supervisorEmployeeId: String?
    ): List<RawVisitApprovalDocument> = emptyList()

    suspend fun getVisit(visitId: String): RawVisitDocument?

    suspend fun getVisitApproval(visitId: String): RawVisitApprovalDocument? = null

    suspend fun getAssignmentStatus(assignmentId: String): String?

    suspend fun getAssignmentRelations(assignmentId: String): RawAssignmentRelations? = null

    suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument? = null

    suspend fun createVisit(visitId: String, data: Map<String, Any>)
}

internal class FirebaseVisitFirestoreGateway(
    private val firestore: FirebaseFirestore
) : VisitFirestoreGateway {

    override suspend fun queryVisits(
        administrationId: String?,
        supervisorEmployeeId: String?
    ): List<RawVisitDocument> {
        var query: com.google.firebase.firestore.Query = firestore.collection("visits")
        if (!administrationId.isNullOrBlank()) {
            query = query.whereEqualTo("administrationId", administrationId)
        }
        if (!supervisorEmployeeId.isNullOrBlank()) {
            query = query.whereEqualTo("employeeId", supervisorEmployeeId)
        }
        val snapshot = query.get(Source.SERVER).await()
        return snapshot.documents.mapNotNull { doc ->
            mapSnapshotToRawVisit(doc)
        }
    }

    override suspend fun queryVisitApprovals(
        administrationId: String?,
        supervisorEmployeeId: String?
    ): List<RawVisitApprovalDocument> {
        var query: com.google.firebase.firestore.Query = firestore.collection("visit_approvals")
        if (!administrationId.isNullOrBlank()) {
            query = query.whereEqualTo("administrationId", administrationId)
        }
        if (!supervisorEmployeeId.isNullOrBlank()) {
            query = query.whereEqualTo("supervisorId", supervisorEmployeeId)
        }
        val snapshot = query.get(Source.SERVER).await()
        return snapshot.documents.mapNotNull { doc ->
            mapSnapshotToRawApproval(doc)
        }
    }

    override suspend fun getVisit(visitId: String): RawVisitDocument? {
        val doc = firestore.collection("visits")
            .document(visitId)
            .get(Source.SERVER)
            .await()
        if (!doc.exists()) return null
        return mapSnapshotToRawVisit(doc)
    }

    override suspend fun getVisitApproval(visitId: String): RawVisitApprovalDocument? {
        val doc = firestore.collection("visit_approvals")
            .document(visitId)
            .get(Source.SERVER)
            .await()
        if (!doc.exists()) return null
        return mapSnapshotToRawApproval(doc)
    }

    override suspend fun getAssignmentStatus(assignmentId: String): String? {
        val doc = firestore.collection("plan_assignments")
            .document(assignmentId)
            .get(Source.SERVER)
            .await()
        if (!doc.exists()) return null
        return doc.getString("status")
    }

    override suspend fun getAssignmentRelations(assignmentId: String): RawAssignmentRelations {
        val doc = firestore.collection("plan_assignments")
            .document(assignmentId)
            .get(Source.SERVER)
            .await()
        if (!doc.exists()) {
            return RawAssignmentRelations(exists = false, assignmentId = assignmentId)
        }
        return RawAssignmentRelations(
            exists = true,
            assignmentId = doc.getString("assignmentId") ?: doc.id,
            administrationId = doc.getString("administrationId"),
            supervisorId = doc.getString("supervisorId"),
            schoolId = doc.getString("schoolId"),
            planId = doc.getString("planId"),
            status = doc.getString("status"),
            completedVisitId = doc.getString("completedVisitId")
        )
    }

    override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument? {
        val doc = firestore.collection("assignment_visit_locks")
            .document(assignmentId)
            .get(Source.SERVER)
            .await()
        if (!doc.exists()) return null
        return RawAssignmentVisitLockDocument(
            assignmentId = doc.getString("assignmentId") ?: doc.id,
            visitId = doc.getString("visitId"),
            administrationId = doc.getString("administrationId"),
            supervisorId = doc.getString("supervisorId"),
            schoolId = doc.getString("schoolId"),
            active = doc.getBoolean("active")
        )
    }

    override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
        val assignmentId = (data["assignmentId"] as? String)?.trim().orEmpty()
        val administrationId = (data["administrationId"] as? String)?.trim().orEmpty()
        val supervisorId = (data["employeeId"] as? String)?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val schoolId = (data["schoolId"] as? String)?.trim().orEmpty()
        val planId = (data["planId"] as? String)?.trim().orEmpty()
        if (assignmentId.isEmpty() ||
            administrationId.isEmpty() ||
            supervisorId.isEmpty() ||
            schoolId.isEmpty() ||
            planId.isEmpty()
        ) {
            throw IllegalArgumentException("بيانات التكليف أو الخطة أو المدرسة غير مكتملة لقفل الزيارة على الخادم.")
        }

        firestore.runTransaction { tx ->
            val visitRef = firestore.collection("visits").document(visitId)
            val lockRef = firestore.collection("assignment_visit_locks").document(assignmentId)
            val assignmentRef = firestore.collection("plan_assignments").document(assignmentId)

            val assignmentSnap = tx.get(assignmentRef)
            if (!assignmentSnap.exists()) {
                throw IllegalStateException("التكليف غير موجود على الخادم.")
            }

            val assignmentAdmin = assignmentSnap.getString("administrationId")?.trim().orEmpty()
            val assignmentSup = assignmentSnap.getString("supervisorId")?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val assignmentSchool = assignmentSnap.getString("schoolId")?.trim().orEmpty()
            val assignmentPlan = assignmentSnap.getString("planId")?.trim().orEmpty()
            if (assignmentAdmin != administrationId ||
                assignmentSup != supervisorId ||
                assignmentSchool != schoolId ||
                assignmentPlan != planId
            ) {
                throw IllegalStateException("بيانات الزيارة لا تتطابق مع التكليف المعتمد على الخادم.")
            }

            val assignmentStatus = assignmentSnap.getString("status")
            if (assignmentStatus == "COMPLETED") {
                throw DuplicateAssignmentVisitConflictException(
                    assignmentId = assignmentId,
                    owningVisitId = assignmentSnap.getString("completedVisitId"),
                    isAssignmentCompletedOrApproved = true,
                    message = "تم اعتماد زيارة سابقة لهذا التكليف بالفعل، وأُغلق التكليف نهائيًا ولا يمكن تسجيل زيارة جديدة."
                )
            }
            if (assignmentStatus == "EXEMPTED") {
                throw DuplicateAssignmentVisitConflictException(
                    assignmentId = assignmentId,
                    owningVisitId = null,
                    isAssignmentCompletedOrApproved = false,
                    message = "لا يمكن رفع زيارة لتكليف معفى."
                )
            }

            val planSnap = tx.get(firestore.collection("monthly_plans").document(planId))
            if (!planSnap.exists()) {
                throw IllegalStateException("الخطة الشهرية المرتبطة بالتكليف غير موجودة على الخادم.")
            }
            val planStatus = planSnap.getString("status")
            if (planStatus !in setOf("APPROVED", "IN_PROGRESS", "OVERDUE")) {
                throw IllegalStateException("لا يمكن تسجيل زيارة رسمية لخطة غير معتمدة أو ملغاة أو مكتملة (الحالة الحالية: $planStatus).")
            }
            val planSup = planSnap.getString("supervisorId")?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (planSup != supervisorId) {
                throw IllegalStateException("بيانات الموجه في الزيارة لا تطابق الخطة الشهرية المعتمدة.")
            }

            val lockSnap = tx.get(lockRef)
            if (lockSnap.exists()) {
                val lockVisitId = lockSnap.getString("visitId")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: throw DuplicateAssignmentVisitConflictException(
                        assignmentId = assignmentId,
                        owningVisitId = null,
                        isAssignmentCompletedOrApproved = false,
                        message = "يوجد قفل تكليف غير صالح يمنع إنشاء زيارة جديدة."
                    )
                if (lockVisitId == visitId) {
                    throw IllegalStateException("تعارض غير متوقع بين قفل التكليف وسجل الزيارة.")
                }

                val lockActive = lockSnap.getBoolean("active") ?: true
                val approvalSnap = tx.get(firestore.collection("visit_approvals").document(lockVisitId))
                val approvalDecision = if (approvalSnap.exists()) approvalSnap.getString("decision") else null
                val approvedRole = if (approvalSnap.exists()) approvalSnap.getString("approvedByRole") else null
                val approvalAssignment = if (approvalSnap.exists()) approvalSnap.getString("assignmentId") else null
                val approvalPlan = if (approvalSnap.exists()) approvalSnap.getString("planId") else null
                val approvalSchool = if (approvalSnap.exists()) approvalSnap.getString("schoolId") else null
                val approvalSup = if (approvalSnap.exists()) approvalSnap.getString("supervisorId")?.trim()?.lowercase(Locale.ROOT) else null
                val approvalAdmin = if (approvalSnap.exists()) approvalSnap.getString("administrationId") else null
                val approvalVisit = if (approvalSnap.exists()) (approvalSnap.getString("visitId") ?: approvalSnap.id) else null

                val isOfficiallyRejected = !lockActive &&
                    approvalSnap.exists() &&
                    approvalVisit == lockVisitId &&
                    approvalDecision == VisitApprovalDecision.REJECTED &&
                    approvalAssignment == assignmentId &&
                    approvalPlan == planId &&
                    approvalSchool == schoolId &&
                    approvalSup == supervisorId &&
                    approvalAdmin == administrationId &&
                    approvedRole in setOf("GENERAL_ADMIN", "ADMINISTRATION_MANAGER")

                if (!isOfficiallyRejected) {
                    val approved = approvalDecision == VisitApprovalDecision.APPROVED
                    throw DuplicateAssignmentVisitConflictException(
                        assignmentId = assignmentId,
                        owningVisitId = lockVisitId,
                        isAssignmentCompletedOrApproved = approved,
                        message = if (approved) {
                            "تم اعتماد زيارة سابقة لهذا التكليف بالفعل، وأُغلق التكليف نهائيًا ولا يمكن تسجيل زيارة جديدة."
                        } else {
                            "هذا التكليف لديه بالفعل زيارة مسجلة على الخادم بانتظار المراجعة والاعتماد ($lockVisitId)، ولا يمكن تسجيل زيارة أخرى قبل صدور قرار رفض رسمي."
                        }
                    )
                }
            }

            val lockPayload = mapOf<String, Any>(
                "assignmentId" to assignmentId,
                "visitId" to visitId,
                "administrationId" to administrationId,
                "supervisorId" to supervisorId,
                "schoolId" to schoolId,
                "active" to true,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            tx.set(lockRef, lockPayload)
            tx.set(visitRef, data)
            null
        }.await()
    }

    private fun mapSnapshotToRawVisit(doc: com.google.firebase.firestore.DocumentSnapshot): RawVisitDocument {
        val createdAtMillis = when (val raw = doc.get("createdAt")) {
            is Timestamp -> raw.toDate().time
            is Number -> raw.toLong()
            else -> null
        }
        val accuracy = (doc.get("gpsAccuracyMeters") as? Number)?.toFloat()
        return RawVisitDocument(
            documentId = doc.id,
            visitId = doc.getString("visitId"),
            uid = doc.getString("uid"),
            employeeId = doc.getString("employeeId"),
            supervisorName = doc.getString("supervisorName"),
            administrationId = doc.getString("administrationId"),
            schoolId = doc.getString("schoolId"),
            schoolName = doc.getString("schoolName"),
            planId = doc.getString("planId"),
            assignmentId = doc.getString("assignmentId"),
            visitDate = doc.getLong("visitDate"),
            latitude = doc.getDouble("latitude"),
            longitude = doc.getDouble("longitude"),
            gpsAccuracyMeters = accuracy,
            googleMapsUrl = doc.getString("googleMapsUrl"),
            notes = doc.getString("notes"),
            status = doc.getString("status"),
            isExempted = doc.getBoolean("isExempted"),
            createdAtMillis = createdAtMillis
        )
    }

    private fun mapSnapshotToRawApproval(doc: com.google.firebase.firestore.DocumentSnapshot): RawVisitApprovalDocument {
        val createdAtMillis = when (val raw = doc.get("createdAt")) {
            is Timestamp -> raw.toDate().time
            is Number -> raw.toLong()
            else -> null
        }
        return RawVisitApprovalDocument(
            documentId = doc.id,
            visitId = doc.getString("visitId"),
            assignmentId = doc.getString("assignmentId"),
            planId = doc.getString("planId"),
            schoolId = doc.getString("schoolId"),
            supervisorId = doc.getString("supervisorId"),
            administrationId = doc.getString("administrationId"),
            decision = doc.getString("decision"),
            notes = doc.getString("notes"),
            approvedBy = doc.getString("approvedBy"),
            approvedByUid = doc.getString("approvedByUid"),
            approvedByRole = doc.getString("approvedByRole"),
            createdAtMillis = createdAtMillis
        )
    }
}

class VisitRemoteDataSource internal constructor(
    private val gateway: VisitFirestoreGateway,
    private val authSessionProvider: AuthSessionProvider? = null,
    private val userRemoteDataSource: UserDirectoryRemoteSource? = null,
    private val administrationRemoteDataSource: AdministrationRemoteDataSource? = null
) {
    internal constructor(
        firestore: FirebaseFirestore,
        authSessionProvider: AuthSessionProvider? = null,
        userRemoteDataSource: UserDirectoryRemoteSource? = null,
        administrationRemoteDataSource: AdministrationRemoteDataSource? = null
    ) : this(
        gateway = FirebaseVisitFirestoreGateway(firestore),
        authSessionProvider = authSessionProvider,
        userRemoteDataSource = userRemoteDataSource ?: UserRemoteDataSource(firestore),
        administrationRemoteDataSource = administrationRemoteDataSource ?: AdministrationRemoteDataSource(firestore, authSessionProvider, userRemoteDataSource)
    )

    private suspend fun verifyCallerFromServer(): User {
        val sessionProvider = authSessionProvider
            ?: throw SecurityException("لا يمكن التحقق من جلسة المصادقة على الخادم للوصول إلى الزيارات.")
        val userRemote = userRemoteDataSource
            ?: throw SecurityException("مصدر التحقق من صلاحيات المستخدم غير متاح للوصول إلى الزيارات.")

        val session = when (val snapshot = sessionProvider.getSessionSnapshot()) {
            is AuthSessionSnapshot.Authenticated -> snapshot.session
            is AuthSessionSnapshot.Blocked -> {
                val msg = when (snapshot.reason) {
                    AuthSessionReadBlockReason.PENDING_VERIFICATION ->
                        "جلسة المصادقة قيد التحقق السحابي؛ تعذر قراءة الزيارات قبل التحقق."
                    AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS ->
                        "توجد عملية مصادقة قيد التنفيذ حاليًا؛ يرجى المحاولة بعد لحظات."
                    AuthSessionReadBlockReason.UNAUTHENTICATED ->
                        "يجب تسجيل الدخول بحساب معتمد للوصول إلى الزيارات الميدانية."
                }
                throw SecurityException(msg)
            }
        }

        val empId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email)
            ?: throw SecurityException("بريد جلسة المصادقة غير صالح.")
        val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(empId)
        if (EmployeeIdAuthMapper.normalizeEmailOrNull(session.email) != expectedEmail) {
            throw SecurityException("بريد جلسة المصادقة لا يطابق الصيغة المؤسسية المعتمدة.")
        }

        val profileResult = userRemote.fetchCallerProfile(empId)
        if (profileResult.isFailure) {
            throw (profileResult.exceptionOrNull()
                ?: PlanRemoteServerException("تعذر التحقق من صلاحيات المستخدم على الخادم."))
        }
        val profileData = profileResult.getOrNull()
            ?: throw SecurityException("تعذر قراءة الملف الوظيفي من الخادم.")
        val validation = UserProfileValidator.validate(
            data = profileData,
            expectedAuthUid = session.uid,
            expectedEmployeeId = empId,
            expectedInternalEmail = expectedEmail
        )
        return when (validation) {
            is UserProfileValidationResult.Valid -> validation.user
            is UserProfileValidationResult.Invalid -> throw SecurityException(validation.message)
        }
    }

    suspend fun fetchVisits(administrationIdFilter: String? = null): Result<List<Visit>> {
        return try {
            val caller = verifyCallerFromServer()
            val cleanAdminFilter = administrationIdFilter?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }

            val rawDocs = if (caller.role == UserRole.GENERAL_SUPERVISOR && cleanAdminFilter == null) {
                val adminRemote = administrationRemoteDataSource
                    ?: return Result.failure(SecurityException("مصدر الإدارات التعليمية غير متاح للموجه العام."))
                val adminsResult = adminRemote.fetchAdministrations()
                if (adminsResult.isFailure) {
                    return Result.failure(adminsResult.exceptionOrNull() ?: Exception("تعذر جلب الإدارات التعليمية النشطة لتحديث الزيارات."))
                }
                val eligibleAdmins = adminsResult.getOrNull().orEmpty()
                    .filter { it.isActive && it.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID && it.administrationId != "ALL" }

                val accumulated = mutableMapOf<String, RawVisitDocument>()
                for (admin in eligibleAdmins) {
                    val docs = gateway.queryVisits(
                        administrationId = admin.administrationId,
                        supervisorEmployeeId = caller.employeeId
                    )
                    for (doc in docs) {
                        val vId = doc.visitId?.trim()?.takeIf { it.isNotEmpty() } ?: doc.documentId
                        accumulated[vId] = doc
                    }
                }
                accumulated.values.toList()
            } else {
                val (queryAdmin, querySupervisor) = when (caller.role) {
                    UserRole.GENERAL_ADMIN -> cleanAdminFilter to null
                    UserRole.ADMINISTRATION_MANAGER -> {
                        if (cleanAdminFilter != null && cleanAdminFilter != caller.administrationId) {
                            throw SecurityException("مدير الإدارة لا يملك صلاحية عرض زيارات إدارة تعليمية أخرى.")
                        }
                        caller.administrationId to null
                    }
                    UserRole.SUPERVISOR -> {
                        if (cleanAdminFilter != null && cleanAdminFilter != caller.administrationId) {
                            throw SecurityException("الموجه لا يملك صلاحية عرض زيارات إدارة تعليمية أخرى.")
                        }
                        caller.administrationId to caller.employeeId
                    }
                    UserRole.GENERAL_SUPERVISOR -> {
                        if (cleanAdminFilter == OrgConstants.MINYA_AZHARI_ZONE_ID) {
                            throw SecurityException("الزيارات ترتبط بالإدارة التعليمية الأصلية للمعهد وليس بالمنطقة مباشرة.")
                        }
                        cleanAdminFilter to caller.employeeId
                    }
                }
                gateway.queryVisits(
                    administrationId = queryAdmin,
                    supervisorEmployeeId = querySupervisor
                )
            }

            val visits = rawDocs.mapNotNull { doc -> mapRawToDomain(doc) }
            val scoped = when (caller.role) {
                UserRole.GENERAL_ADMIN -> visits.filter {
                    cleanAdminFilter == null || it.administrationId == cleanAdminFilter
                }
                UserRole.ADMINISTRATION_MANAGER -> visits.filter {
                    it.administrationId == caller.administrationId
                }
                UserRole.SUPERVISOR -> visits.filter {
                    it.administrationId == caller.administrationId &&
                        it.employeeId.lowercase(Locale.ROOT) == caller.employeeId.lowercase(Locale.ROOT)
                }
                UserRole.GENERAL_SUPERVISOR -> visits.filter {
                    it.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID &&
                        it.employeeId.lowercase(Locale.ROOT) == caller.employeeId.lowercase(Locale.ROOT) &&
                        (cleanAdminFilter == null || it.administrationId == cleanAdminFilter)
                }
            }
            Result.success(scoped)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "visits")
            Result.failure(e)
        }
    }

    suspend fun fetchVisitApprovals(administrationIdFilter: String? = null): Result<List<VisitApproval>> {
        return try {
            val caller = verifyCallerFromServer()
            val cleanAdminFilter = administrationIdFilter?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }

            val rawDocs = if (caller.role == UserRole.GENERAL_SUPERVISOR && cleanAdminFilter == null) {
                val adminRemote = administrationRemoteDataSource
                    ?: return Result.failure(SecurityException("مصدر الإدارات التعليمية غير متاح للموجه العام."))
                val adminsResult = adminRemote.fetchAdministrations()
                if (adminsResult.isFailure) {
                    return Result.failure(adminsResult.exceptionOrNull() ?: Exception("تعذر جلب الإدارات التعليمية النشطة لتحديث قرارات الاعتماد."))
                }
                val eligibleAdmins = adminsResult.getOrNull().orEmpty()
                    .filter { it.isActive && it.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID && it.administrationId != "ALL" }

                val accumulated = mutableMapOf<String, RawVisitApprovalDocument>()
                for (admin in eligibleAdmins) {
                    val docs = gateway.queryVisitApprovals(
                        administrationId = admin.administrationId,
                        supervisorEmployeeId = caller.employeeId
                    )
                    for (doc in docs) {
                        val vId = doc.visitId?.trim()?.takeIf { it.isNotEmpty() } ?: doc.documentId
                        accumulated[vId] = doc
                    }
                }
                accumulated.values.toList()
            } else {
                val (queryAdmin, querySupervisor) = when (caller.role) {
                    UserRole.GENERAL_ADMIN -> cleanAdminFilter to null
                    UserRole.ADMINISTRATION_MANAGER -> {
                        if (cleanAdminFilter != null && cleanAdminFilter != caller.administrationId) {
                            throw SecurityException("مدير الإدارة لا يملك صلاحية عرض قرارات اعتماد إدارة تعليمية أخرى.")
                        }
                        caller.administrationId to null
                    }
                    UserRole.SUPERVISOR -> {
                        if (cleanAdminFilter != null && cleanAdminFilter != caller.administrationId) {
                            throw SecurityException("الموجه لا يملك صلاحية عرض قرارات اعتماد إدارة تعليمية أخرى.")
                        }
                        caller.administrationId to caller.employeeId
                    }
                    UserRole.GENERAL_SUPERVISOR -> {
                        if (cleanAdminFilter == OrgConstants.MINYA_AZHARI_ZONE_ID) {
                            throw SecurityException("قرارات الاعتماد ترتبط بالإدارة التعليمية الأصلية للمعهد وليس بالمنطقة مباشرة.")
                        }
                        cleanAdminFilter to caller.employeeId
                    }
                }
                gateway.queryVisitApprovals(
                    administrationId = queryAdmin,
                    supervisorEmployeeId = querySupervisor
                )
            }

            val approvals = rawDocs.mapNotNull { doc -> mapRawApprovalToDomain(doc) }
            val scoped = when (caller.role) {
                UserRole.GENERAL_ADMIN -> approvals.filter {
                    cleanAdminFilter == null || it.administrationId == cleanAdminFilter
                }
                UserRole.ADMINISTRATION_MANAGER -> approvals.filter {
                    it.administrationId == caller.administrationId
                }
                UserRole.SUPERVISOR -> approvals.filter {
                    it.administrationId == caller.administrationId &&
                        it.supervisorId.lowercase(Locale.ROOT) == caller.employeeId.lowercase(Locale.ROOT)
                }
                UserRole.GENERAL_SUPERVISOR -> approvals.filter {
                    it.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID &&
                        it.supervisorId.lowercase(Locale.ROOT) == caller.employeeId.lowercase(Locale.ROOT) &&
                        (cleanAdminFilter == null || it.administrationId == cleanAdminFilter)
                }
            }
            Result.success(scoped)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "visit_approvals")
            Result.failure(e)
        }
    }

    internal suspend fun fetchRemoteVisitById(visitId: String): Visit? {
        return try {
            val doc = gateway.getVisit(visitId) ?: return null
            mapRawToDomain(doc)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    internal suspend fun fetchRemoteVisitApprovalByVisitId(visitId: String): VisitApproval? {
        return try {
            val doc = gateway.getVisitApproval(visitId) ?: return null
            mapRawApprovalToDomain(doc)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    internal suspend fun fetchAssignmentStatus(assignmentId: String): Result<String?> {
        return try {
            verifyCallerFromServer()
            Result.success(gateway.getAssignmentStatus(assignmentId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "plan_assignments/$assignmentId")
            Result.failure(e)
        }
    }

    private class RecoveryStepException(
        val path: String,
        val causeException: Throwable
    ) : Exception(causeException.message, causeException)

    private fun extractAssignmentId(payload: Map<String, Any>): String {
        return (payload["assignmentId"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: "unknown"
    }

    private fun isPermissionError(error: Throwable): Boolean {
        if (error is SecurityException) return true
        return (error as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
    }

    private fun isTransientRecoveryException(error: Throwable): Boolean {
        if (error is java.io.IOException) return true
        val code = (error as? FirebaseFirestoreException)?.code ?: return false
        return code == FirebaseFirestoreException.Code.UNAVAILABLE ||
            code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ||
            code == FirebaseFirestoreException.Code.ABORTED ||
            code == FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED
    }

    private fun buildRecoveryFailureException(
        originalCreateException: Throwable,
        primaryRecoveryError: VisitRecoveryErrorRecord,
        allRecoveryErrors: List<VisitRecoveryErrorRecord>,
        visitPath: String,
        allowDirectTransientReturn: Boolean,
        allowRecoveryPermissionCodePromotion: Boolean = false
    ): Throwable {
        val originalIsPermissionError = isPermissionError(originalCreateException)
        val permissionError = allRecoveryErrors.firstOrNull { isPermissionError(it.exception) }
        if (originalIsPermissionError && permissionError != null) {
            val additional = allRecoveryErrors.filter { it !== permissionError }
            return VisitCreateRecoveryPermissionException(
                originalCreateException = originalCreateException,
                recoveryException = permissionError.exception,
                originalOperation = OperationType.CREATE,
                recoveryOperation = permissionError.operationType,
                originalPath = visitPath,
                recoveryPath = permissionError.path,
                additionalRecoveryErrors = additional
            )
        }

        val originalCode = (originalCreateException as? FirebaseFirestoreException)?.code
        if (allowDirectTransientReturn &&
            !originalIsPermissionError &&
            isTransientRecoveryException(primaryRecoveryError.exception)
        ) {
            val recoveryEx = primaryRecoveryError.exception
            if (recoveryEx !== originalCreateException) {
                recoveryEx.addSuppressed(originalCreateException)
            }
            return recoveryEx
        }

        val additional = allRecoveryErrors.filter { it !== primaryRecoveryError }
        val effectiveCode = when {
            allowRecoveryPermissionCodePromotion &&
                permissionError != null &&
                !isTransientRecoveryException(originalCreateException) ->
                FirebaseFirestoreException.Code.PERMISSION_DENIED
            originalCode != null -> originalCode
            allowRecoveryPermissionCodePromotion &&
                !isTransientRecoveryException(originalCreateException) ->
                (primaryRecoveryError.exception as? FirebaseFirestoreException)?.code
                    ?: FirebaseFirestoreException.Code.UNKNOWN
            else -> FirebaseFirestoreException.Code.UNKNOWN
        }
        return VisitCreateWithRecoveryFailureException(
            originalCreateException = originalCreateException,
            recoveryException = primaryRecoveryError.exception,
            originalOperation = OperationType.CREATE,
            recoveryOperation = primaryRecoveryError.operationType,
            originalPath = visitPath,
            recoveryPath = primaryRecoveryError.path,
            additionalRecoveryErrors = additional,
            code = effectiveCode
        )
    }

    private fun DuplicateAssignmentVisitConflictException.withPreservedErrors(
        originalCreateException: Throwable,
        recoveryErrors: List<VisitRecoveryErrorRecord>
    ): DuplicateAssignmentVisitConflictException {
        return DuplicateAssignmentVisitConflictException(
            assignmentId = assignmentId,
            owningVisitId = owningVisitId,
            isAssignmentCompletedOrApproved = isAssignmentCompletedOrApproved,
            message = message ?: "تعارض في قفل التكليف.",
            cause = originalCreateException
        ).apply {
            recoveryErrors.forEach { rec ->
                if (rec.exception !== originalCreateException) {
                    addSuppressed(rec.exception)
                }
            }
        }
    }

    internal suspend fun createVisit(
        visitId: String,
        payload: Map<String, Any>
    ): Result<VisitCreateRemoteStatus> {
        return try {
            gateway.createVisit(visitId, payload)
            Result.success(VisitCreateRemoteStatus.CREATED)
        } catch (e: CancellationException) {
            throw e
        } catch (e: DuplicateAssignmentVisitConflictException) {
            handleFirestoreError(e, OperationType.CREATE, "visits/$visitId")
            Result.failure(e)
        } catch (e: Exception) {
            // Always log the original CREATE exception once with OperationType.CREATE and its original code.
            handleFirestoreError(e, OperationType.CREATE, "visits/$visitId")

            val firestoreCode = (e as? FirebaseFirestoreException)?.code
            val recoveryErrors = mutableListOf<VisitRecoveryErrorRecord>()
            var visitReadFailed = false

            if (firestoreCode == FirebaseFirestoreException.Code.ALREADY_EXISTS ||
                firestoreCode == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                firestoreCode == FirebaseFirestoreException.Code.ABORTED
            ) {
                val existingRemote = try {
                    gateway.getVisit(visitId)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (ex: Exception) {
                    handleFirestoreError(ex, OperationType.GET, "visits/$visitId")
                    recoveryErrors += VisitRecoveryErrorRecord(
                        operationType = OperationType.GET,
                        path = "visits/$visitId",
                        exception = ex
                    )
                    visitReadFailed = true
                    null
                }
                if (existingRemote != null) {
                    val assignmentPath = "plan_assignments/${extractAssignmentId(payload)}"
                    val relationsValid = try {
                        verifyAssignmentRelationsForRetry(visitId, payload)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (ex: Exception) {
                        handleFirestoreError(ex, OperationType.GET, assignmentPath)
                        val record = VisitRecoveryErrorRecord(
                            operationType = OperationType.GET,
                            path = assignmentPath,
                            exception = ex
                        )
                        return Result.failure(
                            buildRecoveryFailureException(
                                originalCreateException = e,
                                primaryRecoveryError = record,
                                allRecoveryErrors = listOf(record),
                                visitPath = "visits/$visitId",
                                allowDirectTransientReturn = true,
                                allowRecoveryPermissionCodePromotion = true
                            )
                        )
                    }
                    val payloadMatches = matchesExistingVisit(existingRemote, payload)
                    if (!payloadMatches || !relationsValid) {
                        val conflict = IllegalStateException(
                            "يوجد سجل زيارة أو ارتباط تكليف غير متطابق على الخادم بنفس المعرّف.",
                            e
                        )
                        return Result.failure(conflict)
                    }
                    // Never release or replace an active lock for another visit during an idempotent retry.
                    val assignmentConflict = try {
                        detectConflictingActiveLockOnRetry(visitId, payload)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (stepEx: RecoveryStepException) {
                        handleFirestoreError(stepEx.causeException, OperationType.GET, stepEx.path)
                        val record = VisitRecoveryErrorRecord(
                            operationType = OperationType.GET,
                            path = stepEx.path,
                            exception = stepEx.causeException
                        )
                        return Result.failure(
                            buildRecoveryFailureException(
                                originalCreateException = e,
                                primaryRecoveryError = record,
                                allRecoveryErrors = listOf(record),
                                visitPath = "visits/$visitId",
                                allowDirectTransientReturn = true,
                                allowRecoveryPermissionCodePromotion = true
                            )
                        )
                    } catch (ex: Exception) {
                        val lockPath = "assignment_visit_locks/${extractAssignmentId(payload)}"
                        handleFirestoreError(ex, OperationType.GET, lockPath)
                        val record = VisitRecoveryErrorRecord(
                            operationType = OperationType.GET,
                            path = lockPath,
                            exception = ex
                        )
                        return Result.failure(
                            buildRecoveryFailureException(
                                originalCreateException = e,
                                primaryRecoveryError = record,
                                allRecoveryErrors = listOf(record),
                                visitPath = "visits/$visitId",
                                allowDirectTransientReturn = true,
                                allowRecoveryPermissionCodePromotion = true
                            )
                        )
                    }
                    if (assignmentConflict != null) {
                        return Result.failure(assignmentConflict.withPreservedErrors(e, recoveryErrors))
                    }
                    return Result.success(VisitCreateRemoteStatus.ALREADY_EXISTS_MATCHING)
                }
            }

            if (firestoreCode == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                firestoreCode == FirebaseFirestoreException.Code.ALREADY_EXISTS ||
                firestoreCode == FirebaseFirestoreException.Code.FAILED_PRECONDITION ||
                firestoreCode == FirebaseFirestoreException.Code.ABORTED
            ) {
                val conflict = try {
                    detectDuplicateAssignmentConflict(
                        visitId = visitId,
                        payload = payload,
                        visitReadFailed = visitReadFailed
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (stepEx: RecoveryStepException) {
                    handleFirestoreError(stepEx.causeException, OperationType.GET, stepEx.path)
                    recoveryErrors += VisitRecoveryErrorRecord(
                        operationType = OperationType.GET,
                        path = stepEx.path,
                        exception = stepEx.causeException
                    )
                    return Result.failure(
                        buildRecoveryFailureException(
                            originalCreateException = e,
                            primaryRecoveryError = recoveryErrors.first(),
                            allRecoveryErrors = recoveryErrors,
                            visitPath = "visits/$visitId",
                            allowDirectTransientReturn = !visitReadFailed
                        )
                    )
                } catch (ex: Exception) {
                    val assignmentPath = "plan_assignments/${extractAssignmentId(payload)}"
                    handleFirestoreError(ex, OperationType.GET, assignmentPath)
                    recoveryErrors += VisitRecoveryErrorRecord(
                        operationType = OperationType.GET,
                        path = assignmentPath,
                        exception = ex
                    )
                    return Result.failure(
                        buildRecoveryFailureException(
                            originalCreateException = e,
                            primaryRecoveryError = recoveryErrors.first(),
                            allRecoveryErrors = recoveryErrors,
                            visitPath = "visits/$visitId",
                            allowDirectTransientReturn = !visitReadFailed
                        )
                    )
                }
                if (conflict != null) {
                    return Result.failure(conflict.withPreservedErrors(e, recoveryErrors))
                }
            }

            if (recoveryErrors.isNotEmpty()) {
                return Result.failure(
                    buildRecoveryFailureException(
                        originalCreateException = e,
                        primaryRecoveryError = recoveryErrors.first(),
                        allRecoveryErrors = recoveryErrors,
                        visitPath = "visits/$visitId",
                        allowDirectTransientReturn = false
                    )
                )
            }

            Result.failure(e)
        }
    }

    private suspend fun verifyAssignmentRelationsForRetry(
        visitId: String,
        payload: Map<String, Any>
    ): Boolean {
        val assignmentId = (payload["assignmentId"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return false
        val expectedAdmin = (payload["administrationId"] as? String)?.trim().orEmpty()
        val expectedSup = (payload["employeeId"] as? String)?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val expectedSchool = (payload["schoolId"] as? String)?.trim().orEmpty()
        val expectedPlan = (payload["planId"] as? String)?.trim().orEmpty()
        if (expectedAdmin.isEmpty() || expectedSup.isEmpty() || expectedSchool.isEmpty() || expectedPlan.isEmpty()) {
            return false
        }

        val relations = gateway.getAssignmentRelations(assignmentId)
            ?: throw IllegalStateException("تعذر قراءة ارتباطات التكليف من الخادم.")
        if (!relations.exists) return false
        if (relations.assignmentId != assignmentId) return false
        if (relations.administrationId?.trim() != expectedAdmin) return false
        if (relations.supervisorId?.trim()?.lowercase(Locale.ROOT) != expectedSup) return false
        if (relations.schoolId?.trim() != expectedSchool) return false
        if (relations.planId?.trim() != expectedPlan) return false

        val status = relations.status?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (status !in com.example.domain.model.PlanAssignmentStatus.ALL) return false
        if (status == com.example.domain.model.PlanAssignmentStatus.EXEMPTED) return false
        if (status == com.example.domain.model.PlanAssignmentStatus.COMPLETED) {
            if (relations.completedVisitId?.trim() != visitId) return false
        } else {
            if (status !in setOf(
                    com.example.domain.model.PlanAssignmentStatus.UPCOMING,
                    com.example.domain.model.PlanAssignmentStatus.DUE_TODAY,
                    com.example.domain.model.PlanAssignmentStatus.OVERDUE
                )) {
                return false
            }
        }
        return true
    }

    private suspend fun validateLockAndOfficialRejection(
        assignmentId: String,
        expectedAdmin: String,
        expectedSup: String,
        expectedSchool: String,
        expectedPlan: String,
        currentVisitId: String,
        remoteLock: RawAssignmentVisitLockDocument?
    ): DuplicateAssignmentVisitConflictException? {
        if (remoteLock == null) {
            return DuplicateAssignmentVisitConflictException(
                assignmentId = assignmentId,
                owningVisitId = null,
                isAssignmentCompletedOrApproved = false,
                message = "قفل التكليف مفقود على الخادم."
            )
        }
        val lockAssignmentId = remoteLock.assignmentId.trim().takeIf { it.isNotEmpty() }
            ?: return DuplicateAssignmentVisitConflictException(
                assignmentId = assignmentId,
                owningVisitId = remoteLock.visitId,
                isAssignmentCompletedOrApproved = false,
                message = "قفل التكليف يحتوي على معرّف تكليف مفقود أو غير صالح."
            )
        if (lockAssignmentId != assignmentId) {
            return DuplicateAssignmentVisitConflictException(
                assignmentId = assignmentId,
                owningVisitId = remoteLock.visitId,
                isAssignmentCompletedOrApproved = false,
                message = "معرّف التكليف في القفل لا يتطابق مع التكليف المطلوب."
            )
        }
        val lockAdmin = remoteLock.administrationId?.trim().orEmpty()
        val lockSup = remoteLock.supervisorId?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val lockSchool = remoteLock.schoolId?.trim().orEmpty()
        if (lockAdmin != expectedAdmin || lockSup != expectedSup || lockSchool != expectedSchool) {
            return DuplicateAssignmentVisitConflictException(
                assignmentId = assignmentId,
                owningVisitId = remoteLock.visitId,
                isAssignmentCompletedOrApproved = false,
                message = "بيانات الإدارة أو الموجه أو المدرسة في قفل التكليف غير متطابقة."
            )
        }

        val lockVisitId = remoteLock.visitId?.trim()?.takeIf { it.isNotEmpty() }
            ?: return DuplicateAssignmentVisitConflictException(
                assignmentId = assignmentId,
                owningVisitId = null,
                isAssignmentCompletedOrApproved = false,
                message = "قفل التكليف يحتوي على معرّف زيارة فارغ."
            )

        if (lockVisitId == currentVisitId) {
            return null
        }

        val lockActive = remoteLock.active ?: true
        if (lockActive) {
            return DuplicateAssignmentVisitConflictException(
                assignmentId = assignmentId,
                owningVisitId = lockVisitId,
                isAssignmentCompletedOrApproved = false,
                message = "هذا التكليف لديه بالفعل زيارة مسجلة على الخادم بانتظار المراجعة والاعتماد ($lockVisitId)، ولا يمكن تسجيل زيارة أخرى قبل صدور قرار رفض رسمي."
            )
        }

        val approval = try {
            gateway.getVisitApproval(lockVisitId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            throw RecoveryStepException("visit_approvals/$lockVisitId", ex)
        }
            ?: return DuplicateAssignmentVisitConflictException(
                assignmentId = assignmentId,
                owningVisitId = lockVisitId,
                isAssignmentCompletedOrApproved = false,
                message = "قفل التكليف غير نشط ولكن سجل قرار الاعتماد أو الرفض مفقود للزيارة السابقة ($lockVisitId)."
            )

        val approvalVisitId = approval.visitId?.trim()?.takeIf { it.isNotEmpty() } ?: approval.documentId
        val approvalAssignmentId = approval.assignmentId?.trim().orEmpty()
        val approvalPlanId = approval.planId?.trim().orEmpty()
        val approvalSchoolId = approval.schoolId?.trim().orEmpty()
        val approvalSupId = approval.supervisorId?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val approvalAdminId = approval.administrationId?.trim().orEmpty()
        val approvalDecision = approval.decision?.trim().orEmpty()
        val approvalRole = approval.approvedByRole?.trim().orEmpty()

        val isApprovedDecision = approvalDecision == VisitApprovalDecision.APPROVED
        val isOfficiallyRejected = approvalVisitId == lockVisitId &&
            approvalAssignmentId == assignmentId &&
            approvalPlanId == expectedPlan &&
            approvalSchoolId == expectedSchool &&
            approvalSupId == expectedSup &&
            approvalAdminId == expectedAdmin &&
            approvalDecision == VisitApprovalDecision.REJECTED &&
            approvalRole in setOf("GENERAL_ADMIN", "ADMINISTRATION_MANAGER")

        if (!isOfficiallyRejected) {
            return DuplicateAssignmentVisitConflictException(
                assignmentId = assignmentId,
                owningVisitId = lockVisitId,
                isAssignmentCompletedOrApproved = isApprovedDecision,
                message = if (isApprovedDecision) {
                    "تم اعتماد زيارة سابقة لهذا التكليف بالفعل، وأُغلق التكليف نهائيًا ولا يمكن تسجيل زيارة جديدة."
                } else {
                    "سجل الرفض للزيارة السابقة ($lockVisitId) غير مكتمل أو غير مطابق للشروط الرسمية المطلوبة."
                }
            )
        }

        return null
    }

    private suspend fun detectConflictingActiveLockOnRetry(
        visitId: String,
        payload: Map<String, Any>
    ): DuplicateAssignmentVisitConflictException? {
        val assignmentId = (payload["assignmentId"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return DuplicateAssignmentVisitConflictException("", null, false, "معرّف التكليف مفقود.")
        val expectedAdmin = (payload["administrationId"] as? String)?.trim().orEmpty()
        val expectedSup = (payload["employeeId"] as? String)?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val expectedSchool = (payload["schoolId"] as? String)?.trim().orEmpty()
        val expectedPlan = (payload["planId"] as? String)?.trim().orEmpty()

        val remoteLock = try {
            gateway.getAssignmentVisitLock(assignmentId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            throw RecoveryStepException("assignment_visit_locks/$assignmentId", ex)
        }
            ?: return DuplicateAssignmentVisitConflictException(
                assignmentId = assignmentId,
                owningVisitId = null,
                isAssignmentCompletedOrApproved = false,
                message = "تعذر التحقق من حالة قفل التكليف على الخادم."
            )

        return validateLockAndOfficialRejection(
            assignmentId = assignmentId,
            expectedAdmin = expectedAdmin,
            expectedSup = expectedSup,
            expectedSchool = expectedSchool,
            expectedPlan = expectedPlan,
            currentVisitId = visitId,
            remoteLock = remoteLock
        )
    }

    private suspend fun detectDuplicateAssignmentConflict(
        visitId: String,
        payload: Map<String, Any>,
        visitReadFailed: Boolean = false
    ): DuplicateAssignmentVisitConflictException? {
        val assignmentId = (payload["assignmentId"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return DuplicateAssignmentVisitConflictException("", null, false, "معرّف التكليف مفقود.")
        val expectedAdmin = (payload["administrationId"] as? String)?.trim().orEmpty()
        val expectedSup = (payload["employeeId"] as? String)?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val expectedSchool = (payload["schoolId"] as? String)?.trim().orEmpty()
        val expectedPlan = (payload["planId"] as? String)?.trim().orEmpty()

        val assignmentStatus = try {
            gateway.getAssignmentStatus(assignmentId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            throw RecoveryStepException("plan_assignments/$assignmentId", ex)
        }
        val remoteLock = try {
            gateway.getAssignmentVisitLock(assignmentId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            throw RecoveryStepException("assignment_visit_locks/$assignmentId", ex)
        }

        if (assignmentStatus == "COMPLETED") {
            if (visitReadFailed) {
                val lockOwner = remoteLock?.visitId?.trim()?.takeIf { it.isNotEmpty() }
                return if (lockOwner != null && lockOwner != visitId) {
                    DuplicateAssignmentVisitConflictException(
                        assignmentId = assignmentId,
                        owningVisitId = lockOwner,
                        isAssignmentCompletedOrApproved = true,
                        message = "تم اعتماد زيارة سابقة لهذا التكليف بالفعل، وأُغلق التكليف نهائيًا ولا يمكن تسجيل زيارة جديدة."
                    )
                } else {
                    null
                }
            }
            return DuplicateAssignmentVisitConflictException(
                assignmentId = assignmentId,
                owningVisitId = remoteLock?.visitId,
                isAssignmentCompletedOrApproved = true,
                message = "تم اعتماد زيارة سابقة لهذا التكليف بالفعل، وأُغلق التكليف نهائيًا ولا يمكن تسجيل زيارة جديدة."
            )
        }
        if (assignmentStatus == "EXEMPTED") {
            return DuplicateAssignmentVisitConflictException(
                assignmentId = assignmentId,
                owningVisitId = remoteLock?.visitId,
                isAssignmentCompletedOrApproved = false,
                message = "لا يمكن رفع زيارة لتكليف معفى."
            )
        }
        if (assignmentStatus != null && assignmentStatus !in com.example.domain.model.PlanAssignmentStatus.ALL) {
            return DuplicateAssignmentVisitConflictException(
                assignmentId = assignmentId,
                owningVisitId = remoteLock?.visitId,
                isAssignmentCompletedOrApproved = false,
                message = "حالة التكليف غير صالحة."
            )
        }

        if (remoteLock == null) {
            return null
        }

        return validateLockAndOfficialRejection(
            assignmentId = assignmentId,
            expectedAdmin = expectedAdmin,
            expectedSup = expectedSup,
            expectedSchool = expectedSchool,
            expectedPlan = expectedPlan,
            currentVisitId = visitId,
            remoteLock = remoteLock
        )
    }

    internal fun matchesExistingVisit(
        existing: RawVisitDocument,
        payload: Map<String, Any>
    ): Boolean {
        val payloadVisitId = (payload["visitId"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val payloadUid = (payload["uid"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val payloadEmployeeId = (payload["employeeId"] as? String)?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return false
        val payloadSupervisorName = (payload["supervisorName"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val payloadAdminId = (payload["administrationId"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val payloadSchoolId = (payload["schoolId"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val payloadSchoolName = (payload["schoolName"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val payloadPlanId = (payload["planId"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val payloadAssignmentId = (payload["assignmentId"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val payloadVisitDate = (payload["visitDate"] as? Number)?.toLong() ?: return false
        val payloadLatitude = (payload["latitude"] as? Number)?.toDouble() ?: return false
        val payloadLongitude = (payload["longitude"] as? Number)?.toDouble() ?: return false
        val payloadAccuracy = (payload["gpsAccuracyMeters"] as? Number)?.toFloat() ?: return false
        val payloadMapsUrl = (payload["googleMapsUrl"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val payloadNotes = payload["notes"] as? String ?: return false
        val payloadStatus = (payload["status"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val payloadIsExempted = payload["isExempted"] as? Boolean ?: return false
        val payloadCreatedAtMillis = when (val raw = payload["createdAt"]) {
            is Timestamp -> raw.toDate().time
            is Number -> raw.toLong()
            else -> null
        } ?: return false

        val existingVisitId = existing.visitId?.trim()?.takeIf { it.isNotEmpty() } ?: existing.documentId
        val existingLat = existing.latitude ?: return false
        val existingLng = existing.longitude ?: return false
        val existingAccuracy = existing.gpsAccuracyMeters ?: return false

        return existing.documentId == payloadVisitId &&
            existingVisitId == payloadVisitId &&
            existing.uid?.trim() == payloadUid &&
            existing.employeeId?.trim()?.lowercase(Locale.ROOT) == payloadEmployeeId &&
            existing.supervisorName?.trim() == payloadSupervisorName &&
            existing.administrationId?.trim() == payloadAdminId &&
            existing.schoolId?.trim() == payloadSchoolId &&
            existing.schoolName?.trim() == payloadSchoolName &&
            existing.planId?.trim() == payloadPlanId &&
            existing.assignmentId?.trim() == payloadAssignmentId &&
            existing.visitDate == payloadVisitDate &&
            kotlin.math.abs(existingLat - payloadLatitude) == 0.0 &&
            kotlin.math.abs(existingLng - payloadLongitude) == 0.0 &&
            kotlin.math.abs(existingAccuracy - payloadAccuracy) == 0.0f &&
            existing.googleMapsUrl?.trim() == payloadMapsUrl &&
            existing.notes == payloadNotes &&
            existing.status?.trim() == payloadStatus &&
            existing.isExempted == payloadIsExempted &&
            existing.createdAtMillis == payloadCreatedAtMillis
    }

    private fun mapRawToDomain(doc: RawVisitDocument): Visit? {
        val visitId = doc.visitId?.trim()?.takeIf { it.isNotEmpty() } ?: doc.documentId
        val uid = doc.uid?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val employeeId = doc.employeeId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val supervisorName = doc.supervisorName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val administrationId = doc.administrationId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val schoolId = doc.schoolId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val schoolName = doc.schoolName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val planId = doc.planId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val assignmentId = doc.assignmentId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val visitDate = doc.visitDate ?: return null
        val latitude = doc.latitude ?: return null
        val longitude = doc.longitude ?: return null
        val accuracy = doc.gpsAccuracyMeters ?: return null
        val mapsUrl = doc.googleMapsUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (latitude.isFinite() && longitude.isFinite() && latitude in -90.0..90.0 && longitude in -180.0..180.0) {
                VisitValidator.buildGoogleMapsUrl(latitude, longitude)
            } else {
                return null
            }
        val notes = doc.notes ?: ""
        val status = doc.status?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val isExempted = doc.isExempted ?: return null
        val createdAt = doc.createdAtMillis ?: return null

        return Visit(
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
            gpsAccuracyMeters = accuracy,
            googleMapsUrl = mapsUrl,
            notes = notes,
            status = status,
            isExempted = isExempted,
            createdAt = createdAt,
            syncStatus = VisitSyncStatus.SYNCED
        )
    }

    private fun mapRawApprovalToDomain(doc: RawVisitApprovalDocument): VisitApproval? {
        val visitId = doc.visitId?.trim()?.takeIf { it.isNotEmpty() } ?: doc.documentId
        val assignmentId = doc.assignmentId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val planId = doc.planId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val schoolId = doc.schoolId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val supervisorId = doc.supervisorId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val administrationId = doc.administrationId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val decision = doc.decision?.trim()?.takeIf {
            it == VisitApprovalDecision.APPROVED || it == VisitApprovalDecision.REJECTED
        } ?: return null
        val approvedBy = doc.approvedBy?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val approvedByUid = doc.approvedByUid?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val approvedByRole = doc.approvedByRole?.trim()?.takeIf {
            it == "GENERAL_ADMIN" || it == "ADMINISTRATION_MANAGER"
        } ?: return null
        val createdAt = doc.createdAtMillis ?: return null
        return VisitApproval(
            visitId = visitId,
            assignmentId = assignmentId,
            planId = planId,
            schoolId = schoolId,
            supervisorId = supervisorId,
            administrationId = administrationId,
            decision = decision,
            notes = doc.notes?.trim()?.takeIf { it.isNotEmpty() },
            approvedBy = approvedBy,
            approvedByUid = approvedByUid,
            approvedByRole = approvedByRole,
            createdAt = createdAt
        )
    }
}
