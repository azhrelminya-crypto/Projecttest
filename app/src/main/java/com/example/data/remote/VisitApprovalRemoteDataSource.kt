package com.example.data.remote

import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.VisitApproval
import com.example.domain.model.VisitApprovalDecision
import com.example.domain.model.VisitStatus
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.security.EmployeeIdAuthMapper
import com.example.security.PlanValidator
import com.example.security.UserProfileValidationResult
import com.example.security.UserProfileValidator
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.util.Locale

internal data class VisitDecisionCommitResult(
    val approval: VisitApproval,
    val completedAssignment: PlanAssignment? = null
)

internal interface VisitApprovalTransactionScope {
    fun getApproval(visitId: String): RawVisitApprovalDocument?
    fun getVisit(visitId: String): RawVisitDocument?
    fun getAssignment(assignmentId: String): RawPlanAssignmentDocument?
    fun getAssignmentLock(assignmentId: String): RawAssignmentVisitLockDocument?
    fun setApproval(visitId: String, data: Map<String, Any>)
    fun updateAssignment(assignmentId: String, data: Map<String, Any>)
    fun setAssignmentLock(assignmentId: String, data: Map<String, Any>)
}

internal interface VisitApprovalFirestoreGateway {
    suspend fun <T> runTransaction(block: (VisitApprovalTransactionScope) -> T): T
}

