package com.example.presentation.plans

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.remote.PlanFirestoreSupport
import com.example.data.remote.PlanRemoteNetworkException
import com.example.data.remote.PlanRemotePermissionException
import com.example.domain.model.Administration
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.School
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.usecase.CreatePlanAssignmentUseCase
import com.example.domain.usecase.FetchPlanAssignmentsForPlanUseCase
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.ObserveMonthlyPlanByIdUseCase
import com.example.domain.usecase.ObservePlanAssignmentsUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.UpdatePlanAssignmentUseCase
import com.example.security.PlanDateUtils
import com.example.security.PlanValidator
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

data class PlanAssignmentsUiState(
    val currentUser: User,
    val planId: String,
    val planAdministrationId: String,
    val planSupervisorId: String,
    val planMonth: Int,
    val planYear: Int,
    val planStatus: String,
    val isZonePlan: Boolean = planAdministrationId == OrgConstants.MINYA_AZHARI_ZONE_ID,
    val assignments: List<PlanAssignment> = emptyList(),
    val administrations: List<Administration> = emptyList(),
    val allSchools: List<School> = emptyList(),
    val availableSchools: List<School> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isOfflineCached: Boolean = false,
    val isServerVerified: Boolean = false,
    val isAccessDenied: Boolean = false,
    val searchQuery: String = "",
    val selectedSchoolFilter: String? = null,
    val selectedStatusFilter: String? = null,
    val errorMessage: String? = null,
    val successMessage: String? = null,
    val selectedAssignmentForDetail: PlanAssignment? = null,
    // Create Assignment Dialog
    val isCreateDialogVisible: Boolean = false,
    val createAssignmentId: String = "",
    val createSelectedAdministrationId: String = "",
    val createSchoolId: String = "",
    val createTargetDateMillis: Long = 0L,
    val createTargetDateInput: String = "",
    val createStatus: String = PlanAssignmentStatus.UPCOMING,
    val createFormError: String? = null,
    val isCreateSubmitting: Boolean = false,
    // Edit Assignment Dialog
    val isEditDialogVisible: Boolean = false,
    val editingAssignment: PlanAssignment? = null,
    val editSelectedAdministrationId: String = "",
    val editSchoolId: String = "",
    val editTargetDateMillis: Long = 0L,
    val editTargetDateInput: String = "",
    val editStatus: String = PlanAssignmentStatus.UPCOMING,
    val editFormError: String? = null,
    val isEditSubmitting: Boolean = false
)

