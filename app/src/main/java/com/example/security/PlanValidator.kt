package com.example.security

import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.PlanHistory
import com.example.domain.model.User
import com.example.domain.model.UserRole

enum class PlanValidationError {
    INCOMPLETE_LEGACY_RECORD,
    INVALID_PLAN_ID,
    INVALID_MONTH,
    INVALID_YEAR,
    INVALID_ADMINISTRATION_ID,
    INVALID_SUPERVISOR_ID,
    INVALID_PLAN_STATUS,
    INVALID_CREATION_STATUS,
    INVALID_STATUS_TRANSITION,
    INVALID_VERSION,
    INVALID_ADMIN_NOTES,
    INVALID_CREATED_BY,
    INVALID_CREATED_AT,
    INVALID_UPDATED_AT,
    INVALID_ASSIGNMENT_ID,
    INVALID_SCHOOL_ID,
    INVALID_TARGET_DATE,
    INVALID_ASSIGNMENT_STATUS,
    COMPLETED_ASSIGNMENT_IMMUTABLE,
    DIRECT_COMPLETION_NOT_ALLOWED,
    INVALID_COMPLETED_VISIT_ID,
    INVALID_HISTORY_ID,
    INVALID_ACTION,
    INVALID_PERFORMED_BY,
    INVALID_DETAILS
}

sealed interface PlanValidationResult {
    data object Valid : PlanValidationResult
    data class Invalid(
        val errors: List<PlanValidationError>,
        val message: String
    ) : PlanValidationResult
}

object PlanValidator {
    private val VALID_ID_REGEX = Regex("^[a-zA-Z0-9_-]{2,64}$")

    val ALLOWED_CREATION_STATUSES: Set<String> = setOf(
        MonthlyPlanStatus.DRAFT,
        MonthlyPlanStatus.PENDING_APPROVAL,
        MonthlyPlanStatus.APPROVED
    )

    private val PLAN_TRANSITIONS: Map<String, Set<String>> = mapOf(
        MonthlyPlanStatus.DRAFT to setOf(
            MonthlyPlanStatus.DRAFT,
            MonthlyPlanStatus.PENDING_APPROVAL,
            MonthlyPlanStatus.APPROVED,
            MonthlyPlanStatus.CANCELLED
        ),
        MonthlyPlanStatus.PENDING_APPROVAL to setOf(
            MonthlyPlanStatus.PENDING_APPROVAL,
            MonthlyPlanStatus.APPROVED,
            MonthlyPlanStatus.DRAFT,
            MonthlyPlanStatus.CANCELLED
        ),
        MonthlyPlanStatus.APPROVED to setOf(
            MonthlyPlanStatus.APPROVED,
            MonthlyPlanStatus.IN_PROGRESS,
            MonthlyPlanStatus.COMPLETED,
            MonthlyPlanStatus.OVERDUE,
            MonthlyPlanStatus.CANCELLED
        ),
        MonthlyPlanStatus.IN_PROGRESS to setOf(
            MonthlyPlanStatus.IN_PROGRESS,
            MonthlyPlanStatus.COMPLETED,
            MonthlyPlanStatus.OVERDUE,
            MonthlyPlanStatus.CANCELLED
        ),
        MonthlyPlanStatus.OVERDUE to setOf(
            MonthlyPlanStatus.OVERDUE,
            MonthlyPlanStatus.IN_PROGRESS,
            MonthlyPlanStatus.COMPLETED,
            MonthlyPlanStatus.CANCELLED
        ),
        MonthlyPlanStatus.COMPLETED to emptySet(),
        MonthlyPlanStatus.CANCELLED to emptySet()
    )

    private val EDITABLE_ASSIGNMENT_STATUSES: Set<String> = setOf(
        PlanAssignmentStatus.UPCOMING,
        PlanAssignmentStatus.DUE_TODAY,
        PlanAssignmentStatus.OVERDUE,
        PlanAssignmentStatus.EXEMPTED
    )

    val ZONE_SUPERVISOR_ALLOWED_STATUSES: Set<String> = setOf(
        MonthlyPlanStatus.DRAFT,
        MonthlyPlanStatus.PENDING_APPROVAL
    )

    fun isValidId(id: String?): Boolean {
        return !id.isNullOrBlank() && VALID_ID_REGEX.matches(id)
    }

