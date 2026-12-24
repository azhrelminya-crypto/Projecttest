package com.example.domain.usecase

import com.example.domain.model.Administration
import com.example.domain.model.AuthOutcome
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanHistory
import com.example.domain.model.School
import com.example.domain.model.SignOutResult
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitApproval
import com.example.domain.repository.AuthRepository
import com.example.domain.repository.ExceptionRequestRepository
import com.example.domain.repository.MonthlyPlanRepository
import com.example.domain.repository.PlanAssignmentRepository
import com.example.domain.repository.PlanHistoryRepository
import com.example.domain.repository.SaveVisitResult
import com.example.domain.repository.SupervisionRepository
import com.example.domain.repository.UserRepository
import com.example.domain.repository.VisitSyncSummary
import kotlinx.coroutines.flow.Flow

class LoginUseCase(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke(
        employeeId: String,
        password: String,
        rememberEmployeeId: Boolean,
        keepSignedIn: Boolean
    ): AuthOutcome {
        return authRepository.login(
            employeeId = employeeId,
            password = password,
            rememberEmployeeId = rememberEmployeeId,
            keepSignedIn = keepSignedIn
        )
    }
}

class VerifySessionUseCase(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke(): AuthOutcome? {
        return authRepository.restorePersistentSession()
    }
}

class SignOutUseCase(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke(): SignOutResult {
        return authRepository.signOut()
    }
}

class GetVisitsUseCase(
    private val supervisionRepository: SupervisionRepository
) {
    operator fun invoke(): Flow<List<Visit>> {
        return supervisionRepository.getVisits()
    }
}

class ObserveVisitApprovalsUseCase(
    private val supervisionRepository: SupervisionRepository
) {
    operator fun invoke(): Flow<List<VisitApproval>> {
        return supervisionRepository.observeVisitApprovals()
    }
}

class GetAdministrationsUseCase(
    private val supervisionRepository: SupervisionRepository
) {
    operator fun invoke(): Flow<List<Administration>> {
        return supervisionRepository.getAdministrations()
    }
}

class RefreshAdministrationsUseCase(
    private val supervisionRepository: SupervisionRepository
) {
    suspend operator fun invoke(): Result<Unit> {
        return supervisionRepository.refreshAdministrations()
    }
}

class SaveAdministrationUseCase(
    private val supervisionRepository: SupervisionRepository
) {
    suspend operator fun invoke(administration: Administration, isNew: Boolean): Result<Unit> {
        return supervisionRepository.saveAdministration(administration, isNew)
    }
}

class GetSchoolsUseCase(
    private val supervisionRepository: SupervisionRepository
) {
    operator fun invoke(administrationId: String? = null): Flow<List<School>> {
        return supervisionRepository.getSchools(administrationId)
    }
}

class RefreshSchoolsUseCase(
    private val supervisionRepository: SupervisionRepository
) {
    suspend operator fun invoke(administrationId: String? = null): Result<Unit> {
        return supervisionRepository.refreshSchools(administrationId)
    }
}

class SaveSchoolUseCase(
    private val supervisionRepository: SupervisionRepository
) {
    suspend operator fun invoke(school: School, isNew: Boolean): Result<Unit> {
        return supervisionRepository.saveSchool(school, isNew)
    }
}

class GetUsersUseCase(
    private val userRepository: UserRepository
) {
    operator fun invoke(roleFilter: UserRole? = null, administrationFilter: String? = null): Flow<List<User>> {
        return userRepository.getUsers(roleFilter, administrationFilter)
    }
}

class RefreshUsersUseCase(
    private val userRepository: UserRepository
) {
    suspend operator fun invoke(): Result<Unit> {
        return userRepository.refreshUsers()
    }
}

class ObserveMonthlyPlansUseCase(
    private val monthlyPlanRepository: MonthlyPlanRepository
) {
    operator fun invoke(
        administrationId: String? = null,
        supervisorId: String? = null
    ): Flow<List<MonthlyPlan>> {
        return monthlyPlanRepository.observeMonthlyPlans(
            administrationId = administrationId,
            supervisorId = supervisorId
        )
    }
}

