package com.example.presentation.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.Administration
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.OrgConstants
import com.example.domain.model.School
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.isAnySupervisor
import com.example.domain.model.VisitApproval
import com.example.domain.model.VisitApprovalDecision
import com.example.domain.repository.SupervisionRepository
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.ObserveMonthlyPlansUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshMonthlyPlansUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.RefreshUsersUseCase
import com.example.domain.usecase.RefreshVisitsUseCase
import com.example.domain.usecase.SubmitVisitDecisionUseCase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ReportsUiState(
    val currentUser: User,
    val plans: List<MonthlyPlan> = emptyList(),
    val visits: List<Visit> = emptyList(),
    val visitApprovals: List<VisitApproval> = emptyList(),
    val administrations: List<Administration> = emptyList(),
    val supervisors: List<User> = emptyList(),
    val schools: List<School> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isSubmittingVisitDecision: Boolean = false,
    val errorMessage: String? = null,
    val successMessage: String? = null,
    val visitDecisionNotesInput: String = "",
    val visitDecisionError: String? = null,
    val isOfflineCached: Boolean = false,
    val isAccessDenied: Boolean = false,
    val canSelectAdministrationFilter: Boolean = true,
    val selectedTab: Int = 0, // 0: الإحصائيات الشاملة, 1: تقارير الخطط, 2: تقارير الزيارات
    val selectedAdministrationFilter: String? = null,
    val selectedSupervisorFilter: String? = null,
    val selectedSchoolFilter: String? = null,
    val selectedMonthFilter: Int? = null,
    val selectedYearFilter: Int? = null,
    val selectedStatusFilter: String? = null,
    val searchQuery: String = "",
    val selectedPlanForDetail: MonthlyPlan? = null,
    val selectedVisitForDetail: Visit? = null
)