    private val PLAN_SCHOOL_LOCK_ID_REGEX = Regex("^pslock:[a-zA-Z0-9_-]{2,64}:[a-zA-Z0-9_-]{2,64}$")

    /**
     * يتحقق من صيغة المعرّف المركب لأقفال تفرد المعهد داخل الخطة (`pslock:<planId>:<schoolId>`)
     * وهو منفصل عن `isValidId` لأن الفاصل `:` مقبول في Firestore لكنه ممنوع في معرّفات الكيانات الأساسية.
     */
    fun isValidPlanSchoolLockId(id: String?): Boolean {
        return !id.isNullOrBlank() && PLAN_SCHOOL_LOCK_ID_REGEX.matches(id)
    }

    fun isValidNonAllAdministrationId(administrationId: String?): Boolean {
        return !administrationId.isNullOrBlank() &&
            administrationId != "ALL" &&
            VALID_ID_REGEX.matches(administrationId)
    }

    fun isValidEducationalAdministrationId(administrationId: String?): Boolean {
        return isValidNonAllAdministrationId(administrationId) &&
            administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID
    }

    fun isValidPlanStatusTransition(currentStatus: String, targetStatus: String): Boolean {
        val allowed = PLAN_TRANSITIONS[currentStatus] ?: return false
        return targetStatus in allowed
    }

    fun canSupervisorBeAssignedToPlan(
        user: User,
        targetAdministrationId: String
    ): Boolean = canSupervisorBeAssignedToPlan(
        role = user.role,
        supervisorAdministrationId = user.administrationId,
        isActive = user.isActive,
        isApproved = user.isApproved,
        targetAdministrationId = targetAdministrationId
    )

    fun canSupervisorBeAssignedToPlan(
        role: UserRole,
        supervisorAdministrationId: String,
        isActive: Boolean,
        isApproved: Boolean,
        targetAdministrationId: String
    ): Boolean {
        if (!isActive || !isApproved) return false
        return if (targetAdministrationId == OrgConstants.MINYA_AZHARI_ZONE_ID) {
            role == UserRole.GENERAL_SUPERVISOR &&
                supervisorAdministrationId == OrgConstants.MINYA_AZHARI_ZONE_ID
        } else {
            role == UserRole.SUPERVISOR &&
                supervisorAdministrationId == targetAdministrationId &&
                isValidEducationalAdministrationId(targetAdministrationId)
        }
    }

    fun validateZoneSelfPlanForCreation(plan: MonthlyPlan, caller: User): PlanValidationResult {
        val base = validatePlanForCreation(plan, caller.employeeId)
        if (base is PlanValidationResult.Invalid) return base
        val errors = mutableListOf<PlanValidationError>()
        if (caller.role != UserRole.GENERAL_SUPERVISOR ||
            caller.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID
        ) {
            errors += PlanValidationError.INVALID_ADMINISTRATION_ID
        }
        if (plan.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID) {
            errors += PlanValidationError.INVALID_ADMINISTRATION_ID
        }
        if (plan.supervisorId != caller.employeeId) {
            errors += PlanValidationError.INVALID_SUPERVISOR_ID
        }
        if (plan.status !in ZONE_SUPERVISOR_ALLOWED_STATUSES) {
            errors += PlanValidationError.INVALID_CREATION_STATUS
        }
        if (plan.adminNotes != null) {
            errors += PlanValidationError.INVALID_ADMIN_NOTES
        }
        return toResult(errors.distinct())
    }

    fun validateZoneSelfPlanForUpdate(
        plan: MonthlyPlan,
        existing: MonthlyPlan,
        caller: User
    ): PlanValidationResult {
        val base = validatePlanForUpdate(plan, existing.status)
        if (base is PlanValidationResult.Invalid) return base
        val errors = mutableListOf<PlanValidationError>()
        if (caller.role != UserRole.GENERAL_SUPERVISOR ||
            caller.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID
        ) {
            errors += PlanValidationError.INVALID_ADMINISTRATION_ID
        }
        if (existing.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID ||
            plan.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID
        ) {
            errors += PlanValidationError.INVALID_ADMINISTRATION_ID
        }
        if (existing.supervisorId != caller.employeeId || plan.supervisorId != caller.employeeId) {
            errors += PlanValidationError.INVALID_SUPERVISOR_ID
        }
        if (existing.status !in ZONE_SUPERVISOR_ALLOWED_STATUSES ||
            plan.status !in ZONE_SUPERVISOR_ALLOWED_STATUSES
        ) {
            errors += PlanValidationError.INVALID_STATUS_TRANSITION
        }
        if (plan.adminNotes != existing.adminNotes) {
            errors += PlanValidationError.INVALID_ADMIN_NOTES
        }
        return toResult(errors.distinct())
    }