internal class FirebaseVisitApprovalFirestoreGateway(
    private val firestore: FirebaseFirestore
) : VisitApprovalFirestoreGateway {

    override suspend fun <T> runTransaction(block: (VisitApprovalTransactionScope) -> T): T {
        return firestore.runTransaction { tx ->
            val scope = object : VisitApprovalTransactionScope {
                override fun getApproval(visitId: String): RawVisitApprovalDocument? {
                    val doc = tx.get(firestore.collection("visit_approvals").document(visitId))
                    return if (doc.exists()) mapApprovalSnapshot(doc) else null
                }

                override fun getVisit(visitId: String): RawVisitDocument? {
                    val doc = tx.get(firestore.collection("visits").document(visitId))
                    return if (doc.exists()) mapVisitSnapshot(doc) else null
                }

                override fun getAssignment(assignmentId: String): RawPlanAssignmentDocument? {
                    val doc = tx.get(firestore.collection("plan_assignments").document(assignmentId))
                    return if (doc.exists()) mapSnapshotToRawPlanAssignment(doc) else null
                }

                override fun getAssignmentLock(assignmentId: String): RawAssignmentVisitLockDocument? {
                    val doc = tx.get(firestore.collection("assignment_visit_locks").document(assignmentId))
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

                override fun setApproval(visitId: String, data: Map<String, Any>) {
                    tx.set(firestore.collection("visit_approvals").document(visitId), data)
                }

                override fun updateAssignment(assignmentId: String, data: Map<String, Any>) {
                    tx.update(firestore.collection("plan_assignments").document(assignmentId), data)
                }

                override fun setAssignmentLock(assignmentId: String, data: Map<String, Any>) {
                    tx.set(firestore.collection("assignment_visit_locks").document(assignmentId), data)
                }
            }
            block(scope)
        }.await()
    }

    private fun mapVisitSnapshot(doc: DocumentSnapshot): RawVisitDocument {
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

    private fun mapApprovalSnapshot(doc: DocumentSnapshot): RawVisitApprovalDocument {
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

class VisitApprovalRemoteDataSource internal constructor(
    private val gateway: VisitApprovalFirestoreGateway,
    private val authSessionProvider: AuthSessionProvider? = null,
    private val userRemoteDataSource: UserDirectoryRemoteSource? = null
) {
    internal constructor(
        firestore: FirebaseFirestore,
        authSessionProvider: AuthSessionProvider? = null,
        userRemoteDataSource: UserDirectoryRemoteSource? = null
    ) : this(
        gateway = FirebaseVisitApprovalFirestoreGateway(firestore),
        authSessionProvider = authSessionProvider,
        userRemoteDataSource = userRemoteDataSource ?: UserRemoteDataSource(firestore)
    )

    private suspend fun verifyCallerFromServer(): User {
        val sessionProvider = authSessionProvider
            ?: throw SecurityException("لا يمكن التحقق من جلسة المصادقة على الخادم لاعتماد الزيارات.")
        val userRemote = userRemoteDataSource
            ?: throw SecurityException("مصدر التحقق من صلاحيات المستخدم غير متاح لاعتماد الزيارات.")

        val session = when (val snapshot = sessionProvider.getSessionSnapshot()) {
            is AuthSessionSnapshot.Authenticated -> snapshot.session
            is AuthSessionSnapshot.Blocked -> {
                val msg = when (snapshot.reason) {
                    AuthSessionReadBlockReason.PENDING_VERIFICATION ->
                        "جلسة المصادقة قيد التحقق السحابي؛ تعذر تسجيل القرار قبل التحقق."
                    AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS ->
                        "توجد عملية مصادقة قيد التنفيذ حاليًا؛ يرجى المحاولة بعد لحظات."
                    AuthSessionReadBlockReason.UNAUTHENTICATED ->
                        "يجب تسجيل الدخول بحساب إداري معتمد لاتخاذ قرار على الزيارات."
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

    suspend fun submitVisitDecisionAtomic(
        visitId: String,
        assignmentId: String,
        planId: String,
        schoolId: String,
        supervisorId: String,
        administrationId: String,
        decision: String,
        notes: String?
    ): Result<VisitApproval> {
        return submitVisitDecisionAtomicDetailed(
            visitId = visitId,
            assignmentId = assignmentId,
            planId = planId,
            schoolId = schoolId,
            supervisorId = supervisorId,
            administrationId = administrationId,
            decision = decision,
            notes = notes
        ).map { it.approval }
    }

    internal suspend fun submitVisitDecisionAtomicDetailed(
        visitId: String,
        assignmentId: String,
        planId: String,
        schoolId: String,
        supervisorId: String,
        administrationId: String,
        decision: String,
        notes: String?
    ): Result<VisitDecisionCommitResult> {
        return try {
            val caller = verifyCallerFromServer()
            val cleanVisitId = visitId.trim()
            val cleanAssignmentId = assignmentId.trim()
            val cleanPlanId = planId.trim()
            val cleanSchoolId = schoolId.trim()
            val cleanSupervisorId = supervisorId.trim().lowercase(Locale.ROOT)
            val cleanAdministrationId = administrationId.trim()
            val cleanDecision = decision.trim()
            val cleanNotes = notes?.trim()?.takeIf { it.isNotEmpty() }

            if (!PlanValidator.isValidId(cleanVisitId) ||
                !PlanValidator.isValidId(cleanAssignmentId) ||
                !PlanValidator.isValidId(cleanPlanId) ||
                !PlanValidator.isValidId(cleanSchoolId) ||
                !PlanValidator.isValidEducationalAdministrationId(cleanAdministrationId) ||
                !EmployeeIdAuthMapper.isValidNormalizedId(cleanSupervisorId)
            ) {
                throw IllegalArgumentException("معرّفات الزيارة أو التكليف أو الموجه أو الإدارة غير صالحة.")
            }

            if (cleanDecision != VisitApprovalDecision.APPROVED &&
                cleanDecision != VisitApprovalDecision.REJECTED
            ) {
                throw IllegalArgumentException("القرار الإداري يجب أن يكون APPROVED أو REJECTED فقط.")
            }

            if (cleanNotes != null && cleanNotes.length > 1000) {
                throw IllegalArgumentException("ملاحظات القرار الإداري يجب ألا تتجاوز 1000 حرف.")
            }

            when (caller.role) {
                UserRole.GENERAL_ADMIN -> Unit
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (caller.administrationId != cleanAdministrationId) {
                        throw SecurityException("مدير الإدارة لا يملك صلاحية اعتماد أو رفض زيارات إدارة تعليمية أخرى.")
                    }
                }
                UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> {
                    throw SecurityException("الموجه لا يملك صلاحية اعتماد أو رفض الزيارات.")
                }
            }

            val commitResult = gateway.runTransaction { tx ->
                // All reads first per Firestore transaction contract.
                val existingApproval = tx.getApproval(cleanVisitId)
                val visitDoc = tx.getVisit(cleanVisitId)
                val assignmentDoc = tx.getAssignment(cleanAssignmentId)
                val lockDoc = tx.getAssignmentLock(cleanAssignmentId)

                if (existingApproval != null) {
                    throw IllegalStateException("تم تسجيل قرار اعتماد أو رفض مسبق لهذه الزيارة ولا يمكن تكرار القرار.")
                }

                if (visitDoc == null) {
                    throw IllegalStateException("الزيارة غير موجودة على الخادم.")
                }

                if (visitDoc.status != VisitStatus.SUBMITTED) {
                    throw IllegalStateException("لا يمكن اعتماد أو رفض زيارة ليست في حالة مسلمة (SUBMITTED).")
                }

                val actualVisitAdmin = visitDoc.administrationId?.trim().orEmpty()
                if (caller.role == UserRole.ADMINISTRATION_MANAGER && actualVisitAdmin != caller.administrationId) {
                    throw SecurityException("مدير الإدارة لا يملك صلاحية اعتماد أو رفض زيارات إدارة تعليمية أخرى.")
                }

                val actualVisitSup = visitDoc.employeeId?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if (visitDoc.assignmentId?.trim() != cleanAssignmentId ||
                    actualVisitSup != cleanSupervisorId ||
                    actualVisitAdmin != cleanAdministrationId ||
                    visitDoc.schoolId?.trim() != cleanSchoolId ||
                    visitDoc.planId?.trim() != cleanPlanId
                ) {
                    throw IllegalStateException("بيانات الزيارة لا تتطابق مع التكليف أو الموجه أو المدرسة أو الإدارة أو الخطة.")
                }

                if (assignmentDoc == null) {
                    throw IllegalStateException("التكليف المرتبط بالزيارة غير موجود على الخادم.")
                }

                val assignmentStatus = assignmentDoc.status?.trim()
                if (assignmentStatus == PlanAssignmentStatus.COMPLETED ||
                    assignmentStatus == PlanAssignmentStatus.EXEMPTED
                ) {
                    throw IllegalStateException("تم إغلاق هذا التكليف مسبقًا ولا يمكن اتخاذ قرار جديد عليه.")
                }

                val actualAssignmentAdmin = assignmentDoc.administrationId?.trim().orEmpty()
                if (caller.role == UserRole.ADMINISTRATION_MANAGER && actualAssignmentAdmin != caller.administrationId) {
                    throw SecurityException("مدير الإدارة لا يملك صلاحية اعتماد أو رفض تكليفات إدارة تعليمية أخرى.")
                }

                val actualAssignmentSup = assignmentDoc.supervisorId?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if (actualAssignmentAdmin != cleanAdministrationId ||
                    actualAssignmentSup != cleanSupervisorId ||
                    assignmentDoc.schoolId?.trim() != cleanSchoolId ||
                    assignmentDoc.planId?.trim() != cleanPlanId
                ) {
                    throw IllegalStateException("بيانات التكليف على الخادم لا تتطابق مع الزيارة أو الموجه أو المدرسة أو الخطة.")
                }

                val actualAssignmentVersion = PlanFirestoreSupport.coerceStrictInt(assignmentDoc.versionRaw)
                    ?.takeIf { it >= 1 }
                    ?: throw IllegalStateException("رقم إصدار التكليف على الخادم غير صالح أو مفقود.")

                if (cleanDecision == VisitApprovalDecision.REJECTED) {
                    if (lockDoc != null) {
                        val lockSup = lockDoc.supervisorId?.trim()?.lowercase(Locale.ROOT).orEmpty()
                        val matchesActiveLock = lockDoc.assignmentId == cleanAssignmentId &&
                            lockDoc.administrationId == cleanAdministrationId &&
                            lockSup == cleanSupervisorId &&
                            lockDoc.schoolId == cleanSchoolId &&
                            lockDoc.visitId == cleanVisitId &&
                            lockDoc.active == true
                        if (!matchesActiveLock) {
                            throw IllegalStateException("قفل التكليف لا يطابق الزيارة النشطة الحالية.")
                        }
                    }
                } else if (lockDoc != null &&
                    lockDoc.active == true &&
                    lockDoc.visitId != cleanVisitId
                ) {
                    throw IllegalStateException("قفل التكليف مرتبط بزيارة نشطة أخرى ولا يمكن اعتماد هذه الزيارة.")
                }

                val approvalData = linkedMapOf<String, Any>(
                    "visitId" to cleanVisitId,
                    "assignmentId" to cleanAssignmentId,
                    "planId" to cleanPlanId,
                    "schoolId" to cleanSchoolId,
                    "supervisorId" to cleanSupervisorId,
                    "administrationId" to cleanAdministrationId,
                    "decision" to cleanDecision,
                    "approvedBy" to caller.employeeId,
                    "approvedByUid" to caller.uid,
                    "approvedByRole" to caller.role.name,
                    "createdAt" to FieldValue.serverTimestamp()
                )
                if (cleanNotes != null) {
                    approvalData["notes"] = cleanNotes
                }

                tx.setApproval(cleanVisitId, approvalData)

                val nowMillis = System.currentTimeMillis()
                var updatedAssignment: PlanAssignment? = null
                if (cleanDecision == VisitApprovalDecision.APPROVED) {
                    val nextVersion = actualAssignmentVersion + 1
                    tx.updateAssignment(
                        cleanAssignmentId,
                        linkedMapOf(
                            "status" to PlanAssignmentStatus.COMPLETED,
                            "completedVisitId" to cleanVisitId,
                            "version" to nextVersion,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    val targetDate = PlanFirestoreSupport.coerceStrictLong(assignmentDoc.targetDateRaw)
                    if (targetDate != null && targetDate > 0L) {
                        updatedAssignment = PlanAssignment(
                            assignmentId = cleanAssignmentId,
                            planId = cleanPlanId,
                            administrationId = cleanAdministrationId,
                            supervisorId = cleanSupervisorId,
                            schoolId = cleanSchoolId,
                            targetDate = targetDate,
                            status = PlanAssignmentStatus.COMPLETED,
                            version = nextVersion,
                            completedVisitId = cleanVisitId,
                            updatedAt = nowMillis
                        )
                    }
                } else {
                    tx.setAssignmentLock(
                        cleanAssignmentId,
                        linkedMapOf(
                            "assignmentId" to cleanAssignmentId,
                            "visitId" to cleanVisitId,
                            "administrationId" to cleanAdministrationId,
                            "supervisorId" to cleanSupervisorId,
                            "schoolId" to cleanSchoolId,
                            "active" to false,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }

                VisitDecisionCommitResult(
                    approval = VisitApproval(
                        visitId = cleanVisitId,
                        assignmentId = cleanAssignmentId,
                        planId = cleanPlanId,
                        schoolId = cleanSchoolId,
                        supervisorId = cleanSupervisorId,
                        administrationId = cleanAdministrationId,
                        decision = cleanDecision,
                        notes = cleanNotes,
                        approvedBy = caller.employeeId,
                        approvedByUid = caller.uid,
                        approvedByRole = caller.role.name,
                        createdAt = nowMillis
                    ),
                    completedAssignment = updatedAssignment
                )
            }
            Result.success(commitResult)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "visit_approvals/$visitId")
            Result.failure(e)
        }
    }
}