class ReportsViewModel(
    private val observeMonthlyPlansUseCase: ObserveMonthlyPlansUseCase,
    private val refreshMonthlyPlansUseCase: RefreshMonthlyPlansUseCase,
    private val supervisionRepository: SupervisionRepository,
    private val getAdministrationsUseCase: GetAdministrationsUseCase,
    private val refreshAdministrationsUseCase: RefreshAdministrationsUseCase,
    private val getUsersUseCase: GetUsersUseCase,
    private val refreshUsersUseCase: RefreshUsersUseCase,
    private val getSchoolsUseCase: GetSchoolsUseCase,
    private val refreshSchoolsUseCase: RefreshSchoolsUseCase,
    private val currentUser: User,
    private val refreshVisitsUseCase: RefreshVisitsUseCase? = null,
    private val submitVisitDecisionUseCase: SubmitVisitDecisionUseCase? = null
) : ViewModel() {

    private val isGeneralAdmin: Boolean = currentUser.role == UserRole.GENERAL_ADMIN
    private val isAuthorizedCaller: Boolean =
        currentUser.isActive &&
            currentUser.isApproved &&
            (currentUser.role == UserRole.GENERAL_ADMIN || currentUser.role == UserRole.ADMINISTRATION_MANAGER)
    private val scopedAdministrationId: String? =
        if (currentUser.role == UserRole.ADMINISTRATION_MANAGER) currentUser.administrationId else null

    private val _uiState = MutableStateFlow(
        ReportsUiState(
            currentUser = currentUser,
            isAccessDenied = !isAuthorizedCaller,
            canSelectAdministrationFilter = isGeneralAdmin,
            selectedAdministrationFilter = scopedAdministrationId,
            errorMessage = if (!isAuthorizedCaller) {
                "ليس لديك صلاحية للوصول إلى شاشة التقارير والاعتمادات."
            } else {
                null
            }
        )
    )
    val uiState: StateFlow<ReportsUiState> = _uiState.asStateFlow()

    init {
        if (isAuthorizedCaller) {
            observeData()
            refresh()
        }
    }

    private fun observeData() {
        viewModelScope.launch {
            observeMonthlyPlansUseCase(administrationId = scopedAdministrationId).collect { plans ->
                _uiState.update { it.copy(plans = plans, isLoading = false) }
            }
        }
        viewModelScope.launch {
            combine(
                getUsersUseCase(),
                supervisionRepository.getVisits()
            ) { users, visits ->
                val scopedVisits = if (scopedAdministrationId != null) {
                    visits.filter { it.administrationId == scopedAdministrationId }
                } else {
                    visits
                }
                val directorySupervisors = users.filter {
                    it.role.isAnySupervisor &&
                        (scopedAdministrationId == null || it.administrationId == scopedAdministrationId)
                }
                val supervisorsList = if (scopedAdministrationId != null) {
                    val knownIds = directorySupervisors.map { it.employeeId }.toHashSet()
                    val visitDerivedSupervisors = scopedVisits
                        .asSequence()
                        .filter { it.employeeId.isNotBlank() && knownIds.add(it.employeeId) }
                        .map { visit ->
                            User(
                                uid = "",
                                employeeId = visit.employeeId,
                                fullName = visit.supervisorName.ifBlank { visit.employeeId },
                                role = UserRole.GENERAL_SUPERVISOR,
                                administrationId = OrgConstants.MINYA_AZHARI_ZONE_ID,
                                specialization = null,
                                phone = null,
                                internalEmail = "",
                                isActive = true,
                                isApproved = true,
                                createdAt = 0L
                            )
                        }
                        .toList()
                    directorySupervisors + visitDerivedSupervisors
                } else {
                    directorySupervisors
                }
                scopedVisits to supervisorsList
            }.collect { (scopedVisits, supervisorsList) ->
                _uiState.update { state ->
                    val refreshedSelectedVisit = state.selectedVisitForDetail?.let { sel ->
                        scopedVisits.firstOrNull { it.visitId == sel.visitId } ?: sel
                    }
                    state.copy(
                        visits = scopedVisits,
                        supervisors = supervisorsList,
                        selectedVisitForDetail = refreshedSelectedVisit
                    )
                }
            }
        }
        viewModelScope.launch {
            supervisionRepository.observeVisitApprovals().collect { approvals ->
                val scopedApprovals = if (scopedAdministrationId != null) {
                    approvals.filter { it.administrationId == scopedAdministrationId }
                } else {
                    approvals
                }
                _uiState.update { it.copy(visitApprovals = scopedApprovals) }
            }
        }
        viewModelScope.launch {
            getAdministrationsUseCase().collect { admins ->
                val scopedAdmins = if (scopedAdministrationId != null) {
                    admins.filter { it.administrationId == scopedAdministrationId }
                } else {
                    admins
                }
                _uiState.update { it.copy(administrations = scopedAdmins) }
            }
        }
        viewModelScope.launch {
            getSchoolsUseCase(scopedAdministrationId).collect { schools ->
                _uiState.update { it.copy(schools = schools) }
            }
        }
    }

    fun setSelectedTab(tab: Int) {
        _uiState.update { it.copy(selectedTab = tab, selectedStatusFilter = null, searchQuery = "") }
    }

    fun setAdministrationFilter(adminId: String?) {
        if (!isGeneralAdmin) return
        _uiState.update {
            it.copy(
                selectedAdministrationFilter = adminId,
                selectedSupervisorFilter = null,
                selectedSchoolFilter = null
            )
        }
    }

    fun setSupervisorFilter(supervisorId: String?) {
        _uiState.update { it.copy(selectedSupervisorFilter = supervisorId) }
    }

    fun setSchoolFilter(schoolId: String?) {
        _uiState.update { it.copy(selectedSchoolFilter = schoolId) }
    }

    fun setMonthFilter(month: Int?) {
        _uiState.update { it.copy(selectedMonthFilter = month) }
    }

    fun setYearFilter(year: Int?) {
        _uiState.update { it.copy(selectedYearFilter = year) }
    }

    fun setStatusFilter(status: String?) {
        _uiState.update { it.copy(selectedStatusFilter = status) }
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun selectPlanForDetail(plan: MonthlyPlan?) {
        _uiState.update { it.copy(selectedPlanForDetail = plan) }
    }

    fun selectVisitForDetail(visit: Visit?) {
        _uiState.update {
            it.copy(
                selectedVisitForDetail = visit,
                visitDecisionNotesInput = "",
                visitDecisionError = null
            )
        }
    }

    fun onVisitDecisionNotesChange(notes: String) {
        _uiState.update {
            it.copy(
                visitDecisionNotesInput = notes,
                visitDecisionError = null
            )
        }
    }

    fun submitVisitDecision(visit: Visit, decision: String) {
        if (!isAuthorizedCaller || _uiState.value.isAccessDenied) return
        val currentState = _uiState.value
        if (currentState.isSubmittingVisitDecision) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSubmittingVisitDecision = true,
                    visitDecisionError = null,
                    errorMessage = null,
                    successMessage = null
                )
            }
            val notes = _uiState.value.visitDecisionNotesInput.trim().takeIf { it.isNotEmpty() }
            val result = submitVisitDecisionUseCase?.invoke(
                visit = visit,
                decision = decision,
                notes = notes
            ) ?: supervisionRepository.submitVisitDecision(
                visit = visit,
                decision = decision,
                notes = notes
            )

            if (result.isSuccess) {
                val successMsg = if (decision == VisitApprovalDecision.APPROVED) {
                    "تم اعتماد الزيارة وإغلاق التكليف نهائيًا."
                } else {
                    "تم رفض الزيارة وإلغاء قفل التكليف للسماح بزيارة بديلة."
                }
                _uiState.update {
                    it.copy(
                        isSubmittingVisitDecision = false,
                        selectedVisitForDetail = null,
                        visitDecisionNotesInput = "",
                        visitDecisionError = null,
                        successMessage = successMsg
                    )
                }
            } else {
                val errMsg = result.exceptionOrNull()?.message
                    ?: "تعذر تسجيل القرار الإداري للزيارة."
                _uiState.update {
                    it.copy(
                        isSubmittingVisitDecision = false,
                        visitDecisionError = errMsg
                    )
                }
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, successMessage = null, visitDecisionError = null) }
    }

    fun refresh() {
        if (!isAuthorizedCaller) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, errorMessage = null) }
            val plansResult = refreshMonthlyPlansUseCase(administrationId = scopedAdministrationId)
            val visitsResult = refreshVisitsUseCase?.invoke(administrationId = scopedAdministrationId)
            val adminsResult = if (isGeneralAdmin) {
                refreshAdministrationsUseCase()
            } else {
                Result.success(Unit)
            }
            val usersResult = refreshUsersUseCase()
            val schoolsResult = refreshSchoolsUseCase(administrationId = scopedAdministrationId)

            val hasError = plansResult.isFailure ||
                (visitsResult?.isFailure == true) ||
                adminsResult.isFailure ||
                usersResult.isFailure ||
                schoolsResult.isFailure
            val offline = plansResult.isFailure ||
                (visitsResult?.isFailure == true) ||
                adminsResult.isFailure

            _uiState.update {
                it.copy(
                    isRefreshing = false,
                    isOfflineCached = offline,
                    errorMessage = if (hasError) "تعذر تحديث بعض بيانات التقارير من الخادم؛ يتم عرض البيانات المخزنة محليًا." else null
                )
            }
        }
    }
}