class ObserveMonthlyPlanByIdUseCase(
    private val monthlyPlanRepository: MonthlyPlanRepository
) {
    operator fun invoke(planId: String): Flow<MonthlyPlan?> {
        return monthlyPlanRepository.observeMonthlyPlanById(planId)
    }
}

class RefreshMonthlyPlansUseCase(
    private val monthlyPlanRepository: MonthlyPlanRepository
) {
    suspend operator fun invoke(
        administrationId: String? = null,
        supervisorId: String? = null
    ): Result<Unit> {
        return monthlyPlanRepository.refreshMonthlyPlans(
            administrationId = administrationId,
            supervisorId = supervisorId
        )
    }
}

class FetchMonthlyPlanDetailsUseCase(
    private val monthlyPlanRepository: MonthlyPlanRepository
) {
    suspend operator fun invoke(planId: String): Result<MonthlyPlan?> {
        return monthlyPlanRepository.fetchMonthlyPlanDetails(planId)
    }
}

class CreateMonthlyPlanUseCase(
    private val monthlyPlanRepository: MonthlyPlanRepository
) {
    suspend operator fun invoke(
        plan: MonthlyPlan,
        details: String = "إنشاء خطة شهرية جديدة",
        historyId: String? = null
    ): Result<MonthlyPlan> {
        return monthlyPlanRepository.createMonthlyPlan(
            plan = plan,
            details = details,
            historyId = historyId
        )
    }
}

class CreateZonePlanWithAssignmentsUseCase(
    private val monthlyPlanRepository: MonthlyPlanRepository
) {
    suspend operator fun invoke(
        plan: MonthlyPlan,
        assignments: List<com.example.domain.model.PlanAssignment>,
        details: String = "إعداد خطة شهرية للموجه العام",
        historyId: String? = null
    ): Result<Pair<MonthlyPlan, List<com.example.domain.model.PlanAssignment>>> {
        return monthlyPlanRepository.createZonePlanWithAssignments(
            plan = plan,
            assignments = assignments,
            details = details,
            historyId = historyId
        )
    }
}

class UpdateMonthlyPlanUseCase(
    private val monthlyPlanRepository: MonthlyPlanRepository
) {
    suspend operator fun invoke(
        plan: MonthlyPlan,
        expectedVersion: Int,
        details: String = "تحديث الخطة الشهرية",
        historyId: String? = null
    ): Result<MonthlyPlan> {
        return monthlyPlanRepository.updateMonthlyPlan(
            plan = plan,
            expectedVersion = expectedVersion,
            details = details,
            historyId = historyId
        )
    }
}

class ChangeMonthlyPlanStatusUseCase(
    private val monthlyPlanRepository: MonthlyPlanRepository
) {
    suspend operator fun invoke(
        planId: String,
        expectedAdministrationId: String,
        targetStatus: String,
        expectedVersion: Int,
        adminNotes: String? = null,
        details: String = "تغيير حالة الخطة الشهرية إلى $targetStatus",
        historyId: String? = null,
        adminNotesUpdate: com.example.domain.model.AdminNotesUpdate = com.example.domain.model.AdminNotesUpdate.Unchanged
    ): Result<MonthlyPlan> {
        return monthlyPlanRepository.changeMonthlyPlanStatus(
            planId = planId,
            expectedAdministrationId = expectedAdministrationId,
            targetStatus = targetStatus,
            expectedVersion = expectedVersion,
            adminNotes = adminNotes,
            details = details,
            historyId = historyId,
            adminNotesUpdate = adminNotesUpdate
        )
    }
}

class ObservePlanAssignmentsUseCase(
    private val planAssignmentRepository: PlanAssignmentRepository
) {
    operator fun invoke(
        planId: String? = null,
        administrationId: String? = null,
        supervisorId: String? = null
    ): Flow<List<PlanAssignment>> {
        return planAssignmentRepository.observeAssignments(
            planId = planId,
            administrationId = administrationId,
            supervisorId = supervisorId
        )
    }
}

class RefreshPlanAssignmentsUseCase(
    private val planAssignmentRepository: PlanAssignmentRepository
) {
    suspend operator fun invoke(
        planId: String? = null,
        administrationId: String? = null,
        supervisorId: String? = null
    ): Result<Unit> {
        return planAssignmentRepository.refreshAssignments(
            planId = planId,
            administrationId = administrationId,
            supervisorId = supervisorId
        )
    }
}

