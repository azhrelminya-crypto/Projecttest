package com.example.presentation.plans

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.remote.PlanFirestoreSupport
import com.example.data.remote.PlanRemoteNetworkException
import com.example.data.remote.PlanRemotePermissionException
import com.example.data.remote.UserDirectoryPermissionException
import com.example.domain.model.AdminNotesUpdate
import com.example.domain.model.Administration
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.School
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.isAnySupervisor
import com.example.domain.usecase.ChangeMonthlyPlanStatusUseCase
import com.example.domain.usecase.CreateMonthlyPlanUseCase
import com.example.domain.usecase.CreatePlanAssignmentUseCase
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.ObserveMonthlyPlanByIdUseCase
import com.example.domain.usecase.ObserveMonthlyPlansUseCase
import com.example.domain.usecase.ObservePlanAssignmentsUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshMonthlyPlansUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.RefreshUsersUseCase
import com.example.domain.usecase.UpdateMonthlyPlanUseCase
import com.example.security.PlanDateUtils
import com.example.security.PlanValidator
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.util.Locale

enum class PlanViewMode {
    PLANS_LIST,
    ASSIGNMENTS,
    HISTORY
}

data class ZoneAssignmentDraft(
    val draftKey: String,
    val administrationId: String,
    val administrationName: String,
    val schoolId: String,
    val schoolName: String,
    val targetDateMillis: Long
)

data class MonthlyPlansUiState(
    val currentUser: User,
    val plans: List<MonthlyPlan> = emptyList(),
    val administrations: List<Administration> = emptyList(),
    val supervisors: List<User> = emptyList(),
    val filterableSupervisors: List<User> = emptyList(),
    val schools: List<School> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isOfflineCached: Boolean = false,
    val isServerVerified: Boolean = false,
    val isAccessDenied: Boolean = false,
    val searchQuery: String = "",
    val selectedMonthFilter: Int? = null,
    val selectedYearFilter: Int? = null,
    val selectedAdministrationFilter: String? = null,
    val selectedSupervisorFilter: String? = null,
    val selectedSchoolFilter: String? = null,
    val selectedStatusFilter: String? = null,
    val errorMessage: String? = null,
    val successMessage: String? = null,
    val selectedPlanForDetail: MonthlyPlan? = null,
    val activePlanForSubView: MonthlyPlan? = null,
    val currentViewMode: PlanViewMode = PlanViewMode.PLANS_LIST,
    // Create Plan Dialog
    val isCreateDialogVisible: Boolean = false,
    val createPlanId: String = "",
    val isCreatePlanIdManuallyEdited: Boolean = false,
    val createPlanMonth: Int = PlanDateUtils.currentCanonicalMonth(),
    val createPlanYear: Int = PlanDateUtils.currentCanonicalYear(),
    val createPlanMonthInput: String = PlanDateUtils.currentCanonicalMonth().toString(),
    val createPlanYearInput: String = PlanDateUtils.currentCanonicalYear().toString(),
    val createPlanAdministrationId: String = "",
    val createPlanSupervisorId: String = "",
    val createPlanStatus: String = MonthlyPlanStatus.DRAFT,
    val createPlanAdminNotes: String = "",
    val createFormError: String? = null,
    val isCreateSubmitting: Boolean = false,
    // Edit Plan Dialog
    val isEditDialogVisible: Boolean = false,
    val editingPlan: MonthlyPlan? = null,
    val editPlanMonth: Int = 1,
    val editPlanYear: Int = PlanDateUtils.currentCanonicalYear(),
    val editPlanMonthInput: String = "1",
    val editPlanYearInput: String = PlanDateUtils.currentCanonicalYear().toString(),
    val editPlanSupervisorId: String = "",
    val editPlanStatus: String = MonthlyPlanStatus.DRAFT,
    val editPlanAdminNotes: String = "",
    val editFormError: String? = null,
    val isEditSubmitting: Boolean = false,
    // Change Status Dialog
    val isChangeStatusDialogVisible: Boolean = false,
    val statusTargetPlan: MonthlyPlan? = null,
    val targetStatus: String = "",
    val statusAdminNotes: String = "",
    val statusInitialAdminNotes: String = "",
    val statusFormError: String? = null,
    val isStatusSubmitting: Boolean = false,
    // Multi-Admin Zone Plan Builder (for GENERAL_SUPERVISOR)
    val isZoneBuilderDialogVisible: Boolean = false,
    val builderPlanId: String = "",
    val builderIsPlanIdManuallyEdited: Boolean = false,
    val builderMonth: Int = PlanDateUtils.currentCanonicalMonth(),
    val builderYear: Int = PlanDateUtils.currentCanonicalYear(),
    val builderMonthInput: String = PlanDateUtils.currentCanonicalMonth().toString(),
    val builderYearInput: String = PlanDateUtils.currentCanonicalYear().toString(),
    val builderStatus: String = MonthlyPlanStatus.DRAFT,
    val builderSelectedAdminId: String = "",
    val builderSelectedSchoolId: String = "",
    val builderTargetDateMillis: Long = PlanDateUtils.calculateDefaultTargetDateMillis(
        PlanDateUtils.currentCanonicalYear(),
        PlanDateUtils.currentCanonicalMonth()
    ),
    val builderTargetDateInput: String = PlanDateUtils.formatDateIso(
        PlanDateUtils.calculateDefaultTargetDateMillis(
            PlanDateUtils.currentCanonicalYear(),
            PlanDateUtils.currentCanonicalMonth()
        )
    ),
    val builderDraftItems: List<ZoneAssignmentDraft> = emptyList(),
    val builderFormError: String? = null,
    val isBuilderSubmitting: Boolean = false,
    val builderPlanAlreadyCreated: Boolean = false,
    val isBuilderLoadingLookups: Boolean = false,
    val builderLookupError: String? = null
)

