package com.example.security

import com.example.domain.model.OrgConstants
import com.example.domain.model.User
import com.example.domain.model.UserRole

object ExceptionRequestStatus {
    const val PENDING = "PENDING"
    const val APPROVED = "APPROVED"
    const val REJECTED = "REJECTED"
}

data class ExceptionRequestSubmission(
    val exceptionId: String,
    val supervisorId: String,
    val administrationId: String,
    val schoolId: String,
    val reason: String,
    val status: String = ExceptionRequestStatus.PENDING,
    val planId: String? = null,
    val assignmentId: String? = null,
    val approvedBy: String? = null
)

enum class ExceptionRequestValidationError {
    UNAUTHORIZED_ROLE,
    IMPERSONATION_NOT_ALLOWED,
    INVALID_EXCEPTION_ID,
    INVALID_ADMINISTRATION_ID,
    INVALID_SCHOOL_ID,
    INVALID_PLAN_OR_ASSIGNMENT,
    INVALID_REASON,
    INVALID_STATUS,
    INELIGIBLE_STATUS,
    SELF_APPROVAL_NOT_ALLOWED
}

sealed interface ExceptionRequestValidationResult {
    data object Valid : ExceptionRequestValidationResult
    data class Invalid(
        val errors: List<ExceptionRequestValidationError>,
        val message: String
    ) : ExceptionRequestValidationResult
}

object ExceptionRequestValidator {
    private val TERMINAL_PLAN_STATUSES = setOf("COMPLETED", "CANCELLED")
    private val TERMINAL_ASSIGNMENT_STATUSES = setOf("COMPLETED", "EXEMPTED")

    fun validateForCreation(
        request: ExceptionRequestSubmission,
        caller: User,
        targetSchoolType: String?,
        targetSchoolAdministrationId: String?,
        targetSchoolIsActive: Boolean?,
        planStatus: String? = null,
        assignmentStatus: String? = null
    ): ExceptionRequestValidationResult {
        val errors = mutableListOf<ExceptionRequestValidationError>()

        if (caller.role != UserRole.SUPERVISOR && caller.role != UserRole.GENERAL_SUPERVISOR) {
            return invalid(
                ExceptionRequestValidationError.UNAUTHORIZED_ROLE,
                "تقديم طلبات الاستثناء متاح للموجهين فقط (SUPERVISOR أو GENERAL_SUPERVISOR)."
            )
        }
        if (!PlanValidator.isValidId(request.exceptionId)) {
            errors += ExceptionRequestValidationError.INVALID_EXCEPTION_ID
        }
        if (request.supervisorId.trim().lowercase() != caller.employeeId.trim().lowercase()) {
            errors += ExceptionRequestValidationError.IMPERSONATION_NOT_ALLOWED
        }
        if (request.status != ExceptionRequestStatus.PENDING) {
            errors += ExceptionRequestValidationError.INVALID_STATUS
        }
        if (request.approvedBy != null) {
            errors += ExceptionRequestValidationError.SELF_APPROVAL_NOT_ALLOWED
        }
        val trimmedReason = request.reason.trim()
        if (trimmedReason.length !in 3..500) {
            errors += ExceptionRequestValidationError.INVALID_REASON
        }
        if (!PlanValidator.isValidEducationalAdministrationId(request.administrationId)) {
            errors += ExceptionRequestValidationError.INVALID_ADMINISTRATION_ID
        }
        if (!PlanValidator.isValidId(request.schoolId)) {
            errors += ExceptionRequestValidationError.INVALID_SCHOOL_ID
        }
        if (targetSchoolIsActive != true ||
            targetSchoolAdministrationId != request.administrationId
        ) {
            errors += ExceptionRequestValidationError.INVALID_SCHOOL_ID
        }

        if (caller.role == UserRole.SUPERVISOR) {
            if (request.administrationId != caller.administrationId) {
                errors += ExceptionRequestValidationError.INVALID_ADMINISTRATION_ID
            }
        } else {
            // GENERAL_SUPERVISOR rules: active INSTITUTE only, real educational admin, linked plan & assignment
            if (caller.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID) {
                errors += ExceptionRequestValidationError.UNAUTHORIZED_ROLE
            }
            if (targetSchoolType != OrgConstants.INSTITUTE_TYPE) {
                errors += ExceptionRequestValidationError.INVALID_SCHOOL_ID
            }
            if (!PlanValidator.isValidId(request.planId) || !PlanValidator.isValidId(request.assignmentId)) {
                errors += ExceptionRequestValidationError.INVALID_PLAN_OR_ASSIGNMENT
            }
            if (planStatus != null && planStatus in TERMINAL_PLAN_STATUSES) {
                errors += ExceptionRequestValidationError.INELIGIBLE_STATUS
            }
            if (assignmentStatus != null && assignmentStatus in TERMINAL_ASSIGNMENT_STATUSES) {
                errors += ExceptionRequestValidationError.INELIGIBLE_STATUS
            }
        }

        return if (errors.isEmpty()) {
            ExceptionRequestValidationResult.Valid
        } else {
            val first = errors.first()
            invalid(first, defaultMessage(first))
        }
    }

    private fun invalid(
        error: ExceptionRequestValidationError,
        message: String
    ): ExceptionRequestValidationResult.Invalid {
        return ExceptionRequestValidationResult.Invalid(listOf(error), message)
    }

    private fun defaultMessage(error: ExceptionRequestValidationError): String = when (error) {
        ExceptionRequestValidationError.UNAUTHORIZED_ROLE ->
            "المستخدم الحالي لا يملك صلاحية تقديم طلب استثناء."
        ExceptionRequestValidationError.IMPERSONATION_NOT_ALLOWED ->
            "لا يمكن تقديم طلب استثناء باسم موجه آخر."
        ExceptionRequestValidationError.INVALID_EXCEPTION_ID ->
            "معرّف طلب الاستثناء غير صالح."
        ExceptionRequestValidationError.INVALID_ADMINISTRATION_ID ->
            "معرّف الإدارة التعليمية الأصلية غير صالح أو غير متطابق."
        ExceptionRequestValidationError.INVALID_SCHOOL_ID ->
            "المعهد/المدرسة المحددة غير صالحة أو غير نشطة أو لا تتبع الإدارة الأصلية."
        ExceptionRequestValidationError.INVALID_PLAN_OR_ASSIGNMENT ->
            "يجب ربط طلب الاستثناء للموجه العام بخطة شهرية وتكليف صالحين."
        ExceptionRequestValidationError.INVALID_REASON ->
            "سبب طلب الاستثناء يجب أن يكون بين 3 و500 حرف بعد إزالة المسافات."
        ExceptionRequestValidationError.INVALID_STATUS ->
            "يجب إنشاء طلب الاستثناء بحالة PENDING فقط."
        ExceptionRequestValidationError.INELIGIBLE_STATUS ->
            "لا يمكن تقديم طلب استثناء لخطة مكتملة/ملغاة أو تكليف مكتمل/معفى."
        ExceptionRequestValidationError.SELF_APPROVAL_NOT_ALLOWED ->
            "لا يُسمح للموجه باعتماد أو رفض طلب الاستثناء بنفسه."
    }
}