class FetchPlanAssignmentsForPlanUseCase(
    private val planAssignmentRepository: PlanAssignmentRepository
) {
    suspend operator fun invoke(planId: String): Result<List<PlanAssignment>> {
        return planAssignmentRepository.fetchAssignmentsForPlan(planId)
    }
}

class CreatePlanAssignmentUseCase(
    private val planAssignmentRepository: PlanAssignmentRepository
) {
    suspend operator fun invoke(
        assignment: PlanAssignment,
        details: String = "إضافة تكليف مدرسة إلى الخطة الشهرية",
        historyId: String? = null
    ): Result<PlanAssignment> {
        return planAssignmentRepository.createAssignment(
            assignment = assignment,
            details = details,
            historyId = historyId
        )
    }
}

class UpdatePlanAssignmentUseCase(
    private val planAssignmentRepository: PlanAssignmentRepository
) {
    suspend operator fun invoke(
        assignment: PlanAssignment,
        expectedVersion: Int,
        details: String = "تحديث بيانات التكليف",
        historyId: String? = null
    ): Result<PlanAssignment> {
        return planAssignmentRepository.updateAssignment(
            assignment = assignment,
            expectedVersion = expectedVersion,
            details = details,
            historyId = historyId
        )
    }
}

class ObservePlanHistoryUseCase(
    private val planHistoryRepository: PlanHistoryRepository
) {
    operator fun invoke(
        planId: String? = null,
        administrationId: String? = null
    ): Flow<List<PlanHistory>> {
        return planHistoryRepository.observePlanHistory(
            planId = planId,
            administrationId = administrationId
        )
    }
}

class RefreshPlanHistoryUseCase(
    private val planHistoryRepository: PlanHistoryRepository
) {
    suspend operator fun invoke(
        planId: String? = null,
        administrationId: String? = null
    ): Result<Unit> {
        return planHistoryRepository.refreshPlanHistory(
            planId = planId,
            administrationId = administrationId
        )
    }
}

class CreateSupervisorUseCase(
    private val provisioner: com.example.security.SecondarySupervisorAuthProvisioner
) {
    suspend operator fun invoke(
        params: com.example.security.ProvisionSupervisorParams
    ): com.example.security.ProvisionSupervisorResult {
        return provisioner.provisionSupervisor(params)
    }
}

class SaveVisitUseCase(
    private val supervisionRepository: SupervisionRepository
) {
    suspend operator fun invoke(
        visit: Visit,
        assignmentStatus: String? = null
    ): SaveVisitResult {
        return supervisionRepository.saveVisit(visit, assignmentStatus)
    }
}

class RefreshVisitsUseCase(
    private val supervisionRepository: SupervisionRepository
) {
    suspend operator fun invoke(administrationId: String? = null): Result<Unit> {
        return supervisionRepository.refreshVisits(administrationId)
    }
}

class SubmitVisitDecisionUseCase(
    private val supervisionRepository: SupervisionRepository
) {
    suspend operator fun invoke(
        visit: Visit,
        decision: String,
        notes: String? = null
    ): Result<VisitApproval> {
        return supervisionRepository.submitVisitDecision(
            visit = visit,
            decision = decision,
            notes = notes
        )
    }
}

class SyncPendingVisitsUseCase(
    private val supervisionRepository: SupervisionRepository
) {
    suspend operator fun invoke(): Result<VisitSyncSummary> {
        return supervisionRepository.syncPendingVisits()
    }

    fun isTrustedServerTimeSupported(): Boolean =
        supervisionRepository.isTrustedServerTimeSupported()
}

class SubmitExceptionRequestUseCase(
    private val exceptionRequestRepository: ExceptionRequestRepository
) {
    suspend operator fun invoke(
        administrationId: String,
        schoolId: String,
        reason: String,
        planId: String? = null,
        assignmentId: String? = null,
        exceptionId: String? = null
    ): Result<String> {
        return exceptionRequestRepository.submitExceptionRequest(
            administrationId = administrationId,
            schoolId = schoolId,
            reason = reason,
            planId = planId,
            assignmentId = assignmentId,
            exceptionId = exceptionId
        )
    }
}