class PlanAssignmentsViewModel(
    private val observePlanAssignmentsUseCase: ObservePlanAssignmentsUseCase,
    private val fetchPlanAssignmentsForPlanUseCase: FetchPlanAssignmentsForPlanUseCase,
    private val createPlanAssignmentUseCase: CreatePlanAssignmentUseCase,
    private val updatePlanAssignmentUseCase: UpdatePlanAssignmentUseCase,
    private val getSchoolsUseCase: GetSchoolsUseCase,
    private val currentUser: User,
    val planId: String,
    val planAdministrationId: String,
    val planSupervisorId: String,
    val planMonth: Int,
    val planYear: Int,
    val planStatus: String,
    private val observeMonthlyPlanByIdUseCase: ObserveMonthlyPlanByIdUseCase? = null,
    private val refreshSchoolsUseCase: RefreshSchoolsUseCase? = null,
    private val getAdministrationsUseCase: GetAdministrationsUseCase? = null,
    private val refreshAdministrationsUseCase: RefreshAdministrationsUseCase? = null
) : ViewModel() {

    @Volatile
    private var activeAdministrationId: String = planAdministrationId

    private fun isZonePlanId(adminId: String): Boolean = adminId == OrgConstants.MINYA_AZHARI_ZONE_ID

    private fun canCallerModifyAssignments(): Boolean {
        val state = _uiState.value
        return when (currentUser.role) {
            UserRole.GENERAL_ADMIN -> true
            UserRole.ADMINISTRATION_MANAGER -> activeAdministrationId == currentUser.administrationId
            UserRole.GENERAL_SUPERVISOR ->
                isZonePlanId(activeAdministrationId) &&
                    state.planSupervisorId == currentUser.employeeId &&
                    state.planStatus in PlanValidator.ZONE_SUPERVISOR_ALLOWED_STATUSES
            UserRole.SUPERVISOR -> false
        }
    }

    private fun evaluateAccess(adminId: String, supervisorId: String): Pair<Boolean, String?> {
        return when {
            !currentUser.isActive || !currentUser.isApproved ->
                true to "الحساب الحالي غير نشط أو غير معتمد للوصول إلى تكليفات الخطة."
            currentUser.role == UserRole.GENERAL_ADMIN ->
                false to null
            currentUser.role == UserRole.ADMINISTRATION_MANAGER && adminId != currentUser.administrationId ->
                true to "مدير الإدارة لا يملك صلاحية عرض تكليفات خطة تتبع إدارة تعليمية أخرى."
            currentUser.role == UserRole.SUPERVISOR && adminId != currentUser.administrationId ->
                true to "الموجه لا يملك صلاحية عرض تكليفات إدارة تعليمية أخرى."
            currentUser.role == UserRole.SUPERVISOR && supervisorId != currentUser.employeeId ->
                true to "الموجه لا يملك صلاحية عرض تكليفات خطة موجه آخر."
            currentUser.role == UserRole.GENERAL_SUPERVISOR && adminId != OrgConstants.MINYA_AZHARI_ZONE_ID ->
                true to "الموجه العام يملك صلاحية عرض تكليفات خطط منطقة المنيا الأزهرية فقط."
            currentUser.role == UserRole.GENERAL_SUPERVISOR && supervisorId != currentUser.employeeId ->
                true to "الموجه العام لا يملك صلاحية عرض تكليفات خطة موجه آخر."
            else ->
                false to null
        }
    }

    private val initialAccess = evaluateAccess(planAdministrationId, planSupervisorId)

    @Volatile
    private var isCurrentlyDenied: Boolean = initialAccess.first

    private val accessDeniedMessage: String? = initialAccess.second

    private val _uiState = run {
        val defaultTargetDate = PlanDateUtils.calculateDefaultTargetDateMillis(planYear, planMonth)
        MutableStateFlow(
            PlanAssignmentsUiState(
                currentUser = currentUser,
                planId = planId,
                planAdministrationId = planAdministrationId,
                planSupervisorId = planSupervisorId,
                planMonth = planMonth,
                planYear = planYear,
                planStatus = planStatus,
                isAccessDenied = initialAccess.first,
                errorMessage = initialAccess.second,
                createTargetDateMillis = defaultTargetDate,
                createTargetDateInput = PlanDateUtils.formatDateIso(defaultTargetDate)
            )
        )
    }
    val uiState: StateFlow<PlanAssignmentsUiState> = _uiState.asStateFlow()

    private var observePlanJob: Job? = null
    private var observeAssignmentsJob: Job? = null
    private var observeSchoolsJob: Job? = null
    private var observeAdministrationsJob: Job? = null
    private var refreshJob: Job? = null
    private val actionMutex = Mutex()

    init {
        if (!isCurrentlyDenied) {
            observePlanDetails()
            observeAdministrations()
            observeSchools()
            observeAssignments()
            refresh()
        }
    }

    private fun observePlanDetails() {
        if (isCurrentlyDenied || observeMonthlyPlanByIdUseCase == null) return
        observePlanJob?.cancel()
        observePlanJob = viewModelScope.launch {
            observeMonthlyPlanByIdUseCase(planId).collect { plan ->
                if (plan != null) {
                    applyPlanDetails(plan)
                }
            }
        }
    }

    fun updatePlanDetails(plan: MonthlyPlan) {
        applyPlanDetails(plan)
    }

    private fun applyPlanDetails(plan: MonthlyPlan) {
        if (plan.planId != planId) return
        if (isCurrentlyDenied || _uiState.value.isAccessDenied) return

        val (newDenied, newDeniedMessage) = evaluateAccess(plan.administrationId, plan.supervisorId)
        if (newDenied) {
            isCurrentlyDenied = true
            activeAdministrationId = plan.administrationId
            observeAssignmentsJob?.cancel()
            observeSchoolsJob?.cancel()
            refreshJob?.cancel()
            _uiState.update {
                it.copy(
                    planAdministrationId = plan.administrationId,
                    planStatus = plan.status,
                    planMonth = plan.month,
                    planYear = plan.year,
                    planSupervisorId = plan.supervisorId,
                    isAccessDenied = true,
                    isRefreshing = false,
                    isOfflineCached = false,
                    isServerVerified = false,
                    assignments = emptyList(),
                    allSchools = emptyList(),
                    availableSchools = emptyList(),
                    searchQuery = "",
                    selectedSchoolFilter = null,
                    selectedStatusFilter = null,
                    selectedAssignmentForDetail = null,
                    isCreateDialogVisible = false,
                    createSchoolId = "",
                    createFormError = null,
                    isCreateSubmitting = false,
                    isEditDialogVisible = false,
                    editingAssignment = null,
                    editSchoolId = "",
                    editFormError = null,
                    isEditSubmitting = false,
                    errorMessage = newDeniedMessage ?: "ليس لديك صلاحية للوصول إلى تكليفات هذه الخطة."
                )
            }
            return
        }

        val adminChanged = plan.administrationId != activeAdministrationId
        val isClosed = plan.status == MonthlyPlanStatus.COMPLETED || plan.status == MonthlyPlanStatus.CANCELLED
        if (adminChanged) {
            activeAdministrationId = plan.administrationId
            observeSchoolsJob?.cancel()
            refreshJob?.cancel()
            _uiState.update {
                it.copy(
                    planAdministrationId = plan.administrationId,
                    planStatus = plan.status,
                    planMonth = plan.month,
                    planYear = plan.year,
                    planSupervisorId = plan.supervisorId,
                    isZonePlan = isZonePlanId(plan.administrationId),
                    allSchools = emptyList(),
                    availableSchools = emptyList(),
                    searchQuery = "",
                    selectedSchoolFilter = null,
                    selectedStatusFilter = null,
                    selectedAssignmentForDetail = null,
                    isCreateDialogVisible = false,
                    createSchoolId = "",
                    createFormError = null,
                    isCreateSubmitting = false,
                    isEditDialogVisible = false,
                    editingAssignment = null,
                    editSchoolId = "",
                    editFormError = null,
                    isEditSubmitting = false,
                    isRefreshing = false,
                    isOfflineCached = false,
                    isServerVerified = false,
                    errorMessage = null
                )
            }
            observeAdministrations()
            observeSchools()
            refresh()
        } else {
            _uiState.update { current ->
                current.copy(
                    planAdministrationId = plan.administrationId,
                    planStatus = plan.status,
                    planMonth = plan.month,
                    planYear = plan.year,
                    planSupervisorId = plan.supervisorId,
                    isZonePlan = isZonePlanId(plan.administrationId),
                    isCreateDialogVisible = if (isClosed) false else current.isCreateDialogVisible,
                    isEditDialogVisible = if (isClosed) false else current.isEditDialogVisible
                )
            }
        }
    }

    private fun observeAdministrations() {
        val getAdmins = getAdministrationsUseCase ?: return
        observeAdministrationsJob?.cancel()
        if (isCurrentlyDenied || !isZonePlanId(activeAdministrationId)) return
        observeAdministrationsJob = viewModelScope.launch {
            getAdmins().collect { list ->
                val activeEducationalAdmins = list.filter {
                    it.isActive && it.administrationId != "ALL" && it.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID
                }
                _uiState.update { current ->
                    val defaultAdmin = current.createSelectedAdministrationId
                        .takeIf { id -> activeEducationalAdmins.any { it.administrationId == id } }
                        ?: activeEducationalAdmins.firstOrNull()?.administrationId.orEmpty()
                    current.copy(
                        administrations = activeEducationalAdmins,
                        createSelectedAdministrationId = defaultAdmin
                    )
                }
            }
        }
    }

    private fun observeSchools() {
        if (isCurrentlyDenied) return
        val scopedAdminId = activeAdministrationId
        val zonePlan = isZonePlanId(scopedAdminId)
        observeSchoolsJob?.cancel()
        observeSchoolsJob = viewModelScope.launch {
            getSchoolsUseCase(if (zonePlan) null else scopedAdminId).collect { list ->
                if (scopedAdminId != activeAdministrationId || isCurrentlyDenied) return@collect
                val scopedSchools = list.filter { school ->
                    if (zonePlan) {
                        school.type == OrgConstants.INSTITUTE_TYPE &&
                            PlanValidator.isValidEducationalAdministrationId(school.administrationId)
                    } else {
                        school.administrationId == scopedAdminId
                    }
                }
                _uiState.update { current ->
                    if (current.planAdministrationId != scopedAdminId || current.isAccessDenied) {
                        current
                    } else {
                        val activeList = scopedSchools.filter { s -> s.isActive }
                        val keptSchoolFilter = current.selectedSchoolFilter?.takeIf { filterId ->
                            scopedSchools.isEmpty() || scopedSchools.any { it.schoolId == filterId }
                        }
                        val nextCreateAdmin = if (zonePlan) {
                            current.createSelectedAdministrationId.ifBlank {
                                activeList.firstOrNull()?.administrationId.orEmpty()
                            }
                        } else {
                            scopedAdminId
                        }
                        val nextCreateSchool = if (zonePlan) {
                            current.createSchoolId.takeIf { id ->
                                activeList.any { it.schoolId == id && it.administrationId == nextCreateAdmin }
                            } ?: activeList.firstOrNull { it.administrationId == nextCreateAdmin }?.schoolId.orEmpty()
                        } else {
                            current.createSchoolId
                        }
                        current.copy(
                            allSchools = scopedSchools,
                            availableSchools = activeList,
                            selectedSchoolFilter = keptSchoolFilter,
                            createSelectedAdministrationId = nextCreateAdmin,
                            createSchoolId = nextCreateSchool
                        )
                    }
                }
            }
        }
    }

    private fun observeAssignments() {
        if (isCurrentlyDenied) return
        observeAssignmentsJob?.cancel()
        observeAssignmentsJob = viewModelScope.launch {
            observePlanAssignmentsUseCase(planId = planId).collect { list ->
                _uiState.update { it.copy(assignments = list) }
            }
        }
    }

    fun refresh() {
        if (isCurrentlyDenied || _uiState.value.isAccessDenied) return
        val refreshAdminId = activeAdministrationId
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
            val result = fetchPlanAssignmentsForPlanUseCase(planId)
            val resultError = result.exceptionOrNull()
            val isAssignmentPermissionError =
                resultError is PlanRemotePermissionException || resultError is SecurityException
            val schoolsResult = if (isAssignmentPermissionError) {
                null
            } else {
                if (isZonePlanId(refreshAdminId)) {
                    refreshAdministrationsUseCase?.invoke()
                    refreshSchoolsUseCase?.invoke(null)
                } else {
                    refreshSchoolsUseCase?.invoke(refreshAdminId)
                }
            }

            if (coroutineContext[Job]?.isActive == true &&
                refreshAdminId == activeAdministrationId &&
                !isCurrentlyDenied
            ) {
                if (result.isFailure) {
                    if (isAssignmentPermissionError) {
                        isCurrentlyDenied = true
                        observePlanJob?.cancel()
                        observeAssignmentsJob?.cancel()
                        observeSchoolsJob?.cancel()
                        _uiState.update {
                            it.copy(
                                isRefreshing = false,
                                isOfflineCached = false,
                                isServerVerified = false,
                                isAccessDenied = true,
                                assignments = emptyList(),
                                allSchools = emptyList(),
                                availableSchools = emptyList(),
                                selectedAssignmentForDetail = null,
                                isCreateDialogVisible = false,
                                isEditDialogVisible = false,
                                errorMessage = resultError.message ?: "ليس لديك صلاحية لتحديث هذه التكليفات."
                            )
                        }
                    } else {
                        val isNetwork = PlanFirestoreSupport.isNetworkFailure(resultError)
                        val msg = when {
                            isNetwork -> "تعذر الاتصال بالخادم؛ يتم عرض التكليفات المحفوظة محليًا (غير محدثة من الخادم)."
                            else -> resultError?.message ?: "حدث خطأ أثناء تحديث التكليفات من الخادم."
                        }
                        _uiState.update {
                            it.copy(
                                isRefreshing = false,
                                isOfflineCached = isNetwork,
                                isServerVerified = false,
                                errorMessage = msg
                            )
                        }
                    }
                } else {
                    val schoolsError = schoolsResult?.exceptionOrNull()
                    if (schoolsError is PlanRemotePermissionException || schoolsError is SecurityException) {
                        isCurrentlyDenied = true
                        observePlanJob?.cancel()
                        observeAssignmentsJob?.cancel()
                        observeSchoolsJob?.cancel()
                        _uiState.update {
                            it.copy(
                                isRefreshing = false,
                                isOfflineCached = false,
                                isServerVerified = false,
                                isAccessDenied = true,
                                assignments = emptyList(),
                                allSchools = emptyList(),
                                availableSchools = emptyList(),
                                selectedAssignmentForDetail = null,
                                isCreateDialogVisible = false,
                                isEditDialogVisible = false,
                                errorMessage = schoolsError.message ?: "ليس لديك صلاحية للوصول إلى مدارس هذه الخطة."
                            )
                        }
                    } else if (schoolsError != null && PlanFirestoreSupport.isNetworkFailure(schoolsError)) {
                        _uiState.update {
                            it.copy(
                                isRefreshing = false,
                                isOfflineCached = true,
                                isServerVerified = false,
                                errorMessage = "تم تحديث التكليفات لكن تعذر الاتصال بالخادم لتحديث قائمة المدارس."
                            )
                        }
                    } else if (schoolsError != null) {
                        _uiState.update {
                            it.copy(
                                isRefreshing = false,
                                isOfflineCached = false,
                                isServerVerified = false,
                                errorMessage = schoolsError.message ?: "تعذر تحديث قائمة المدارس من الخادم."
                            )
                        }
                    } else {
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
        refreshJob = activeJob
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setStatusFilter(status: String?) {
        _uiState.update { it.copy(selectedStatusFilter = status) }
    }

    fun setSchoolFilter(schoolId: String?) {
        if (isCurrentlyDenied || _uiState.value.isAccessDenied) return
        val cleanSchoolId = schoolId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanSchoolId != null && _uiState.value.allSchools.isNotEmpty() &&
            _uiState.value.allSchools.none { it.schoolId == cleanSchoolId }
        ) {
            _uiState.update { it.copy(errorMessage = "المدرسة المحددة خارج نطاق الإدارة التعليمية لهذه الخطة.") }
            return
        }
        _uiState.update { it.copy(selectedSchoolFilter = cleanSchoolId, errorMessage = null) }
    }

    fun selectAssignmentForDetail(assignment: PlanAssignment?) {
        _uiState.update { it.copy(selectedAssignmentForDetail = assignment) }
    }

    // --- Create Assignment Dialog ---

    fun openCreateDialog() {
        if (_uiState.value.isAccessDenied) {
            _uiState.update { it.copy(errorMessage = accessDeniedMessage ?: "ليس لديك صلاحية للوصول إلى التكليفات.") }
            return
        }
        if (!canCallerModifyAssignments()) {
            val msg = if (currentUser.role == UserRole.GENERAL_SUPERVISOR) {
                "لا يمكن تعديل تكليفات الخطة بعد اعتمادها أو إغلاقها."
            } else {
                "الموجه لا يملك صلاحية إضافة تكليفات."
            }
            _uiState.update { it.copy(errorMessage = msg) }
            return
        }
        val currentPlanStatus = _uiState.value.planStatus
        if (currentPlanStatus == MonthlyPlanStatus.COMPLETED || currentPlanStatus == MonthlyPlanStatus.CANCELLED) {
            _uiState.update { it.copy(errorMessage = "لا يمكن إضافة تكليفات لخطة منتهية أو ملغاة.") }
            return
        }
        val state = _uiState.value
        val selectedAdmin = if (state.isZonePlan) {
            state.administrations.firstOrNull { it.isActive }?.administrationId
                ?: state.availableSchools.firstOrNull()?.administrationId.orEmpty()
        } else {
            state.planAdministrationId
        }
        val defaultSchool = if (state.isZonePlan) {
            state.availableSchools.firstOrNull { it.administrationId == selectedAdmin }?.schoolId.orEmpty()
        } else {
            state.availableSchools.firstOrNull()?.schoolId.orEmpty()
        }
        val defaultDate = PlanDateUtils.calculateDefaultTargetDateMillis(state.planYear, state.planMonth)
        val generatedAsgId = "asg_${planId}_${System.currentTimeMillis() % 100000}"

        _uiState.update {
            it.copy(
                isCreateDialogVisible = true,
                createAssignmentId = generatedAsgId,
                createSelectedAdministrationId = selectedAdmin,
                createSchoolId = defaultSchool,
                createTargetDateMillis = defaultDate,
                createTargetDateInput = PlanDateUtils.formatDateIso(defaultDate),
                createStatus = PlanAssignmentStatus.UPCOMING,
                createFormError = null
            )
        }
    }

    fun closeCreateDialog() {
        _uiState.update { it.copy(isCreateDialogVisible = false, createFormError = null) }
    }

    fun onCreateAssignmentIdChange(id: String) {
        _uiState.update { it.copy(createAssignmentId = id.trim(), createFormError = null) }
    }

    fun onCreateAdministrationChange(adminId: String) {
        val nextSchool = _uiState.value.availableSchools
            .firstOrNull { it.administrationId == adminId }
            ?.schoolId.orEmpty()
        _uiState.update {
            it.copy(
                createSelectedAdministrationId = adminId,
                createSchoolId = nextSchool,
                createFormError = null
            )
        }
    }

    fun onCreateSchoolIdChange(schoolId: String) {
        _uiState.update { it.copy(createSchoolId = schoolId, createFormError = null) }
    }

    fun onCreateTargetDateChange(dateMillis: Long) {
        _uiState.update {
            it.copy(
                createTargetDateMillis = dateMillis,
                createTargetDateInput = PlanDateUtils.formatDateIso(dateMillis),
                createFormError = null
            )
        }
    }

    fun onCreateTargetDateInputChange(raw: String) {
        val parsed = PlanDateUtils.parseStrictDateToMillis(raw)
        _uiState.update {
            it.copy(
                createTargetDateInput = raw,
                createTargetDateMillis = parsed ?: -1L,
                createFormError = null
            )
        }
    }

    fun onCreateStatusChange(status: String) {
        if (status != PlanAssignmentStatus.COMPLETED && status in PlanAssignmentStatus.ALL) {
            _uiState.update { it.copy(createStatus = status, createFormError = null) }
        }
    }

    fun submitCreateAssignment() {
        if (_uiState.value.isAccessDenied) return
        if (!canCallerModifyAssignments()) return
        val currentPlanStatus = _uiState.value.planStatus
        if (currentPlanStatus == MonthlyPlanStatus.COMPLETED || currentPlanStatus == MonthlyPlanStatus.CANCELLED) {
            _uiState.update { it.copy(createFormError = "لا يمكن إضافة تكليفات لخطة منتهية أو ملغاة.") }
            return
        }
        val state = _uiState.value
        val asgId = state.createAssignmentId.trim()
        val schoolId = state.createSchoolId.trim()
        val targetDate = state.createTargetDateMillis
        val selectedSchool = state.availableSchools.firstOrNull { it.schoolId == schoolId }

        if (!PlanValidator.isValidId(asgId)) {
            _uiState.update { it.copy(createFormError = "معرّف التكليف غير صالح.") }
            return
        }
        if (schoolId.isBlank()) {
            _uiState.update { it.copy(createFormError = if (state.isZonePlan) "يرجى اختيار المعهد الأزهري للتكليف." else "يرجى اختيار مدرسة أو معهد للتكليف.") }
            return
        }
        if (state.isZonePlan) {
            if (selectedSchool == null ||
                selectedSchool.type != OrgConstants.INSTITUTE_TYPE ||
                selectedSchool.administrationId != state.createSelectedAdministrationId ||
                !PlanValidator.isValidEducationalAdministrationId(selectedSchool.administrationId)
            ) {
                _uiState.update { it.copy(createFormError = "المعهد المحدد غير متاح أو لا يتبع الإدارة التعليمية المختارة.") }
                return
            }
        } else if (state.availableSchools.isNotEmpty() && selectedSchool == null) {
            _uiState.update { it.copy(createFormError = "المدرسة المحددة غير متاحة أو غير نشطة ضمن هذه الإدارة.") }
            return
        }
        if (!PlanDateUtils.isValidTargetDateMillis(targetDate)) {
            _uiState.update { it.copy(createFormError = "يرجى تحديد تاريخ مستهدف صالح بصيغة yyyy/MM/dd.") }
            return
        }
        if (state.createStatus == PlanAssignmentStatus.COMPLETED) {
            _uiState.update { it.copy(createFormError = "لا يمكن إنشاء تكليف بحالة مكتمل مباشرة (تتم فقط عبر اعتماد الزيارة).") }
            return
        }

        val duplicate = state.createStatus != PlanAssignmentStatus.EXEMPTED && state.assignments.any {
            it.schoolId == schoolId &&
                it.status != PlanAssignmentStatus.EXEMPTED &&
                PlanDateUtils.isSameCalendarDay(it.targetDate, targetDate)
        }
        if (duplicate) {
            _uiState.update { it.copy(createFormError = "يوجد تكليف مسجل بالفعل لهذه المدرسة في نفس التاريخ ضمن هذه الخطة.") }
            return
        }

        val resolvedAdminId = if (state.isZonePlan) {
            selectedSchool?.administrationId ?: state.createSelectedAdministrationId
        } else {
            state.planAdministrationId
        }

        val assignmentToCreate = PlanAssignment(
            assignmentId = asgId,
            planId = planId,
            administrationId = resolvedAdminId,
            supervisorId = state.planSupervisorId,
            schoolId = schoolId,
            targetDate = targetDate,
            status = state.createStatus,
            version = 1,
            completedVisitId = null,
            updatedAt = System.currentTimeMillis()
        )

        viewModelScope.launch {
            if (!actionMutex.tryLock()) return@launch
            try {
                _uiState.update { it.copy(isCreateSubmitting = true, createFormError = null) }
                val result = createPlanAssignmentUseCase(
                    assignment = assignmentToCreate,
                    details = "إضافة تكليف زيارة للمدرسة '$schoolId' إلى الخطة '$planId'"
                )
                if (result.isSuccess) {
                    _uiState.update {
                        it.copy(
                            isCreateDialogVisible = false,
                            isCreateSubmitting = false,
                            successMessage = "تم إضافة التكليف بنجاح."
                        )
                    }
                } else {
                    val ex = result.exceptionOrNull()
                    _uiState.update {
                        it.copy(
                            isCreateSubmitting = false,
                            createFormError = ex?.message ?: "تعذر إضافة التكليف على الخادم."
                        )
                    }
                }
            } finally {
                actionMutex.unlock()
            }
        }
    }

    // --- Edit Assignment Dialog ---

    fun openEditDialog(assignment: PlanAssignment) {
        if (_uiState.value.isAccessDenied) {
            _uiState.update { it.copy(errorMessage = accessDeniedMessage ?: "ليس لديك صلاحية للوصول إلى التكليفات.") }
            return
        }
        if (!canCallerModifyAssignments()) {
            val msg = if (currentUser.role == UserRole.GENERAL_SUPERVISOR) {
                "لا يمكن تعديل تكليفات الخطة بعد اعتمادها أو إغلاقها."
            } else {
                "الموجه لا يملك صلاحية تعديل التكليفات."
            }
            _uiState.update { it.copy(errorMessage = msg) }
            return
        }
        if (assignment.status == PlanAssignmentStatus.COMPLETED) {
            _uiState.update { it.copy(errorMessage = "لا يمكن تعديل تكليف مكتمل (COMPLETED).") }
            return
        }
        val currentPlanStatus = _uiState.value.planStatus
        if (currentPlanStatus == MonthlyPlanStatus.COMPLETED || currentPlanStatus == MonthlyPlanStatus.CANCELLED) {
            _uiState.update { it.copy(errorMessage = "لا يمكن تعديل تكليفات خطة منتهية أو ملغاة.") }
            return
        }
        val asgAdminId = assignment.administrationId?.takeIf { it.isNotBlank() }
            ?: _uiState.value.allSchools.firstOrNull { it.schoolId == assignment.schoolId }?.administrationId.orEmpty()

        _uiState.update {
            it.copy(
                isEditDialogVisible = true,
                editingAssignment = assignment,
                editSelectedAdministrationId = asgAdminId,
                editSchoolId = assignment.schoolId,
                editTargetDateMillis = assignment.targetDate,
                editTargetDateInput = PlanDateUtils.formatDateIso(assignment.targetDate),
                editStatus = assignment.status,
                editFormError = null
            )
        }
    }

    fun closeEditDialog() {
        _uiState.update { it.copy(isEditDialogVisible = false, editingAssignment = null, editFormError = null) }
    }

    fun onEditAdministrationChange(adminId: String) {
        val nextSchool = _uiState.value.availableSchools
            .firstOrNull { it.administrationId == adminId }
            ?.schoolId.orEmpty()
        _uiState.update {
            it.copy(
                editSelectedAdministrationId = adminId,
                editSchoolId = nextSchool,
                editFormError = null
            )
        }
    }

    fun onEditSchoolIdChange(schoolId: String) {
        _uiState.update { it.copy(editSchoolId = schoolId, editFormError = null) }
    }

    fun onEditTargetDateChange(dateMillis: Long) {
        _uiState.update {
            it.copy(
                editTargetDateMillis = dateMillis,
                editTargetDateInput = PlanDateUtils.formatDateIso(dateMillis),
                editFormError = null
            )
        }
    }

    fun onEditTargetDateInputChange(raw: String) {
        val parsed = PlanDateUtils.parseStrictDateToMillis(raw)
        _uiState.update {
            it.copy(
                editTargetDateInput = raw,
                editTargetDateMillis = parsed ?: -1L,
                editFormError = null
            )
        }
    }

    fun onEditStatusChange(status: String) {
        if (status != PlanAssignmentStatus.COMPLETED && status in PlanAssignmentStatus.ALL) {
            _uiState.update { it.copy(editStatus = status, editFormError = null) }
        }
    }

    fun submitUpdateAssignment() {
        if (_uiState.value.isAccessDenied) return
        if (!canCallerModifyAssignments()) return
        val currentPlanStatus = _uiState.value.planStatus
        if (currentPlanStatus == MonthlyPlanStatus.COMPLETED || currentPlanStatus == MonthlyPlanStatus.CANCELLED) {
            _uiState.update { it.copy(editFormError = "لا يمكن تعديل تكليفات خطة منتهية أو ملغاة.") }
            return
        }
        val state = _uiState.value
        val assignment = state.editingAssignment ?: return
        val schoolId = state.editSchoolId.trim()
        val targetDate = state.editTargetDateMillis
        val selectedSchool = state.availableSchools.firstOrNull { it.schoolId == schoolId }

        if (assignment.status == PlanAssignmentStatus.COMPLETED) {
            _uiState.update { it.copy(editFormError = "لا يمكن تعديل تكليف مكتمل (COMPLETED).") }
            return
        }
        if (schoolId.isBlank()) {
            _uiState.update { it.copy(editFormError = "يرجى تحديد مدرسة أو معهد صالح.") }
            return
        }
        if (state.isZonePlan) {
            if (selectedSchool == null ||
                selectedSchool.type != OrgConstants.INSTITUTE_TYPE ||
                selectedSchool.administrationId != state.editSelectedAdministrationId ||
                !PlanValidator.isValidEducationalAdministrationId(selectedSchool.administrationId)
            ) {
                _uiState.update { it.copy(editFormError = "المعهد المحدد غير متاح أو لا يتبع الإدارة التعليمية المختارة.") }
                return
            }
        } else if (state.availableSchools.isNotEmpty() && selectedSchool == null) {
            _uiState.update { it.copy(editFormError = "المدرسة المحددة غير متاحة أو غير نشطة ضمن هذه الإدارة.") }
            return
        }
        if (!PlanDateUtils.isValidTargetDateMillis(targetDate)) {
            _uiState.update { it.copy(editFormError = "التاريخ المستهدف غير صالح؛ يرجى إدخال تاريخ تقويمي صحيح بصيغة yyyy/MM/dd.") }
            return
        }
        if (state.editStatus == PlanAssignmentStatus.COMPLETED) {
            _uiState.update { it.copy(editFormError = "لا يمكن تحويل التكليف إلى مكتمل مباشرة عبر التعديل.") }
            return
        }

        val duplicate = state.editStatus != PlanAssignmentStatus.EXEMPTED && state.assignments.any {
            it.assignmentId != assignment.assignmentId &&
                it.schoolId == schoolId &&
                it.status != PlanAssignmentStatus.EXEMPTED &&
                PlanDateUtils.isSameCalendarDay(it.targetDate, targetDate)
        }
        if (duplicate) {
            _uiState.update { it.copy(editFormError = "يوجد تكليف آخر مسجل بالفعل لهذه المدرسة في نفس التاريخ ضمن هذه الخطة.") }
            return
        }

        val resolvedAdminId = if (state.isZonePlan) {
            selectedSchool?.administrationId ?: state.editSelectedAdministrationId
        } else {
            assignment.administrationId
        }

        val updatedAssignment = assignment.copy(
            administrationId = resolvedAdminId,
            schoolId = schoolId,
            targetDate = targetDate,
            status = state.editStatus,
            updatedAt = System.currentTimeMillis()
        )

        viewModelScope.launch {
            if (!actionMutex.tryLock()) return@launch
            try {
                _uiState.update { it.copy(isEditSubmitting = true, editFormError = null) }
                val result = updatePlanAssignmentUseCase(
                    assignment = updatedAssignment,
                    expectedVersion = assignment.version ?: 1,
                    details = "تعديل بيانات التكليف للمدرسة '$schoolId' إلى ${PlanDateUtils.formatDateIso(targetDate)}"
                )
                if (result.isSuccess) {
                    _uiState.update {
                        it.copy(
                            isEditDialogVisible = false,
                            isEditSubmitting = false,
                            editingAssignment = null,
                            successMessage = "تم تحديث التكليف بنجاح."
                        )
                    }
                } else {
                    val ex = result.exceptionOrNull()
                    _uiState.update {
                        it.copy(
                            isEditSubmitting = false,
                            editFormError = ex?.message ?: "تعذر تحديث بيانات التكليف."
                        )
                    }
                }
            } finally {
                actionMutex.unlock()
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, successMessage = null) }
    }
}