class MonthlyPlansViewModel(
    private val observeMonthlyPlansUseCase: ObserveMonthlyPlansUseCase,
    private val observeMonthlyPlanByIdUseCase: ObserveMonthlyPlanByIdUseCase,
    private val refreshMonthlyPlansUseCase: RefreshMonthlyPlansUseCase,
    private val createMonthlyPlanUseCase: CreateMonthlyPlanUseCase,
    private val updateMonthlyPlanUseCase: UpdateMonthlyPlanUseCase,
    private val changeMonthlyPlanStatusUseCase: ChangeMonthlyPlanStatusUseCase,
    private val getAdministrationsUseCase: GetAdministrationsUseCase,
    private val getUsersUseCase: GetUsersUseCase,
    private val currentUser: User,
    initialAdministrationFilter: String? = null,
    initialSupervisorFilter: String? = null,
    private val refreshAdministrationsUseCase: RefreshAdministrationsUseCase? = null,
    private val refreshUsersUseCase: RefreshUsersUseCase? = null,
    private val getSchoolsUseCase: GetSchoolsUseCase? = null,
    private val refreshSchoolsUseCase: RefreshSchoolsUseCase? = null,
    private val observePlanAssignmentsUseCase: ObservePlanAssignmentsUseCase? = null,
    private val createPlanAssignmentUseCase: CreatePlanAssignmentUseCase? = null,
    private val createZonePlanWithAssignmentsUseCase: com.example.domain.usecase.CreateZonePlanWithAssignmentsUseCase? = null
) : ViewModel() {

    private val isGeneralSupervisor: Boolean = currentUser.role == UserRole.GENERAL_SUPERVISOR

    private val lockedAdminFilter: String? = when (currentUser.role) {
        UserRole.GENERAL_ADMIN -> initialAdministrationFilter?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        UserRole.ADMINISTRATION_MANAGER -> currentUser.administrationId
        UserRole.SUPERVISOR -> currentUser.administrationId
        UserRole.GENERAL_SUPERVISOR -> OrgConstants.MINYA_AZHARI_ZONE_ID
    }

    private val lockedSupervisorFilter: String? = when (currentUser.role) {
        UserRole.GENERAL_ADMIN -> initialSupervisorFilter?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        UserRole.ADMINISTRATION_MANAGER -> initialSupervisorFilter?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> currentUser.employeeId
    }

    private val _uiState = MutableStateFlow(
        MonthlyPlansUiState(
            currentUser = currentUser,
            selectedAdministrationFilter = lockedAdminFilter,
            selectedSupervisorFilter = lockedSupervisorFilter,
            isAccessDenied = !currentUser.isActive || !currentUser.isApproved,
            errorMessage = if (!currentUser.isActive || !currentUser.isApproved) {
                "الحساب الحالي غير نشط أو غير معتمد للوصول إلى الخطط الشهرية."
            } else null
        )
    )
    val uiState: StateFlow<MonthlyPlansUiState> = _uiState.asStateFlow()

    private var allDirectorySupervisors: List<User> = emptyList()
    private var allScopedSchools: List<School> = emptyList()
    private var scopedAssignments: List<PlanAssignment> = emptyList()

    private var observePlansJob: Job? = null
    private var observeAdminJob: Job? = null
    private var observeSupervisorsJob: Job? = null
    private var observeSchoolsJob: Job? = null
    private var observeAssignmentsJob: Job? = null
    private var observeActivePlanJob: Job? = null
    private var refreshJob: Job? = null
    private var builderRefreshJob: Job? = null
    private val actionMutex = Mutex()

    init {
        if (currentUser.isActive && currentUser.isApproved) {
            observeAdministrations()
            observeSupervisors()
            observeSchools()
            observeAssignments()
            observePlans()
            refresh()
        }
    }

    private fun computeFilterableSupervisors(
        supervisors: List<User>,
        selectedAdmin: String?,
        selectedSchool: String?
    ): List<User> {
        if (currentUser.role.isAnySupervisor) return emptyList()
        val effectiveAdmin = when (currentUser.role) {
            UserRole.ADMINISTRATION_MANAGER -> currentUser.administrationId
            UserRole.GENERAL_ADMIN -> selectedAdmin?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
            UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> currentUser.administrationId
        }
        val cleanSchool = selectedSchool?.trim()?.takeIf { it.isNotEmpty() }
        val schoolAdmin = cleanSchool?.let { id ->
            allScopedSchools.firstOrNull { it.schoolId == id }?.administrationId
        }
        val schoolSupervisorIds = if (cleanSchool != null && observePlanAssignmentsUseCase != null) {
            scopedAssignments
                .filter { it.schoolId == cleanSchool }
                .mapNotNull { it.supervisorId?.trim()?.lowercase(Locale.ROOT) }
                .toSet()
        } else {
            null
        }

        return supervisors.filter { sup ->
            val allowedByRole = sup.role.isAnySupervisor &&
                sup.isActive &&
                sup.isApproved &&
                (currentUser.role == UserRole.GENERAL_ADMIN || sup.administrationId == currentUser.administrationId)
            val matchesAdmin = effectiveAdmin == null || sup.administrationId == effectiveAdmin
            val matchesSchoolAdmin = schoolAdmin == null ||
                sup.administrationId == schoolAdmin ||
                (sup.role == UserRole.GENERAL_SUPERVISOR && effectiveAdmin == null)
            val matchesSchoolAssignments = schoolSupervisorIds == null || sup.employeeId in schoolSupervisorIds
            allowedByRole && matchesAdmin && matchesSchoolAdmin && matchesSchoolAssignments
        }
    }

    private fun computeScopedSchools(selectedAdmin: String?): List<School> {
        val effectiveAdmin = when (currentUser.role) {
            UserRole.ADMINISTRATION_MANAGER, UserRole.SUPERVISOR -> currentUser.administrationId
            UserRole.GENERAL_ADMIN -> selectedAdmin?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
            UserRole.GENERAL_SUPERVISOR -> null
        }
        return allScopedSchools.filter { school ->
            val allowedByRole = when (currentUser.role) {
                UserRole.GENERAL_ADMIN -> true
                UserRole.GENERAL_SUPERVISOR -> school.type == OrgConstants.INSTITUTE_TYPE &&
                    school.isActive &&
                    PlanValidator.isValidEducationalAdministrationId(school.administrationId)
                UserRole.ADMINISTRATION_MANAGER, UserRole.SUPERVISOR -> school.administrationId == currentUser.administrationId
            }
            val matchesAdmin = when {
                effectiveAdmin == null -> true
                effectiveAdmin == OrgConstants.MINYA_AZHARI_ZONE_ID -> school.type == OrgConstants.INSTITUTE_TYPE &&
                    school.isActive &&
                    PlanValidator.isValidEducationalAdministrationId(school.administrationId)
                else -> school.administrationId == effectiveAdmin
            }
            allowedByRole && matchesAdmin
        }
    }

    private fun observeAdministrations() {
        if (currentUser.role != UserRole.GENERAL_ADMIN && currentUser.role != UserRole.GENERAL_SUPERVISOR) return
        observeAdminJob?.cancel()
        observeAdminJob = viewModelScope.launch {
            getAdministrationsUseCase().collect { list ->
                val validEducationalAdmins = list.filter {
                    PlanValidator.isValidEducationalAdministrationId(it.administrationId)
                }
                _uiState.update { current ->
                    val cleanedAdminFilter = if (currentUser.role == UserRole.GENERAL_SUPERVISOR) {
                        OrgConstants.MINYA_AZHARI_ZONE_ID
                    } else {
                        val validAdminIds = validEducationalAdmins.map { it.administrationId }.toSet()
                        current.selectedAdministrationFilter?.takeIf {
                            validEducationalAdmins.isEmpty() || it == OrgConstants.MINYA_AZHARI_ZONE_ID || it in validAdminIds
                        }
                    }
                    val activeAdmins = validEducationalAdmins.filter { it.isActive }
                    val builderAdmin = current.builderSelectedAdminId
                        .takeIf { id -> activeAdmins.any { it.administrationId == id } }
                        ?: activeAdmins.firstOrNull()?.administrationId.orEmpty()
                    val builderSchool = current.builderSelectedSchoolId
                        .takeIf { schoolId ->
                            allScopedSchools.any {
                                it.schoolId == schoolId &&
                                    it.administrationId == builderAdmin &&
                                    it.type == OrgConstants.INSTITUTE_TYPE &&
                                    it.isActive
                            }
                        } ?: allScopedSchools.firstOrNull {
                            it.administrationId == builderAdmin &&
                                it.type == OrgConstants.INSTITUTE_TYPE &&
                                it.isActive
                        }?.schoolId.orEmpty()

                    current.copy(
                        administrations = validEducationalAdmins,
                        selectedAdministrationFilter = cleanedAdminFilter,
                        builderSelectedAdminId = builderAdmin,
                        builderSelectedSchoolId = builderSchool,
                        filterableSupervisors = computeFilterableSupervisors(
                            supervisors = allDirectorySupervisors,
                            selectedAdmin = cleanedAdminFilter,
                            selectedSchool = current.selectedSchoolFilter
                        )
                    )
                }
            }
        }
    }

    private fun observeSupervisors() {
        if (currentUser.role.isAnySupervisor) return
        observeSupervisorsJob?.cancel()
        observeSupervisorsJob = viewModelScope.launch {
            getUsersUseCase(
                roleFilter = null,
                administrationFilter = lockedAdminFilter
            ).collect { list ->
                val scopedSupervisors = list.filter { sup ->
                    sup.role.isAnySupervisor &&
                        sup.isActive &&
                        sup.isApproved &&
                        (currentUser.role == UserRole.GENERAL_ADMIN || sup.administrationId == currentUser.administrationId)
                }
                allDirectorySupervisors = scopedSupervisors

                var shouldReobservePlans = false
                _uiState.update { current ->
                    val filterable = computeFilterableSupervisors(
                        supervisors = scopedSupervisors,
                        selectedAdmin = current.selectedAdministrationFilter,
                        selectedSchool = current.selectedSchoolFilter
                    )
                    val currentSupFilter = current.selectedSupervisorFilter
                    val validSupFilter = if (
                        currentSupFilter != null &&
                        scopedSupervisors.isNotEmpty() &&
                        filterable.none { it.employeeId == currentSupFilter }
                    ) {
                        shouldReobservePlans = true
                        null
                    } else {
                        currentSupFilter
                    }
                    current.copy(
                        supervisors = scopedSupervisors,
                        filterableSupervisors = filterable,
                        selectedSupervisorFilter = validSupFilter
                    )
                }
                if (shouldReobservePlans) {
                    observePlans()
                }
            }
        }
    }

    private fun observeSchools() {
        val getSchools = getSchoolsUseCase ?: return
        observeSchoolsJob?.cancel()
        val adminParam = when (currentUser.role) {
            UserRole.GENERAL_ADMIN, UserRole.GENERAL_SUPERVISOR -> null
            UserRole.ADMINISTRATION_MANAGER, UserRole.SUPERVISOR -> currentUser.administrationId
        }
        observeSchoolsJob = viewModelScope.launch {
            getSchools(adminParam).collect { list ->
                allScopedSchools = list.filter { school ->
                    when (currentUser.role) {
                        UserRole.GENERAL_ADMIN -> true
                        UserRole.GENERAL_SUPERVISOR -> school.type == OrgConstants.INSTITUTE_TYPE &&
                            school.isActive &&
                            PlanValidator.isValidEducationalAdministrationId(school.administrationId)
                        UserRole.ADMINISTRATION_MANAGER, UserRole.SUPERVISOR -> school.administrationId == currentUser.administrationId
                    }
                }
                _uiState.update { current ->
                    val scopedSchools = computeScopedSchools(current.selectedAdministrationFilter)
                    val validSchoolFilter = current.selectedSchoolFilter?.takeIf { selectedId ->
                        scopedSchools.isEmpty() || scopedSchools.any { it.schoolId == selectedId }
                    }
                    val builderAdmin = current.builderSelectedAdminId
                    val builderSchool = current.builderSelectedSchoolId
                        .takeIf { sId ->
                            allScopedSchools.any {
                                it.schoolId == sId &&
                                    it.administrationId == builderAdmin &&
                                    it.type == OrgConstants.INSTITUTE_TYPE &&
                                    it.isActive
                            }
                        } ?: allScopedSchools.firstOrNull {
                            it.administrationId == builderAdmin &&
                                it.type == OrgConstants.INSTITUTE_TYPE &&
                                it.isActive
                        }?.schoolId.orEmpty()
                    current.copy(
                        schools = scopedSchools,
                        selectedSchoolFilter = validSchoolFilter,
                        builderSelectedSchoolId = builderSchool,
                        filterableSupervisors = computeFilterableSupervisors(
                            supervisors = allDirectorySupervisors,
                            selectedAdmin = current.selectedAdministrationFilter,
                            selectedSchool = validSchoolFilter
                        )
                    )
                }
            }
        }
    }

    private fun observeAssignments() {
        val observeAsg = observePlanAssignmentsUseCase ?: return
        observeAssignmentsJob?.cancel()
        val adminParam = when (currentUser.role) {
            UserRole.GENERAL_ADMIN, UserRole.GENERAL_SUPERVISOR -> null
            UserRole.ADMINISTRATION_MANAGER, UserRole.SUPERVISOR -> currentUser.administrationId
        }
        val supParam = if (currentUser.role.isAnySupervisor) currentUser.employeeId else null
        observeAssignmentsJob = viewModelScope.launch {
            observeAsg(
                planId = null,
                administrationId = adminParam,
                supervisorId = supParam
            ).collect { list ->
                scopedAssignments = list
                val hasSchoolFilter = !_uiState.value.selectedSchoolFilter.isNullOrBlank()
                _uiState.update { current ->
                    current.copy(
                        filterableSupervisors = computeFilterableSupervisors(
                            supervisors = allDirectorySupervisors,
                            selectedAdmin = current.selectedAdministrationFilter,
                            selectedSchool = current.selectedSchoolFilter
                        )
                    )
                }
                if (hasSchoolFilter) {
                    observePlans()
                }
            }
        }
    }

    private fun observePlans() {
        if (!currentUser.isActive || !currentUser.isApproved) {
            _uiState.update { it.copy(plans = emptyList(), isAccessDenied = true) }
            return
        }
        observePlansJob?.cancel()
        val state = _uiState.value
        val effectiveAdmin = when (currentUser.role) {
            UserRole.GENERAL_ADMIN -> state.selectedAdministrationFilter
            UserRole.ADMINISTRATION_MANAGER -> currentUser.administrationId
            UserRole.SUPERVISOR -> currentUser.administrationId
            UserRole.GENERAL_SUPERVISOR -> OrgConstants.MINYA_AZHARI_ZONE_ID
        }
        val effectiveSupervisor = when (currentUser.role) {
            UserRole.GENERAL_ADMIN -> state.selectedSupervisorFilter
            UserRole.ADMINISTRATION_MANAGER -> state.selectedSupervisorFilter
            UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> currentUser.employeeId
        }
        val effectiveSchool = state.selectedSchoolFilter?.trim()?.takeIf { it.isNotEmpty() }

        observePlansJob = viewModelScope.launch {
            observeMonthlyPlansUseCase(
                administrationId = effectiveAdmin,
                supervisorId = effectiveSupervisor
            ).collect { rawList ->
                val list = if (effectiveSchool != null && observePlanAssignmentsUseCase != null) {
                    val matchingPlanIds = scopedAssignments
                        .filter { it.schoolId == effectiveSchool }
                        .map { it.planId }
                        .toSet()
                    rawList.filter { it.planId in matchingPlanIds }
                } else {
                    rawList
                }
                _uiState.update { current ->
                    val updatedActivePlan = current.activePlanForSubView?.let { active ->
                        list.find { it.planId == active.planId } ?: active
                    }
                    val updatedDetailPlan = current.selectedPlanForDetail?.let { detail ->
                        list.find { it.planId == detail.planId } ?: detail
                    }
                    current.copy(
                        plans = if (current.isAccessDenied) emptyList() else list,
                        activePlanForSubView = if (current.isAccessDenied) null else updatedActivePlan,
                        selectedPlanForDetail = if (current.isAccessDenied) null else updatedDetailPlan
                    )
                }
            }
        }
    }

    fun refresh() {
        if (_uiState.value.isAccessDenied) return
        refreshJob?.cancel()
        val activeJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRefreshing = true,
                    errorMessage = null,
                    isOfflineCached = false,
                    isServerVerified = false
                )
            }
            val state = _uiState.value
            val effectiveAdmin = when (currentUser.role) {
                UserRole.GENERAL_ADMIN -> state.selectedAdministrationFilter
                UserRole.ADMINISTRATION_MANAGER -> currentUser.administrationId
                UserRole.SUPERVISOR -> currentUser.administrationId
                UserRole.GENERAL_SUPERVISOR -> OrgConstants.MINYA_AZHARI_ZONE_ID
            }
            val effectiveSupervisor = when (currentUser.role) {
                UserRole.GENERAL_ADMIN -> state.selectedSupervisorFilter
                UserRole.ADMINISTRATION_MANAGER -> state.selectedSupervisorFilter
                UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> currentUser.employeeId
            }

            val plansResult = refreshMonthlyPlansUseCase(
                administrationId = effectiveAdmin,
                supervisorId = effectiveSupervisor
            )

            val plansError = plansResult.exceptionOrNull()
            if (plansResult.isFailure && (plansError is PlanRemotePermissionException || plansError is SecurityException)) {
                if (coroutineContext[Job]?.isActive == true) {
                    observePlansJob?.cancel()
                    observeActivePlanJob?.cancel()
                    observeSupervisorsJob?.cancel()
                    observeSchoolsJob?.cancel()
                    observeAssignmentsJob?.cancel()
                    observeAdminJob?.cancel()
                    _uiState.update {
                        it.copy(
                            isRefreshing = false,
                            isOfflineCached = false,
                            isServerVerified = false,
                            isAccessDenied = true,
                            plans = emptyList(),
                            activePlanForSubView = null,
                            selectedPlanForDetail = null,
                            errorMessage = plansError.message ?: "ليس لديك صلاحية لتحديث هذه الخطط."
                        )
                    }
                }
                return@launch
            }

            val lookupResults = buildList {
                if ((currentUser.role == UserRole.GENERAL_ADMIN || currentUser.role == UserRole.GENERAL_SUPERVISOR) &&
                    refreshAdministrationsUseCase != null
                ) {
                    add(refreshAdministrationsUseCase.invoke())
                }
                if (!currentUser.role.isAnySupervisor && refreshUsersUseCase != null) {
                    add(refreshUsersUseCase.invoke())
                }
                if (refreshSchoolsUseCase != null) {
                    val schoolScopeAdmin = when (currentUser.role) {
                        UserRole.GENERAL_ADMIN -> effectiveAdmin?.takeIf { it != OrgConstants.MINYA_AZHARI_ZONE_ID }
                        UserRole.GENERAL_SUPERVISOR -> null
                        UserRole.ADMINISTRATION_MANAGER, UserRole.SUPERVISOR -> currentUser.administrationId
                    }
                    add(refreshSchoolsUseCase.invoke(schoolScopeAdmin))
                }
            }

            // Only commit result if this coroutine is still the active refreshJob
            if (coroutineContext[Job]?.isActive == true) {
                if (plansResult.isFailure) {
                    val ex = plansResult.exceptionOrNull()
                    val isNetwork = PlanFirestoreSupport.isNetworkFailure(ex)
                    val msg = when {
                        isNetwork -> "تعذر الاتصال بالخادم؛ يتم عرض البيانات المحفوظة محليًا (غير محدثة من الخادم)."
                        else -> ex?.message ?: "حدث خطأ أثناء تحديث الخطط من الخادم."
                    }
                    _uiState.update {
                        it.copy(
                            isRefreshing = false,
                            isOfflineCached = isNetwork,
                            isServerVerified = false,
                            errorMessage = msg
                        )
                    }
                } else {
                    val failedLookup = lookupResults.firstOrNull { it.isFailure }?.exceptionOrNull()
                    when {
                        failedLookup is UserDirectoryPermissionException ||
                            failedLookup is PlanRemotePermissionException ||
                            failedLookup is SecurityException -> {
                            _uiState.update {
                                it.copy(
                                    isRefreshing = false,
                                    isOfflineCached = false,
                                    isServerVerified = false,
                                    errorMessage = failedLookup.message
                                        ?: "تعذر تحديث بعض قوائم الاختيار بسبب نقص الصلاحيات."
                                )
                            }
                        }
                        PlanFirestoreSupport.isNetworkFailure(failedLookup) -> {
                            _uiState.update {
                                it.copy(
                                    isRefreshing = false,
                                    isOfflineCached = true,
                                    isServerVerified = false,
                                    errorMessage = "تم تحديث الخطط لكن تعذر الاتصال بالخادم لتحديث قوائم الاختيار؛ قد تكون القوائم غير محدثة."
                                )
                            }
                        }
                        failedLookup != null -> {
                            _uiState.update {
                                it.copy(
                                    isRefreshing = false,
                                    isOfflineCached = false,
                                    isServerVerified = false,
                                    errorMessage = failedLookup.message ?: "حدث خطأ أثناء تحديث قوائم الاختيار."
                                )
                            }
                        }
                        else -> {
                            _uiState.update {
                                it.copy(
                                    isRefreshing = false,
                                    isOfflineCached = false,
                                    isServerVerified = true
                                )
                            }
                        }
                    }
                }
            }
        }
        refreshJob = activeJob
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setMonthFilter(month: Int?) {
        _uiState.update { it.copy(selectedMonthFilter = month) }
    }

    fun setYearFilter(year: Int?) {
        _uiState.update { it.copy(selectedYearFilter = year) }
    }

    fun setAdministrationFilter(adminId: String?) {
        if (currentUser.role != UserRole.GENERAL_ADMIN) return
        val cleanAdmin = adminId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        _uiState.update { current ->
            val scopedSchools = computeScopedSchools(cleanAdmin)
            val keptSchoolFilter = current.selectedSchoolFilter?.takeIf { schoolId ->
                scopedSchools.isEmpty() || scopedSchools.any { it.schoolId == schoolId }
            }
            val filterable = computeFilterableSupervisors(
                supervisors = allDirectorySupervisors,
                selectedAdmin = cleanAdmin,
                selectedSchool = keptSchoolFilter
            )
            val keptSupervisorFilter = current.selectedSupervisorFilter?.takeIf { supId ->
                allDirectorySupervisors.isEmpty() || filterable.any { it.employeeId == supId }
            }
            current.copy(
                selectedAdministrationFilter = cleanAdmin,
                selectedSchoolFilter = keptSchoolFilter,
                schools = scopedSchools,
                selectedSupervisorFilter = keptSupervisorFilter,
                filterableSupervisors = filterable,
                isServerVerified = false
            )
        }
        observePlans()
        refresh()
    }

    fun setSupervisorFilter(supervisorId: String?) {
        if (currentUser.role.isAnySupervisor) return
        val cleanSup = supervisorId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val state = _uiState.value
        if (cleanSup != null && allDirectorySupervisors.isNotEmpty()) {
            val allowed = state.filterableSupervisors.any { it.employeeId == cleanSup }
            if (!allowed) {
                _uiState.update {
                    it.copy(errorMessage = "لا يمكن التصفية بموجه خارج نطاق الإدارة أو الصلاحيات المعتمدة.")
                }
                return
            }
        }
        _uiState.update {
            it.copy(
                selectedSupervisorFilter = cleanSup,
                isServerVerified = false,
                errorMessage = null
            )
        }
        observePlans()
        refresh()
    }

    fun setSchoolFilter(schoolId: String?) {
        if (_uiState.value.isAccessDenied) return
        val cleanSchool = schoolId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanSchool != null && allScopedSchools.isNotEmpty()) {
            val allowedSchool = computeScopedSchools(_uiState.value.selectedAdministrationFilter)
                .any { it.schoolId == cleanSchool }
            if (!allowedSchool) {
                _uiState.update {
                    it.copy(errorMessage = "المدرسة المحددة خارج نطاق صلاحيات الإدارة الحالية.")
                }
                return
            }
        }
        _uiState.update { current ->
            val filterable = computeFilterableSupervisors(
                supervisors = allDirectorySupervisors,
                selectedAdmin = current.selectedAdministrationFilter,
                selectedSchool = cleanSchool
            )
            val keptSupervisor = if (currentUser.role.isAnySupervisor) {
                currentUser.employeeId
            } else {
                current.selectedSupervisorFilter?.takeIf { supId ->
                    allDirectorySupervisors.isEmpty() || filterable.any { it.employeeId == supId }
                }
            }
            current.copy(
                selectedSchoolFilter = cleanSchool,
                selectedSupervisorFilter = keptSupervisor,
                filterableSupervisors = filterable,
                errorMessage = null
            )
        }
        observePlans()
    }

    fun setStatusFilter(status: String?) {
        _uiState.update { it.copy(selectedStatusFilter = status) }
    }

    fun selectPlanForDetail(plan: MonthlyPlan?) {
        _uiState.update { it.copy(selectedPlanForDetail = plan) }
    }

    fun navigateToAssignments(plan: MonthlyPlan) {
        observeActivePlanJob?.cancel()
        _uiState.update {
            it.copy(
                activePlanForSubView = plan,
                currentViewMode = PlanViewMode.ASSIGNMENTS,
                selectedPlanForDetail = null
            )
        }
        observeActivePlanJob = viewModelScope.launch {
            observeMonthlyPlanByIdUseCase(plan.planId).collect { latestPlan ->
                if (latestPlan != null) {
                    _uiState.update { current ->
                        if (current.activePlanForSubView?.planId == latestPlan.planId) {
                            current.copy(activePlanForSubView = latestPlan)
                        } else current
                    }
                }
            }
        }
    }

    fun navigateToHistory(plan: MonthlyPlan) {
        if (currentUser.role.isAnySupervisor) {
            _uiState.update { it.copy(errorMessage = "الموجه لا يملك صلاحية الاطلاع على سجل تغييرات الخطط.") }
            return
        }
        observeActivePlanJob?.cancel()
        _uiState.update {
            it.copy(
                activePlanForSubView = plan,
                currentViewMode = PlanViewMode.HISTORY,
                selectedPlanForDetail = null
            )
        }
        observeActivePlanJob = viewModelScope.launch {
            observeMonthlyPlanByIdUseCase(plan.planId).collect { latestPlan ->
                if (latestPlan != null) {
                    _uiState.update { current ->
                        if (current.activePlanForSubView?.planId == latestPlan.planId) {
                            current.copy(activePlanForSubView = latestPlan)
                        } else current
                    }
                }
            }
        }
    }

    fun navigateBackToPlansList() {
        observeActivePlanJob?.cancel()
        observeActivePlanJob = null
        _uiState.update {
            it.copy(
                currentViewMode = PlanViewMode.PLANS_LIST,
                activePlanForSubView = null
            )
        }
    }

    // --- Create Plan Dialog Management ---

    fun openCreateDialog() {
        if (_uiState.value.isAccessDenied) {
            _uiState.update { it.copy(errorMessage = "الحساب الحالي غير مصرح له بإنشاء خطة شهرية.") }
            return
        }
        if (currentUser.role == UserRole.SUPERVISOR) {
            _uiState.update { it.copy(errorMessage = "الموجه لا يملك صلاحية إنشاء خطة شهرية.") }
            return
        }
        if (isGeneralSupervisor) {
            openZoneBuilderDialog()
            return
        }
        val canonicalMonth = PlanDateUtils.currentCanonicalMonth()
        val canonicalYear = PlanDateUtils.currentCanonicalYear()
        val defaultAdmin = if (currentUser.role == UserRole.ADMINISTRATION_MANAGER) {
            currentUser.administrationId
        } else {
            _uiState.value.selectedAdministrationFilter
                ?: _uiState.value.administrations.firstOrNull { it.isActive }?.administrationId
                ?: _uiState.value.administrations.firstOrNull()?.administrationId.orEmpty()
        }
        val generatedPlanId = buildSuggestedPlanId(defaultAdmin, canonicalYear, canonicalMonth)

        _uiState.update {
            it.copy(
                isCreateDialogVisible = true,
                createPlanId = generatedPlanId,
                isCreatePlanIdManuallyEdited = false,
                createPlanMonth = canonicalMonth,
                createPlanYear = canonicalYear,
                createPlanMonthInput = canonicalMonth.toString(),
                createPlanYearInput = canonicalYear.toString(),
                createPlanAdministrationId = defaultAdmin,
                createPlanSupervisorId = _uiState.value.supervisors
                    .firstOrNull { s -> s.administrationId == defaultAdmin && s.isActive && s.isApproved }
                    ?.employeeId.orEmpty(),
                createPlanStatus = MonthlyPlanStatus.DRAFT,
                createPlanAdminNotes = "",
                createFormError = null
            )
        }
    }

    fun closeCreateDialog() {
        _uiState.update {
            it.copy(
                isCreateDialogVisible = false,
                isCreatePlanIdManuallyEdited = false,
                createFormError = null
            )
        }
    }

    fun onCreatePlanIdChange(id: String) {
        val trimmed = id.trim()
        _uiState.update { current ->
            current.copy(
                createPlanId = trimmed,
                isCreatePlanIdManuallyEdited = current.isCreatePlanIdManuallyEdited || trimmed != current.createPlanId,
                createFormError = null
            )
        }
    }

    fun onCreateMonthChange(month: Int) {
        _uiState.update {
            it.copy(
                createPlanMonth = month,
                createPlanMonthInput = month.toString(),
                createFormError = null
            )
        }
    }

    fun onCreateYearChange(year: Int) {
        _uiState.update {
            it.copy(
                createPlanYear = year,
                createPlanYearInput = year.toString(),
                createFormError = null
            )
        }
    }

    fun onCreateMonthInputChange(raw: String) {
        val bounded = raw.take(4)
        val parsed = PlanDateUtils.parseMonthInput(bounded)
        _uiState.update {
            it.copy(
                createPlanMonthInput = bounded,
                createPlanMonth = parsed ?: -1,
                createFormError = null
            )
        }
    }

    fun onCreateYearInputChange(raw: String) {
        val bounded = raw.take(6)
        val parsed = PlanDateUtils.parseYearInput(bounded)
        _uiState.update {
            it.copy(
                createPlanYearInput = bounded,
                createPlanYear = parsed ?: -1,
                createFormError = null
            )
        }
    }

    fun onCreateAdministrationChange(adminId: String) {
        if (currentUser.role != UserRole.GENERAL_ADMIN) return
        _uiState.update { current ->
            val matchingSupervisor = current.supervisors
                .firstOrNull { it.administrationId == adminId && it.isActive && it.isApproved }
                ?.employeeId.orEmpty()
            val updatedPlanId = if (!current.isCreatePlanIdManuallyEdited) {
                val yearForId = current.createPlanYear
                    .takeIf { it in PlanDateUtils.MIN_YEAR..PlanDateUtils.MAX_YEAR }
                    ?: PlanDateUtils.currentCanonicalYear()
                val monthForId = current.createPlanMonth
                    .takeIf { it in PlanDateUtils.MIN_MONTH..PlanDateUtils.MAX_MONTH }
                    ?: PlanDateUtils.currentCanonicalMonth()
                buildSuggestedPlanId(adminId, yearForId, monthForId)
            } else {
                current.createPlanId
            }
            current.copy(
                createPlanId = updatedPlanId,
                createPlanAdministrationId = adminId,
                createPlanSupervisorId = matchingSupervisor,
                createFormError = null
            )
        }
    }

    fun onCreateSupervisorChange(supervisorId: String) {
        _uiState.update { it.copy(createPlanSupervisorId = supervisorId, createFormError = null) }
    }

    fun onCreateStatusChange(status: String) {
        val allowed = if (isGeneralSupervisor) {
            status in PlanValidator.ZONE_SUPERVISOR_ALLOWED_STATUSES
        } else {
            status in PlanValidator.ALLOWED_CREATION_STATUSES
        }
        if (allowed) {
            _uiState.update { it.copy(createPlanStatus = status, createFormError = null) }
        }
    }

    fun onCreateAdminNotesChange(notes: String) {
        if (isGeneralSupervisor) return
        _uiState.update { it.copy(createPlanAdminNotes = notes, createFormError = null) }
    }

    fun submitCreatePlan() {
        if (currentUser.role == UserRole.SUPERVISOR) return
        val state = _uiState.value
        val planId = state.createPlanId.trim()
        val adminId = when (currentUser.role) {
            UserRole.ADMINISTRATION_MANAGER -> currentUser.administrationId
            UserRole.GENERAL_SUPERVISOR -> OrgConstants.MINYA_AZHARI_ZONE_ID
            UserRole.GENERAL_ADMIN -> state.createPlanAdministrationId.trim()
            UserRole.SUPERVISOR -> return
        }
        val supervisorId = if (isGeneralSupervisor) {
            currentUser.employeeId
        } else {
            state.createPlanSupervisorId.trim().lowercase(Locale.ROOT)
        }
        val validatedMonth = PlanDateUtils.parseMonthInput(state.createPlanMonthInput)
            ?.takeIf { it == state.createPlanMonth }
        val validatedYear = PlanDateUtils.parseYearInput(state.createPlanYearInput)
            ?.takeIf { it == state.createPlanYear }

        if (!PlanValidator.isValidId(planId)) {
            _uiState.update { it.copy(createFormError = "معرّف الخطة غير صالح (يجب أن يتكون من 2 إلى 64 حرفًا أو رقمًا).") }
            return
        }
        if (validatedMonth == null) {
            _uiState.update { it.copy(createFormError = "الشهر يجب أن يكون رقمًا صحيحًا بين ${PlanDateUtils.MIN_MONTH} و${PlanDateUtils.MAX_MONTH}.") }
            return
        }
        if (validatedYear == null) {
            _uiState.update { it.copy(createFormError = "السنة يجب أن تكون رقمًا صحيحًا بين ${PlanDateUtils.MIN_YEAR} و${PlanDateUtils.MAX_YEAR}.") }
            return
        }
        val isValidPlanAdmin = if (currentUser.role == UserRole.ADMINISTRATION_MANAGER) {
            PlanValidator.isValidEducationalAdministrationId(adminId)
        } else {
            PlanValidator.isValidNonAllAdministrationId(adminId)
        }
        if (!isValidPlanAdmin) {
            _uiState.update { it.copy(createFormError = "يرجى تحديد إدارة تعليمية أو جهة تنظيمية صالحة.") }
            return
        }
        if (hasMismatchedEmbeddedAdministrationId(planId, adminId, state.administrations)) {
            _uiState.update {
                it.copy(createFormError = "معرّف الخطة يتضمن معرّف إدارة تعليمية أخرى ولا يطابق الإدارة المختارة.")
            }
            return
        }
        if (supervisorId.isBlank()) {
            _uiState.update { it.copy(createFormError = "يرجى اختيار الموجه المكلف بالخطة.") }
            return
        }
        if (!isGeneralSupervisor && state.supervisors.isNotEmpty()) {
            val matchingSup = state.supervisors.firstOrNull {
                it.employeeId == supervisorId && it.isActive && it.isApproved
            }
            if (matchingSup == null || !PlanValidator.canSupervisorBeAssignedToPlan(matchingSup, adminId)) {
                _uiState.update { it.copy(createFormError = "الموجه المحدد غير متاح أو لا يتبع الجهة المختارة للخطة.") }
                return
            }
        }
        if (isGeneralSupervisor && state.createPlanStatus !in PlanValidator.ZONE_SUPERVISOR_ALLOWED_STATUSES) {
            _uiState.update { it.copy(createFormError = "يمكن للموجه العام حفظ الخطة كمسودة أو إرسالها للاعتماد فقط.") }
            return
        }
        if (!isGeneralSupervisor && state.createPlanAdminNotes.length > 500) {
            _uiState.update { it.copy(createFormError = "الملاحظات الإدارية يجب ألا تتجاوز 500 حرف.") }
            return
        }

        val now = System.currentTimeMillis()
        val planToCreate = MonthlyPlan(
            planId = planId,
            month = validatedMonth,
            year = validatedYear,
            administrationId = adminId,
            supervisorId = supervisorId,
            status = state.createPlanStatus,
            version = 1,
            adminNotes = if (isGeneralSupervisor) null else state.createPlanAdminNotes.trim().takeIf { it.isNotEmpty() },
            createdBy = currentUser.employeeId,
            createdAt = now,
            updatedAt = now
        )

        viewModelScope.launch {
            if (!actionMutex.tryLock()) return@launch
            try {
                _uiState.update { it.copy(isCreateSubmitting = true, createFormError = null) }
                val result = createMonthlyPlanUseCase(
                    plan = planToCreate,
                    details = "إنشاء خطة شهرية جديدة لشهر ${planToCreate.month}/${planToCreate.year}"
                )
                if (result.isSuccess) {
                    _uiState.update {
                        it.copy(
                            isCreateDialogVisible = false,
                            isCreateSubmitting = false,
                            successMessage = "تم إنشاء الخطة الشهرية '${planToCreate.planId}' بنجاح."
                        )
                    }
                } else {
                    val ex = result.exceptionOrNull()
                    _uiState.update {
                        it.copy(
                            isCreateSubmitting = false,
                            createFormError = ex?.message ?: "تعذر إنشاء الخطة الشهرية على الخادم."
                        )
                    }
                }
            } finally {
                actionMutex.unlock()
            }
        }
    }

    // --- Edit Plan Dialog Management ---

    fun openEditDialog(plan: MonthlyPlan) {
        if (_uiState.value.isAccessDenied) {
            _uiState.update { it.copy(errorMessage = "الحساب الحالي غير مصرح له بتعديل الخطة الشهرية.") }
            return
        }
        if (currentUser.role == UserRole.SUPERVISOR) {
            _uiState.update { it.copy(errorMessage = "الموجه لا يملك صلاحية تعديل الخطة الشهرية.") }
            return
        }
        if (isGeneralSupervisor) {
            if (plan.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID || plan.supervisorId != currentUser.employeeId) {
                _uiState.update { it.copy(errorMessage = "يمكن للموجه العام تعديل خططه التابعة لمنطقة المنيا الأزهرية فقط.") }
                return
            }
            if (plan.status !in PlanValidator.ZONE_SUPERVISOR_ALLOWED_STATUSES) {
                _uiState.update { it.copy(errorMessage = "لا يمكن للموجه العام تعديل خطة بعد اعتمادها أو إغلاقها.") }
                return
            }
        }
        if (currentUser.role == UserRole.ADMINISTRATION_MANAGER && plan.administrationId != currentUser.administrationId) {
            _uiState.update { it.copy(errorMessage = "لا يمكن تعديل خطة تتبع إدارة أخرى.") }
            return
        }
        if (plan.status == MonthlyPlanStatus.COMPLETED || plan.status == MonthlyPlanStatus.CANCELLED) {
            _uiState.update { it.copy(errorMessage = "لا يمكن تعديل خطة منتهية أو ملغاة.") }
            return
        }

        _uiState.update {
            it.copy(
                isEditDialogVisible = true,
                editingPlan = plan,
                editPlanMonth = plan.month,
                editPlanYear = plan.year,
                editPlanMonthInput = plan.month.toString(),
                editPlanYearInput = plan.year.toString(),
                editPlanSupervisorId = plan.supervisorId,
                editPlanStatus = plan.status,
                editPlanAdminNotes = plan.adminNotes.orEmpty(),
                editFormError = null
            )
        }
    }

    fun closeEditDialog() {
        _uiState.update { it.copy(isEditDialogVisible = false, editingPlan = null, editFormError = null) }
    }

    fun onEditMonthChange(month: Int) {
        _uiState.update {
            it.copy(
                editPlanMonth = month,
                editPlanMonthInput = month.toString(),
                editFormError = null
            )
        }
    }

    fun onEditYearChange(year: Int) {
        _uiState.update {
            it.copy(
                editPlanYear = year,
                editPlanYearInput = year.toString(),
                editFormError = null
            )
        }
    }

    fun onEditMonthInputChange(raw: String) {
        val bounded = raw.take(4)
        val parsed = PlanDateUtils.parseMonthInput(bounded)
        _uiState.update {
            it.copy(
                editPlanMonthInput = bounded,
                editPlanMonth = parsed ?: -1,
                editFormError = null
            )
        }
    }

    fun onEditYearInputChange(raw: String) {
        val bounded = raw.take(6)
        val parsed = PlanDateUtils.parseYearInput(bounded)
        _uiState.update {
            it.copy(
                editPlanYearInput = bounded,
                editPlanYear = parsed ?: -1,
                editFormError = null
            )
        }
    }

    fun onEditSupervisorChange(supervisorId: String) {
        _uiState.update { it.copy(editPlanSupervisorId = supervisorId, editFormError = null) }
    }

    fun onEditStatusChange(status: String) {
        if (isGeneralSupervisor && status in PlanValidator.ZONE_SUPERVISOR_ALLOWED_STATUSES) {
            _uiState.update { it.copy(editPlanStatus = status, editFormError = null) }
        }
    }

    fun onEditAdminNotesChange(notes: String) {
        if (isGeneralSupervisor) return
        _uiState.update { it.copy(editPlanAdminNotes = notes, editFormError = null) }
    }

    fun submitUpdatePlan() {
        if (_uiState.value.isAccessDenied) return
        if (currentUser.role == UserRole.SUPERVISOR) return
        val state = _uiState.value
        val plan = state.editingPlan ?: return
        val supervisorId = if (isGeneralSupervisor) {
            currentUser.employeeId
        } else {
            state.editPlanSupervisorId.trim().lowercase(Locale.ROOT)
        }
        val validatedMonth = PlanDateUtils.parseMonthInput(state.editPlanMonthInput)
            ?.takeIf { it == state.editPlanMonth }
        val validatedYear = PlanDateUtils.parseYearInput(state.editPlanYearInput)
            ?.takeIf { it == state.editPlanYear }

        if (validatedMonth == null) {
            _uiState.update { it.copy(editFormError = "الشهر يجب أن يكون رقمًا صحيحًا بين ${PlanDateUtils.MIN_MONTH} و${PlanDateUtils.MAX_MONTH}.") }
            return
        }
        if (validatedYear == null) {
            _uiState.update { it.copy(editFormError = "السنة يجب أن تكون رقمًا صحيحًا بين ${PlanDateUtils.MIN_YEAR} و${PlanDateUtils.MAX_YEAR}.") }
            return
        }
        if (supervisorId.isBlank()) {
            _uiState.update { it.copy(editFormError = "يرجى تحديد الموجه المكلف بالخطة.") }
            return
        }
        if (!isGeneralSupervisor && state.supervisors.isNotEmpty()) {
            val matchingSup = state.supervisors.firstOrNull {
                it.employeeId == supervisorId && it.isActive && it.isApproved
            }
            if (matchingSup == null || !PlanValidator.canSupervisorBeAssignedToPlan(matchingSup, plan.administrationId)) {
                _uiState.update { it.copy(editFormError = "الموجه المحدد غير متاح أو لا يتبع جهة الخطة.") }
                return
            }
        }
        if (isGeneralSupervisor) {
            if (plan.status !in PlanValidator.ZONE_SUPERVISOR_ALLOWED_STATUSES ||
                state.editPlanStatus !in PlanValidator.ZONE_SUPERVISOR_ALLOWED_STATUSES
            ) {
                _uiState.update { it.copy(editFormError = "يمكن للموجه العام التبديل بين المسودة وإرسال للاعتماد فقط.") }
                return
            }
        } else if (state.editPlanAdminNotes.length > 500) {
            _uiState.update { it.copy(editFormError = "الملاحظات الإدارية يجب ألا تتجاوز 500 حرف.") }
            return
        }

        val updatedPlan = plan.copy(
            month = validatedMonth,
            year = validatedYear,
            supervisorId = supervisorId,
            status = if (isGeneralSupervisor) state.editPlanStatus else plan.status,
            adminNotes = if (isGeneralSupervisor) plan.adminNotes else state.editPlanAdminNotes.trim().takeIf { it.isNotEmpty() },
            updatedAt = System.currentTimeMillis()
        )

        viewModelScope.launch {
            if (!actionMutex.tryLock()) return@launch
            try {
                _uiState.update { it.copy(isEditSubmitting = true, editFormError = null) }
                val result = updateMonthlyPlanUseCase(
                    plan = updatedPlan,
                    expectedVersion = plan.version,
                    details = "تعديل بيانات الخطة الشهرية إلى ${updatedPlan.month}/${updatedPlan.year}"
                )
                if (result.isSuccess) {
                    _uiState.update {
                        it.copy(
                            isEditDialogVisible = false,
                            isEditSubmitting = false,
                            editingPlan = null,
                            successMessage = "تم تحديث الخطة الشهرية بنجاح."
                        )
                    }
                } else {
                    val ex = result.exceptionOrNull()
                    _uiState.update {
                        it.copy(
                            isEditSubmitting = false,
                            editFormError = ex?.message ?: "تعذر تحديث الخطة الشهرية."
                        )
                    }
                }
            } finally {
                actionMutex.unlock()
            }
        }
    }

    // --- Change Status Dialog Management ---

    fun openChangeStatusDialog(plan: MonthlyPlan) {
        if (_uiState.value.isAccessDenied) {
            _uiState.update { it.copy(errorMessage = "الحساب الحالي غير مصرح له بتغيير حالة الخطة الشهرية.") }
            return
        }
        if (currentUser.role.isAnySupervisor) {
            _uiState.update { it.copy(errorMessage = "الموجه لا يملك صلاحية اعتماد أو تغيير حالة الخطة إداريًا.") }
            return
        }
        if (currentUser.role == UserRole.ADMINISTRATION_MANAGER && plan.administrationId != currentUser.administrationId) {
            _uiState.update { it.copy(errorMessage = "لا يمكن تغيير حالة خطة تتبع إدارة أخرى.") }
            return
        }
        if (plan.status == MonthlyPlanStatus.COMPLETED || plan.status == MonthlyPlanStatus.CANCELLED) {
            _uiState.update { it.copy(errorMessage = "لا يمكن تغيير حالة خطة منتهية أو ملغاة.") }
            return
        }

        val initialNotes = plan.adminNotes.orEmpty()
        _uiState.update {
            it.copy(
                isChangeStatusDialogVisible = true,
                statusTargetPlan = plan,
                targetStatus = "",
                statusAdminNotes = initialNotes,
                statusInitialAdminNotes = initialNotes,
                statusFormError = null
            )
        }
    }

    fun closeChangeStatusDialog() {
        _uiState.update {
            it.copy(
                isChangeStatusDialogVisible = false,
                statusTargetPlan = null,
                statusInitialAdminNotes = "",
                statusFormError = null
            )
        }
    }

    fun onTargetStatusSelected(target: String) {
        _uiState.update { it.copy(targetStatus = target, statusFormError = null) }
    }

    fun onStatusAdminNotesChange(notes: String) {
        _uiState.update { it.copy(statusAdminNotes = notes, statusFormError = null) }
    }

    fun submitChangePlanStatus() {
        if (_uiState.value.isAccessDenied) return
        if (currentUser.role.isAnySupervisor) return
        val state = _uiState.value
        val plan = state.statusTargetPlan ?: return
        val target = state.targetStatus

        if (target.isBlank() || target !in MonthlyPlanStatus.ALL) {
            _uiState.update { it.copy(statusFormError = "يرجى اختيار الحالة المستهدفة.") }
            return
        }
        if (!PlanValidator.isValidPlanStatusTransition(plan.status, target)) {
            _uiState.update { it.copy(statusFormError = "الانتقال من ${plan.status} إلى $target غير مسموح به نظاميًا.") }
            return
        }
        if (state.statusAdminNotes.length > 500) {
            _uiState.update { it.copy(statusFormError = "الملاحظات الإدارية يجب ألا تتجاوز 500 حرف.") }
            return
        }

        val trimmedNotes = state.statusAdminNotes.trim()
        val initialTrimmed = state.statusInitialAdminNotes.trim()
        val notesUpdate = when {
            trimmedNotes == initialTrimmed -> AdminNotesUpdate.Unchanged
            trimmedNotes.isEmpty() -> AdminNotesUpdate.Clear
            else -> AdminNotesUpdate.Set(trimmedNotes)
        }

        viewModelScope.launch {
            if (!actionMutex.tryLock()) return@launch
            try {
                _uiState.update { it.copy(isStatusSubmitting = true, statusFormError = null) }
                val result = changeMonthlyPlanStatusUseCase(
                    planId = plan.planId,
                    expectedAdministrationId = plan.administrationId,
                    targetStatus = target,
                    expectedVersion = plan.version,
                    adminNotes = trimmedNotes.takeIf { it.isNotEmpty() },
                    details = "تغيير حالة الخطة الشهرية من ${plan.status} إلى $target",
                    adminNotesUpdate = notesUpdate
                )
                if (result.isSuccess) {
                    _uiState.update {
                        it.copy(
                            isChangeStatusDialogVisible = false,
                            isStatusSubmitting = false,
                            statusTargetPlan = null,
                            statusInitialAdminNotes = "",
                            successMessage = "تم تغيير حالة الخطة الشهرية إلى '$target' بنجاح."
                        )
                    }
                } else {
                    val ex = result.exceptionOrNull()
                    _uiState.update {
                        it.copy(
                            isStatusSubmitting = false,
                            statusFormError = ex?.message ?: "تعذر تغيير حالة الخطة الشهرية."
                        )
                    }
                }
            } finally {
                actionMutex.unlock()
            }
        }
    }

    // --- Multi-Admin Institute Zone Plan Builder (GENERAL_SUPERVISOR) ---

    fun openZoneBuilderDialog() {
        if (_uiState.value.isAccessDenied || !isGeneralSupervisor) return
        val canonicalMonth = PlanDateUtils.currentCanonicalMonth()
        val canonicalYear = PlanDateUtils.currentCanonicalYear()
        val defaultDate = PlanDateUtils.calculateDefaultTargetDateMillis(canonicalYear, canonicalMonth)
        val generatedPlanId = buildSuggestedPlanId(OrgConstants.MINYA_AZHARI_ZONE_ID, canonicalYear, canonicalMonth)
        val activeAdmins = _uiState.value.administrations.filter {
            it.isActive && PlanValidator.isValidEducationalAdministrationId(it.administrationId)
        }
        val activeInstitutes = allScopedSchools.filter {
            it.type == OrgConstants.INSTITUTE_TYPE &&
                it.isActive &&
                PlanValidator.isValidEducationalAdministrationId(it.administrationId)
        }
        val defaultAdmin = activeAdmins.firstOrNull()?.administrationId.orEmpty()
        val defaultSchool = activeInstitutes.firstOrNull {
            it.administrationId == defaultAdmin
        }?.schoolId.orEmpty()

        _uiState.update {
            it.copy(
                isZoneBuilderDialogVisible = true,
                builderPlanId = generatedPlanId,
                builderIsPlanIdManuallyEdited = false,
                builderMonth = canonicalMonth,
                builderYear = canonicalYear,
                builderMonthInput = canonicalMonth.toString(),
                builderYearInput = canonicalYear.toString(),
                builderStatus = MonthlyPlanStatus.DRAFT,
                builderSelectedAdminId = defaultAdmin,
                builderSelectedSchoolId = defaultSchool,
                builderTargetDateMillis = defaultDate,
                builderTargetDateInput = PlanDateUtils.formatDateIso(defaultDate),
                builderDraftItems = emptyList(),
                builderFormError = null,
                isBuilderSubmitting = false,
                builderPlanAlreadyCreated = false,
                isBuilderLoadingLookups = false,
                builderLookupError = null
            )
        }

        if ((activeAdmins.isEmpty() && refreshAdministrationsUseCase != null) ||
            (activeInstitutes.isEmpty() && refreshSchoolsUseCase != null)
        ) {
            refreshBuilderLookups()
        }
    }

    fun refreshBuilderLookups() {
        if (!isGeneralSupervisor || _uiState.value.isAccessDenied) return
        if (refreshAdministrationsUseCase == null && refreshSchoolsUseCase == null) return
        builderRefreshJob?.cancel()
        val job = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBuilderLoadingLookups = true,
                    builderLookupError = null
                )
            }
            val errors = buildList {
                if (refreshAdministrationsUseCase != null) {
                    val adminResult = refreshAdministrationsUseCase.invoke()
                    if (adminResult.isFailure) {
                        add(formatBuilderLookupError(adminResult.exceptionOrNull(), "الإدارات التعليمية"))
                    }
                }
                if (refreshSchoolsUseCase != null) {
                    val schoolResult = refreshSchoolsUseCase.invoke(null)
                    if (schoolResult.isFailure) {
                        add(formatBuilderLookupError(schoolResult.exceptionOrNull(), "المعاهد الأزهرية"))
                    }
                }
            }
            if (coroutineContext[Job]?.isActive == true) {
                _uiState.update {
                    it.copy(
                        isBuilderLoadingLookups = false,
                        builderLookupError = errors.takeIf { list -> list.isNotEmpty() }?.joinToString("\n")
                    )
                }
            }
        }
        builderRefreshJob = job
    }

    private fun formatBuilderLookupError(ex: Throwable?, resourceLabel: String): String {
        return when {
            ex is PlanRemotePermissionException || ex is SecurityException ->
                "ليس لديك صلاحية لتحميل $resourceLabel النشطة."
            PlanFirestoreSupport.isNetworkFailure(ex) ->
                "تعذر الاتصال بالخادم لتحديث $resourceLabel النشطة."
            else -> ex?.message ?: "تعذر تحميل $resourceLabel النشطة."
        }
    }

    fun closeZoneBuilderDialog() {
        if (_uiState.value.isBuilderSubmitting) return
        builderRefreshJob?.cancel()
        _uiState.update {
            it.copy(
                isZoneBuilderDialogVisible = false,
                builderFormError = null,
                builderPlanAlreadyCreated = false,
                isBuilderLoadingLookups = false,
                builderLookupError = null
            )
        }
    }

    fun onBuilderPlanIdChange(id: String) {
        val trimmed = id.trim()
        _uiState.update { current ->
            current.copy(
                builderPlanId = trimmed,
                builderIsPlanIdManuallyEdited = current.builderIsPlanIdManuallyEdited || trimmed != current.builderPlanId,
                builderFormError = null
            )
        }
    }

    fun onBuilderMonthInputChange(raw: String) {
        val bounded = raw.take(4)
        val parsed = PlanDateUtils.parseMonthInput(bounded)
        _uiState.update { current ->
            val nextMonth = parsed ?: -1
            val nextYear = current.builderYear.takeIf { it in PlanDateUtils.MIN_YEAR..PlanDateUtils.MAX_YEAR }
                ?: PlanDateUtils.currentCanonicalYear()
            val updatedPlanId = if (!current.builderIsPlanIdManuallyEdited && parsed != null) {
                buildSuggestedPlanId(OrgConstants.MINYA_AZHARI_ZONE_ID, nextYear, parsed)
            } else {
                current.builderPlanId
            }
            val updatedDate = if (parsed != null && current.builderYear in PlanDateUtils.MIN_YEAR..PlanDateUtils.MAX_YEAR) {
                PlanDateUtils.calculateDefaultTargetDateMillis(current.builderYear, parsed)
            } else current.builderTargetDateMillis
            current.copy(
                builderPlanId = updatedPlanId,
                builderMonthInput = bounded,
                builderMonth = nextMonth,
                builderTargetDateMillis = updatedDate,
                builderTargetDateInput = PlanDateUtils.formatDateIso(updatedDate),
                builderFormError = null
            )
        }
    }

    fun onBuilderYearInputChange(raw: String) {
        val bounded = raw.take(6)
        val parsed = PlanDateUtils.parseYearInput(bounded)
        _uiState.update { current ->
            val nextYear = parsed ?: -1
            val nextMonth = current.builderMonth.takeIf { it in PlanDateUtils.MIN_MONTH..PlanDateUtils.MAX_MONTH }
                ?: PlanDateUtils.currentCanonicalMonth()
            val updatedPlanId = if (!current.builderIsPlanIdManuallyEdited && parsed != null) {
                buildSuggestedPlanId(OrgConstants.MINYA_AZHARI_ZONE_ID, parsed, nextMonth)
            } else {
                current.builderPlanId
            }
            val updatedDate = if (parsed != null && current.builderMonth in PlanDateUtils.MIN_MONTH..PlanDateUtils.MAX_MONTH) {
                PlanDateUtils.calculateDefaultTargetDateMillis(parsed, current.builderMonth)
            } else current.builderTargetDateMillis
            current.copy(
                builderPlanId = updatedPlanId,
                builderYearInput = bounded,
                builderYear = nextYear,
                builderTargetDateMillis = updatedDate,
                builderTargetDateInput = PlanDateUtils.formatDateIso(updatedDate),
                builderFormError = null
            )
        }
    }

    fun onBuilderStatusChange(status: String) {
        if (status in PlanValidator.ZONE_SUPERVISOR_ALLOWED_STATUSES) {
            _uiState.update { it.copy(builderStatus = status, builderFormError = null) }
        }
    }

    fun onBuilderAdminSelected(adminId: String) {
        val cleanAdminId = adminId.trim()
        val isValidAdmin = PlanValidator.isValidEducationalAdministrationId(cleanAdminId) &&
            _uiState.value.administrations.any { it.administrationId == cleanAdminId && it.isActive }
        val firstInstitute = if (isValidAdmin) {
            allScopedSchools.firstOrNull {
                it.administrationId == cleanAdminId &&
                    it.type == OrgConstants.INSTITUTE_TYPE &&
                    it.isActive &&
                    PlanValidator.isValidEducationalAdministrationId(it.administrationId)
            }?.schoolId.orEmpty()
        } else {
            ""
        }
        _uiState.update {
            it.copy(
                builderSelectedAdminId = if (isValidAdmin) cleanAdminId else "",
                builderSelectedSchoolId = firstInstitute,
                builderFormError = null
            )
        }
    }

    fun onBuilderSchoolSelected(schoolId: String) {
        _uiState.update { it.copy(builderSelectedSchoolId = schoolId, builderFormError = null) }
    }

    fun onBuilderTargetDateInputChange(raw: String) {
        val parsed = PlanDateUtils.parseStrictDateToMillis(raw)
        _uiState.update {
            it.copy(
                builderTargetDateInput = raw,
                builderTargetDateMillis = parsed ?: -1L,
                builderFormError = null
            )
        }
    }

    fun addDraftInstituteAssignment() {
        val state = _uiState.value
        val adminId = state.builderSelectedAdminId.trim()
        val schoolId = state.builderSelectedSchoolId.trim()
        val targetDate = state.builderTargetDateMillis
        val month = PlanDateUtils.parseMonthInput(state.builderMonthInput)
        val year = PlanDateUtils.parseYearInput(state.builderYearInput)

        val selectedAdmin = state.administrations.firstOrNull {
            it.administrationId == adminId && it.isActive && PlanValidator.isValidEducationalAdministrationId(it.administrationId)
        }
        if (selectedAdmin == null) {
            _uiState.update { it.copy(builderFormError = "يرجى اختيار إدارة تعليمية نشطة أولًا.") }
            return
        }
        val selectedInstitute = allScopedSchools.firstOrNull {
            it.schoolId == schoolId &&
                it.administrationId == selectedAdmin.administrationId &&
                it.type == OrgConstants.INSTITUTE_TYPE &&
                it.isActive
        }
        if (selectedInstitute == null) {
            _uiState.update { it.copy(builderFormError = "يرجى اختيار معهد أزهري نشط يتبع الإدارة المختارة (المعاهد فقط متاحة).") }
            return
        }
        if (!PlanDateUtils.isValidTargetDateMillis(targetDate)) {
            _uiState.update { it.copy(builderFormError = "التاريخ المستهدف غير صالح (yyyy/MM/dd).") }
            return
        }
        if (month != null && year != null && !PlanDateUtils.isDateInMonthAndYear(targetDate, month, year)) {
            _uiState.update { it.copy(builderFormError = "التاريخ المستهدف يجب أن يقع ضمن شهر ($month/$year) للخطة.") }
            return
        }
        val duplicate = state.builderDraftItems.any {
            it.schoolId == selectedInstitute.schoolId
        }
        if (duplicate) {
            _uiState.update { it.copy(builderFormError = "تمت إضافة هذا المعهد بالفعل ضمن هذه الخطة الشهرية حتى لو اختلف التاريخ المستهدف.") }
            return
        }

        val item = ZoneAssignmentDraft(
            draftKey = "${selectedInstitute.schoolId}_${targetDate}_${state.builderDraftItems.size}",
            administrationId = selectedAdmin.administrationId,
            administrationName = selectedAdmin.name,
            schoolId = selectedInstitute.schoolId,
            schoolName = selectedInstitute.name,
            targetDateMillis = targetDate
        )
        _uiState.update {
            it.copy(
                builderDraftItems = it.builderDraftItems + item,
                builderFormError = null
            )
        }
    }

    fun removeDraftInstituteAssignment(draftKey: String) {
        _uiState.update { current ->
            current.copy(
                builderDraftItems = current.builderDraftItems.filterNot { it.draftKey == draftKey },
                builderFormError = null
            )
        }
    }

    fun submitZoneBuilderPlan() {
        if (!isGeneralSupervisor || _uiState.value.isAccessDenied) return
        val state = _uiState.value
        val planId = state.builderPlanId.trim()
        val validatedMonth = PlanDateUtils.parseMonthInput(state.builderMonthInput)?.takeIf { it == state.builderMonth }
        val validatedYear = PlanDateUtils.parseYearInput(state.builderYearInput)?.takeIf { it == state.builderYear }

        if (!PlanValidator.isValidId(planId)) {
            _uiState.update { it.copy(builderFormError = "معرّف الخطة غير صالح (2 إلى 64 حرفًا أو رقمًا).") }
            return
        }
        if (validatedMonth == null || validatedYear == null) {
            _uiState.update { it.copy(builderFormError = "يرجى إدخال شهر وسنة صالحين للخطة.") }
            return
        }
        if (state.builderStatus !in PlanValidator.ZONE_SUPERVISOR_ALLOWED_STATUSES) {
            _uiState.update { it.copy(builderFormError = "حالة الخطة المسموحة عند الإعداد: مسودة أو بانتظار الاعتماد فقط.") }
            return
        }
        if (state.builderDraftItems.isEmpty()) {
            _uiState.update { it.copy(builderFormError = "يرجى إضافة معهد واحد على الأقل إلى الخطة الشهرية.") }
            return
        }
        val invalidItem = state.builderDraftItems.firstOrNull { draft ->
            !PlanDateUtils.isDateInMonthAndYear(draft.targetDateMillis, validatedMonth, validatedYear) ||
                !PlanValidator.isValidEducationalAdministrationId(draft.administrationId)
        }
        if (invalidItem != null) {
            _uiState.update {
                it.copy(builderFormError = "التكليف للمعهد (${invalidItem.schoolName}) لا يطابق شهر/سنة الخطة أو الإدارة الأصلية.")
            }
            return
        }

        if (state.builderDraftItems.map { it.schoolId }.distinct().size != state.builderDraftItems.size) {
            _uiState.update { it.copy(builderFormError = "لا يمكن تكرار نفس المعهد داخل الخطة الشهرية نفسها حتى لو اختلف التاريخ المستهدف.") }
            return
        }

        val now = System.currentTimeMillis()
        val zonePlan = MonthlyPlan(
            planId = planId,
            month = validatedMonth,
            year = validatedYear,
            administrationId = OrgConstants.MINYA_AZHARI_ZONE_ID,
            supervisorId = currentUser.employeeId,
            status = state.builderStatus,
            version = 1,
            adminNotes = null,
            createdBy = currentUser.employeeId,
            createdAt = now,
            updatedAt = now
        )

        val assignmentsToCreate = state.builderDraftItems.map { draft ->
            val rawId = "asg_${planId}_${draft.schoolId}"
            val safeAsgId = if (rawId.length <= 64 && PlanValidator.isValidId(rawId)) {
                rawId
            } else {
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest("$planId|${draft.schoolId}".toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
                    .take(24)
                "asg_$digest"
            }
            PlanAssignment(
                assignmentId = safeAsgId,
                planId = planId,
                administrationId = draft.administrationId,
                supervisorId = currentUser.employeeId,
                schoolId = draft.schoolId,
                targetDate = draft.targetDateMillis,
                status = PlanAssignmentStatus.UPCOMING,
                version = 1,
                completedVisitId = null,
                updatedAt = now
            )
        }

        viewModelScope.launch {
            if (!actionMutex.tryLock()) return@launch
            try {
                _uiState.update { it.copy(isBuilderSubmitting = true, builderFormError = null) }

                val atomicUseCase = createZonePlanWithAssignmentsUseCase
                if (atomicUseCase == null) {
                    _uiState.update {
                        it.copy(
                            isBuilderSubmitting = false,
                            builderFormError = "خدمة الحفظ الذري للخطة والتكليفات غير متاحة حاليًا؛ لم يتم حفظ أي جزء من الخطة."
                        )
                    }
                    return@launch
                }

                val atomicResult = atomicUseCase(
                    plan = zonePlan,
                    assignments = assignmentsToCreate,
                    details = "إعداد خطة شهرية للموجه العام (${validatedMonth}/${validatedYear}) تشمل ${assignmentsToCreate.size} معهد"
                )
                if (atomicResult.isFailure) {
                    val ex = atomicResult.exceptionOrNull()
                    val isPartial = ex is com.example.data.remote.PartialZonePlanCreationException
                    _uiState.update {
                        it.copy(
                            isBuilderSubmitting = false,
                            builderPlanAlreadyCreated = isPartial,
                            builderFormError = ex?.message ?: "تعذر الحفظ الذري للخطة والتكليفات؛ لم يتم حفظ أي جزء من الخطة."
                        )
                    }
                    return@launch
                }

                _uiState.update {
                    it.copy(
                        isZoneBuilderDialogVisible = false,
                        isBuilderSubmitting = false,
                        builderDraftItems = emptyList(),
                        builderPlanAlreadyCreated = false,
                        successMessage = "تم إعداد الخطة الشهرية '$planId' وربط ${assignmentsToCreate.size} تكليف معهد من إدارات متعددة بشكل ذري بنجاح."
                    )
                }
            } finally {
                actionMutex.unlock()
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, successMessage = null) }
    }

    private fun buildSuggestedPlanId(adminId: String, year: Int, month: Int): String {
        val cleanAdmin = adminId.trim()
        val prefix = if (cleanAdmin.isNotEmpty()) "plan_$cleanAdmin" else "plan"
        return "${prefix}_${year}_${month}_${System.currentTimeMillis() % 10000}"
    }

    private fun hasMismatchedEmbeddedAdministrationId(
        planId: String,
        selectedAdminId: String,
        knownAdministrations: List<Administration>
    ): Boolean {
        val cleanSelected = selectedAdminId.trim()
        val sortedAdmins = knownAdministrations
            .map { it.administrationId.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sortedByDescending { it.length }

        val matchedKnownAdmin = sortedAdmins.firstOrNull { candidate ->
            planId.startsWith("plan_${candidate}_", ignoreCase = true)
        }
        if (matchedKnownAdmin != null &&
            (!matchedKnownAdmin.equals(cleanSelected, ignoreCase = false) ||
                !planId.startsWith("plan_${cleanSelected}_", ignoreCase = false))
        ) {
            return true
        }

        val structuredMatch = STRUCTURED_PLAN_ID_REGEX.matchEntire(planId)
        if (structuredMatch != null) {
            val embeddedAdmin = structuredMatch.groupValues[1]
            return embeddedAdmin != cleanSelected
        }
        return false
    }

    companion object {
        private val STRUCTURED_PLAN_ID_REGEX =
            Regex("^plan_([a-zA-Z0-9_-]+)_(\\d{4})_(\\d{1,2})(?:_[a-zA-Z0-9_-]+)?$")
    }
}