    fun validatePlanForCreation(plan: MonthlyPlan, expectedCreatorEmployeeId: String): PlanValidationResult {
        if (!plan.hasCompleteFirestoreFields) {
            return PlanValidationResult.Invalid(
                errors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD),
                message = "لا يمكن رفع خطة شهرية قديمة تفتقد الحقول الإلزامية إلى السحابة."
            )
        }
        val errors = collectCommonPlanErrors(plan)
        if (plan.version != 1) {
            errors += PlanValidationError.INVALID_VERSION
        }
        if (plan.status !in ALLOWED_CREATION_STATUSES) {
            errors += PlanValidationError.INVALID_CREATION_STATUS
        }
        if (plan.createdBy != expectedCreatorEmployeeId) {
            errors += PlanValidationError.INVALID_CREATED_BY
        }
        return toResult(errors.distinct())
    }

    fun validatePlanForUpdate(
        plan: MonthlyPlan,
        currentServerStatus: String? = null
    ): PlanValidationResult {
        if (!plan.hasCompleteFirestoreFields) {
            return PlanValidationResult.Invalid(
                errors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD),
                message = "لا يمكن تحديث أو رفع خطة شهرية قديمة تفتقد الحقول الإلزامية."
            )
        }
        val errors = collectCommonPlanErrors(plan)
        if (plan.version < 1) {
            errors += PlanValidationError.INVALID_VERSION
        }
        if (currentServerStatus != null && !isValidPlanStatusTransition(currentServerStatus, plan.status)) {
            errors += PlanValidationError.INVALID_STATUS_TRANSITION
        }
        return toResult(errors.distinct())
    }

    fun validateAssignmentForCreation(assignment: PlanAssignment): PlanValidationResult {
        if (!assignment.hasCompleteFirestoreFields) {
            return PlanValidationResult.Invalid(
                errors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD),
                message = "لا يمكن رفع تكليف قديم يفتقد الحقول الإلزامية إلى السحابة."
            )
        }
        val errors = collectCommonAssignmentErrors(assignment)
        if (assignment.version != 1) {
            errors += PlanValidationError.INVALID_VERSION
        }
        if (assignment.status == PlanAssignmentStatus.COMPLETED) {
            errors += PlanValidationError.DIRECT_COMPLETION_NOT_ALLOWED
        }
        if (assignment.completedVisitId != null) {
            errors += PlanValidationError.INVALID_COMPLETED_VISIT_ID
        }
        return toResult(errors.distinct())
    }

    fun validateAssignmentForUpdate(
        assignment: PlanAssignment,
        currentServerStatus: String? = null
    ): PlanValidationResult {
        if (!assignment.hasCompleteFirestoreFields) {
            return PlanValidationResult.Invalid(
                errors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD),
                message = "لا يمكن تحديث أو رفع تكليف قديم يفتقد الحقول الإلزامية."
            )
        }
        val errors = collectCommonAssignmentErrors(assignment)
        if ((assignment.version ?: 0) < 1) {
            errors += PlanValidationError.INVALID_VERSION
        }
        if (currentServerStatus == PlanAssignmentStatus.COMPLETED) {
            errors += PlanValidationError.COMPLETED_ASSIGNMENT_IMMUTABLE
        }
        if (assignment.status == PlanAssignmentStatus.COMPLETED || assignment.status !in EDITABLE_ASSIGNMENT_STATUSES) {
            if (assignment.status == PlanAssignmentStatus.COMPLETED) {
                errors += PlanValidationError.DIRECT_COMPLETION_NOT_ALLOWED
            } else {
                errors += PlanValidationError.INVALID_ASSIGNMENT_STATUS
            }
        }
        if (assignment.completedVisitId != null) {
            errors += PlanValidationError.INVALID_COMPLETED_VISIT_ID
        }
        return toResult(errors.distinct())
    }

    fun validatePlanHistoryForCreation(
        history: PlanHistory,
        expectedPerformerEmployeeId: String
    ): PlanValidationResult {
        val errors = mutableListOf<PlanValidationError>()
        if (!isValidId(history.historyId)) {
            errors += PlanValidationError.INVALID_HISTORY_ID
        }
        if (!isValidId(history.planId)) {
            errors += PlanValidationError.INVALID_PLAN_ID
        }
        if (!isValidNonAllAdministrationId(history.administrationId)) {
            errors += PlanValidationError.INVALID_ADMINISTRATION_ID
        }
        val trimmedAction = history.action.trim()
        if (trimmedAction.length !in 2..80) {
            errors += PlanValidationError.INVALID_ACTION
        }
        if (!EmployeeIdAuthMapper.isValidNormalizedId(history.performedBy) ||
            history.performedBy != expectedPerformerEmployeeId
        ) {
            errors += PlanValidationError.INVALID_PERFORMED_BY
        }
        if (history.details.length > 1000) {
            errors += PlanValidationError.INVALID_DETAILS
        }
        if (history.createdAt <= 0L) {
            errors += PlanValidationError.INVALID_CREATED_AT
        }
        return toResult(errors.distinct())
    }

    private fun collectCommonPlanErrors(plan: MonthlyPlan): MutableList<PlanValidationError> {
        val errors = mutableListOf<PlanValidationError>()
        if (!isValidId(plan.planId)) {
            errors += PlanValidationError.INVALID_PLAN_ID
        }
        if (!PlanDateUtils.isValidMonth(plan.month)) {
            errors += PlanValidationError.INVALID_MONTH
        }
        if (!PlanDateUtils.isValidYear(plan.year)) {
            errors += PlanValidationError.INVALID_YEAR
        }
        if (!isValidNonAllAdministrationId(plan.administrationId)) {
            errors += PlanValidationError.INVALID_ADMINISTRATION_ID
        }
        if (!EmployeeIdAuthMapper.isValidNormalizedId(plan.supervisorId)) {
            errors += PlanValidationError.INVALID_SUPERVISOR_ID
        }
        if (plan.status !in MonthlyPlanStatus.ALL) {
            errors += PlanValidationError.INVALID_PLAN_STATUS
        }
        if (plan.adminNotes != null && plan.adminNotes.length > 500) {
            errors += PlanValidationError.INVALID_ADMIN_NOTES
        }
        val createdBy = plan.createdBy
        if (createdBy.isNullOrBlank() || !EmployeeIdAuthMapper.isValidNormalizedId(createdBy)) {
            errors += PlanValidationError.INVALID_CREATED_BY
        }
        val createdAt = plan.createdAt
        if (createdAt == null || createdAt <= 0L) {
            errors += PlanValidationError.INVALID_CREATED_AT
        }
        val updatedAt = plan.updatedAt
        if (updatedAt == null || updatedAt <= 0L) {
            errors += PlanValidationError.INVALID_UPDATED_AT
        }
        return errors
    }

    private fun collectCommonAssignmentErrors(assignment: PlanAssignment): MutableList<PlanValidationError> {
        val errors = mutableListOf<PlanValidationError>()
        if (!isValidId(assignment.assignmentId)) {
            errors += PlanValidationError.INVALID_ASSIGNMENT_ID
        }
        if (!isValidId(assignment.planId)) {
            errors += PlanValidationError.INVALID_PLAN_ID
        }
        if (!isValidEducationalAdministrationId(assignment.administrationId)) {
            errors += PlanValidationError.INVALID_ADMINISTRATION_ID
        }
        val supervisorId = assignment.supervisorId
        if (supervisorId.isNullOrBlank() || !EmployeeIdAuthMapper.isValidNormalizedId(supervisorId)) {
            errors += PlanValidationError.INVALID_SUPERVISOR_ID
        }
        if (!isValidId(assignment.schoolId)) {
            errors += PlanValidationError.INVALID_SCHOOL_ID
        }
        if (!PlanDateUtils.isValidTargetDateMillis(assignment.targetDate)) {
            errors += PlanValidationError.INVALID_TARGET_DATE
        }
        if (assignment.status !in PlanAssignmentStatus.ALL) {
            errors += PlanValidationError.INVALID_ASSIGNMENT_STATUS
        }
        val updatedAt = assignment.updatedAt
        if (updatedAt == null || updatedAt <= 0L) {
            errors += PlanValidationError.INVALID_UPDATED_AT
        }
        return errors
    }

    private fun toResult(errors: List<PlanValidationError>): PlanValidationResult {
        if (errors.isEmpty()) return PlanValidationResult.Valid
        val message = when (errors.first()) {
            PlanValidationError.INCOMPLETE_LEGACY_RECORD ->
                "لا يمكن مزامنة أو رفع سجل قديم يفتقد الحقول الإلزامية."
            PlanValidationError.INVALID_PLAN_ID ->
                "معرّف الخطة الشهرية غير صالح."
            PlanValidationError.INVALID_MONTH ->
                "الشهر يجب أن يكون بين 1 و12."
            PlanValidationError.INVALID_YEAR ->
                "السنة يجب أن تكون بين 2024 و2100."
            PlanValidationError.INVALID_ADMINISTRATION_ID ->
                "معرّف الإدارة التعليمية غير صالح."
            PlanValidationError.INVALID_SUPERVISOR_ID ->
                "الرقم الوظيفي للموجه غير صالح."
            PlanValidationError.INVALID_PLAN_STATUS ->
                "حالة الخطة الشهرية غير صالحة."
            PlanValidationError.INVALID_CREATION_STATUS ->
                "لا يمكن إنشاء خطة جديدة بحالة منتهية أو ملغاة أو متأخرة."
            PlanValidationError.INVALID_STATUS_TRANSITION ->
                "انتقال حالة الخطة الشهرية المطلوب غير مسموح به."
            PlanValidationError.INVALID_VERSION ->
                "رقم الإصدار (version) غير صالح لهذه العملية."
            PlanValidationError.INVALID_ADMIN_NOTES ->
                "ملاحظات الإدارة يجب ألا تتجاوز 500 حرف."
            PlanValidationError.INVALID_CREATED_BY ->
                "معرّف منشئ الخطة (createdBy) غير صالح أو لا يطابق المستخدم الحالي."
            PlanValidationError.INVALID_CREATED_AT ->
                "طابع وقت الإنشاء (createdAt) غير صالح أو مفقود."
            PlanValidationError.INVALID_UPDATED_AT ->
                "طابع وقت التحديث (updatedAt) غير صالح أو مفقود."
            PlanValidationError.INVALID_ASSIGNMENT_ID ->
                "معرّف التكليف غير صالح."
            PlanValidationError.INVALID_SCHOOL_ID ->
                "معرّف المدرسة غير صالح."
            PlanValidationError.INVALID_TARGET_DATE ->
                "التاريخ المستهدف للتكليف غير صالح."
            PlanValidationError.INVALID_ASSIGNMENT_STATUS ->
                "حالة التكليف غير صالحة."
            PlanValidationError.COMPLETED_ASSIGNMENT_IMMUTABLE ->
                "لا يمكن تعديل تكليف مكتمل (COMPLETED)."
            PlanValidationError.DIRECT_COMPLETION_NOT_ALLOWED ->
                "لا يمكن تعيين حالة التكليف إلى COMPLETED إلا عبر اعتماد الزيارة الذري."
            PlanValidationError.INVALID_COMPLETED_VISIT_ID ->
                "لا يُسمح بتمرير completedVisitId في إنشاء أو تعديل التكليف المباشر."
            PlanValidationError.INVALID_HISTORY_ID ->
                "معرّف سجل التغييرات غير صالح."
            PlanValidationError.INVALID_ACTION ->
                "وصف الإجراء في سجل التغييرات يجب أن يكون بين 2 و80 حرفًا."
            PlanValidationError.INVALID_PERFORMED_BY ->
                "معرّف منفذ الإجراء (performedBy) غير صالح أو لا يطابق المستخدم الحالي."
            PlanValidationError.INVALID_DETAILS ->
                "تفاصيل سجل التغييرات يجب ألا تتجاوز 1000 حرف."
        }
        return PlanValidationResult.Invalid(errors = errors, message = message)
    }
}
