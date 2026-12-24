package com.example.data.remote

import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.security.ExceptionRequestStatus
import com.example.security.ExceptionRequestSubmission
import com.example.security.ExceptionRequestValidationResult
import com.example.security.ExceptionRequestValidator
import com.example.security.PlanValidator
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException

/**
 * Remote gateway for submitting supervisor exception requests (`exception_requests`).
 * All validation and document creation execute atomically inside a single Firestore transaction
 * to eliminate TOCTOU races between checking eligibility and persisting the request.
 * Approval and rejection are restricted exclusively to GENERAL_ADMIN and matching
 * ADMINISTRATION_MANAGER accounts via Firestore Security Rules.
 */
class ExceptionRequestRemoteDataSource internal constructor(
    private val gateway: PlanFirestoreGateway,
    private val authSessionProvider: AuthSessionProvider
) {
    constructor(
        firestore: FirebaseFirestore,
        authSessionProvider: AuthSessionProvider
    ) : this(
        gateway = FirebasePlanFirestoreGateway(firestore),
        authSessionProvider = authSessionProvider
    )

    suspend fun submitExceptionRequest(
        submission: ExceptionRequestSubmission
    ): Result<Unit> {
        var callerEmployeeId: String? = null
        var linkedAssignmentId: String? = null
        return try {
            val caller = PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            callerEmployeeId = caller.employeeId
            if (caller.role != UserRole.SUPERVISOR && caller.role != UserRole.GENERAL_SUPERVISOR) {
                throw PlanRemotePermissionException(
                    "تقديم طلبات الاستثناء متاح للموجهين فقط (SUPERVISOR أو GENERAL_SUPERVISOR)."
                )
            }
            val exceptionId = submission.exceptionId.trim()
            if (!PlanValidator.isValidId(exceptionId)) {
                throw PlanRemoteValidationException("معرّف طلب الاستثناء غير صالح.")
            }

            gateway.runTransaction { tx ->
                PlanFirestoreSupport.validateActiveAdministrationInTransaction(tx, submission.administrationId)
                val school = tx.getSchool(submission.schoolId)
                if (!school.exists || school.schoolId != submission.schoolId) {
                    throw PlanRemoteValidationException("المعهد/المدرسة المحددة غير موجودة على الخادم.")
                }

                var planStatus: String? = null
                var assignmentStatus: String? = null
                var resolvedAssignmentId: String? = null
                var resolvedPlanId: String? = null

                if (caller.role == UserRole.GENERAL_SUPERVISOR) {
                    val assignmentId = submission.assignmentId?.trim()
                    val planId = submission.planId?.trim()
                    if (!PlanValidator.isValidId(planId) || !PlanValidator.isValidId(assignmentId)) {
                        throw PlanRemoteValidationException(
                            "يجب ربط طلب الاستثناء للموجه العام بخطة شهرية وتكليف صالحين."
                        )
                    }
                    resolvedAssignmentId = assignmentId
                    resolvedPlanId = planId
                    linkedAssignmentId = assignmentId
                    val asg = tx.getPlanAssignment(assignmentId!!)
                        ?.let(PlanFirestoreSupport::mapDocumentToPlanAssignment)
                        ?: throw PlanRemoteValidationException("التكليف المرتبط بطلب الاستثناء غير موجود.")
                    if (asg.supervisorId != caller.employeeId ||
                        asg.administrationId != submission.administrationId ||
                        asg.schoolId != submission.schoolId ||
                        asg.planId != planId
                    ) {
                        throw PlanRemotePermissionException(
                            "بيانات طلب الاستثناء لا تطابق التكليف أو المعهد أو الإدارة الأصلية للموجه العام."
                        )
                    }
                    val plan = tx.getMonthlyPlan(planId!!)
                        ?.let(PlanFirestoreSupport::mapDocumentToMonthlyPlan)
                        ?: throw PlanRemoteValidationException("الخطة الشهرية المرتبطة بطلب الاستثناء غير موجودة.")
                    if (plan.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID ||
                        plan.supervisorId != caller.employeeId
                    ) {
                        throw PlanRemotePermissionException(
                            "الخطة المرتبطة بطلب الاستثناء لا تخص هذا الموجه العام."
                        )
                    }
                    if (plan.status == MonthlyPlanStatus.COMPLETED || plan.status == MonthlyPlanStatus.CANCELLED) {
                        throw PlanRemoteValidationException(
                            "لا يمكن تقديم طلب استثناء لخطة شهرية مكتملة أو ملغاة."
                        )
                    }
                    if (asg.status == PlanAssignmentStatus.COMPLETED || asg.status == PlanAssignmentStatus.EXEMPTED) {
                        throw PlanRemoteValidationException(
                            "لا يمكن تقديم طلب استثناء لتكليف مكتمل أو معفى مسبقًا."
                        )
                    }
                    planStatus = plan.status
                    assignmentStatus = asg.status
                }

                val validation = ExceptionRequestValidator.validateForCreation(
                    request = submission.copy(exceptionId = exceptionId),
                    caller = caller,
                    targetSchoolType = school.type,
                    targetSchoolAdministrationId = school.administrationId,
                    targetSchoolIsActive = school.isActive,
                    planStatus = planStatus,
                    assignmentStatus = assignmentStatus
                )
                if (validation is ExceptionRequestValidationResult.Invalid) {
                    throw PlanRemoteValidationException(validation.message)
                }

                val cleanAdminId = submission.administrationId.trim()
                val cleanSchoolId = submission.schoolId.trim()
                val payload = linkedMapOf<String, Any>(
                    "exceptionId" to exceptionId,
                    "supervisorId" to caller.employeeId,
                    "administrationId" to cleanAdminId,
                    "schoolId" to cleanSchoolId,
                    "reason" to submission.reason.trim(),
                    "status" to ExceptionRequestStatus.PENDING,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (caller.role == UserRole.GENERAL_SUPERVISOR) {
                    payload["planId"] = resolvedPlanId!!
                    payload["assignmentId"] = resolvedAssignmentId!!
                    tx.setExceptionRequest(exceptionId, payload)
                    tx.setExceptionRequestLock(
                        assignmentId = resolvedAssignmentId,
                        data = PlanFirestoreSupport.buildExceptionRequestLockClaimPayload(
                            assignmentId = resolvedAssignmentId,
                            exceptionId = exceptionId,
                            supervisorId = caller.employeeId,
                            administrationId = cleanAdminId,
                            schoolId = cleanSchoolId,
                            planId = resolvedPlanId
                        )
                    )
                } else {
                    tx.setExceptionRequest(exceptionId, payload)
                }
            }

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(
                e,
                OperationType.CREATE,
                "$COLLECTION_EXCEPTION_REQUESTS/${submission.exceptionId}"
            )
            val assignmentId = linkedAssignmentId
            val empId = callerEmployeeId
            val firestoreCode = (e as? FirebaseFirestoreException)?.code
            if (assignmentId != null && empId != null && (
                    firestoreCode == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                        firestoreCode == FirebaseFirestoreException.Code.ABORTED ||
                        firestoreCode == FirebaseFirestoreException.Code.ALREADY_EXISTS
                    )
            ) {
                val activeExisting = runCatching {
                    gateway.listExceptionRequestStatusesForAssignment(
                        administrationId = submission.administrationId.trim(),
                        assignmentId = assignmentId,
                        supervisorId = empId
                    )
                }.getOrNull().orEmpty().firstOrNull {
                    it.status == ExceptionRequestStatus.PENDING || it.status == ExceptionRequestStatus.APPROVED
                }
                if (activeExisting != null) {
                    return Result.failure(
                        PlanRemoteConflictException(
                            "يوجد طلب استثناء نشط (قيد المراجعة أو معتمد) بالفعل لهذا التكليف؛ لا يمكن إرسال طلب مكرر.",
                            e
                        )
                    )
                }
            }
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "طلب الاستثناء"))
        }
    }

    companion object {
        const val COLLECTION_EXCEPTION_REQUESTS = "exception_requests"
    }
}
