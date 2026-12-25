package com.example.presentation.supervisor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.location.DeviceLocationProvider
import com.example.data.location.LocationAcquisitionResult
import com.example.data.remote.PlanRemoteNetworkException
import com.example.data.remote.PlanRemotePermissionException
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.School
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitApproval
import com.example.domain.model.VisitApprovalDecision
import com.example.domain.model.VisitStatus
import com.example.domain.model.VisitSyncStatus
import com.example.domain.model.isAnySupervisor
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.SaveVisitResult
import com.example.domain.repository.SupervisionRepository
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.ObserveMonthlyPlansUseCase
import com.example.domain.usecase.ObservePlanAssignmentsUseCase
import com.example.domain.usecase.RefreshMonthlyPlansUseCase
import com.example.domain.usecase.RefreshPlanAssignmentsUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.RefreshVisitsUseCase
import com.example.domain.usecase.SaveVisitUseCase
import com.example.domain.usecase.SyncPendingVisitsUseCase
import com.example.security.PlanValidator
import com.example.security.VisitValidator
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.util.UUID

data class SupervisorVisitsUiState(
    val currentUser: User,
    val visits: List<Visit> = emptyList(),
    val eligibleAssignments: List<PlanAssignment> = emptyList(),
    val schoolsById: Map<String, School> = emptyMap(),
    val plansById: Map<String, MonthlyPlan> = emptyMap(),
    val isAccessDenied: Boolean = false,
    val isRefreshing: Boolean = false,
    val isSyncing: Boolean = false,
    val isTrustedServerTimeSupported: Boolean = false,
    val errorMessage: String? = null,
    val isRefreshError: Boolean = false,
    val successMessage: String? = null,
    val syncStatusMessage: String? = null,
    // Record visit dialog
    val isRecordDialogVisible: Boolean = false,
    val selectedAssignmentId: String = "",
    val notesInput: String = "",
    val isExempted: Boolean = false,
    val isCapturingLocation: Boolean = false,
    val capturedLatitude: Double? = null,
    val capturedLongitude: Double? = null,
    val capturedAccuracyMeters: Float? = null,
    val locationErrorMessage: String? = null,
    val formErrorMessage: String? = null,
    val isSubmitting: Boolean = false,
    // Permission state
    val showPermissionRationale: Boolean = false,
    val isPermissionDenied: Boolean = false,
    val isPermissionPermanentlyDenied: Boolean = false,
    // Detail modal
    val selectedVisitForDetail: Visit? = null,
    val visitApprovalsByVisitId: Map<String, VisitApproval> = emptyMap()
)

class SupervisorVisitsViewModel(
    private val supervisionRepository: SupervisionRepository,
    private val observeMonthlyPlansUseCase: ObserveMonthlyPlansUseCase,
    private val observePlanAssignmentsUseCase: ObservePlanAssignmentsUseCase,
    private val getSchoolsUseCase: GetSchoolsUseCase,
    private val saveVisitUseCase: SaveVisitUseCase,
    private val syncPendingVisitsUseCase: SyncPendingVisitsUseCase,
    private val deviceLocationProvider: DeviceLocationProvider,
    private val authSessionProvider: AuthSessionProvider,
    private val currentUser: User,
    private val refreshMonthlyPlansUseCase: RefreshMonthlyPlansUseCase? = null,
    private val refreshPlanAssignmentsUseCase: RefreshPlanAssignmentsUseCase? = null,
    private val refreshSchoolsUseCase: RefreshSchoolsUseCase? = null,
    private val refreshVisitsUseCase: RefreshVisitsUseCase? = null
) : ViewModel() {

    private val isGeneralSupervisor = currentUser.role == UserRole.GENERAL_SUPERVISOR
    private val accessDenied = !currentUser.role.isAnySupervisor ||
        !currentUser.isActive ||
        !currentUser.isApproved

    private val _uiState = MutableStateFlow(
        SupervisorVisitsUiState(
            currentUser = currentUser,
            isAccessDenied = accessDenied,
            isTrustedServerTimeSupported = syncPendingVisitsUseCase.isTrustedServerTimeSupported(),
            errorMessage = if (accessDenied) {
                "الحساب الحالي غير نشط أو غير معتمد أو لا يملك صلاحية موجه لتسجيل الزيارات."
            } else null
        )
    )
    val uiState: StateFlow<SupervisorVisitsUiState> = _uiState.asStateFlow()

    private var allPlans: List<MonthlyPlan> = emptyList()
    private var allAssignments: List<PlanAssignment> = emptyList()
    private var allVisits: List<Visit> = emptyList()
    private var allApprovals: List<VisitApproval> = emptyList()
    private var observeVisitsJob: Job? = null
    private var observeApprovalsJob: Job? = null
    private var observePlansJob: Job? = null
    private var observeAssignmentsJob: Job? = null
    private var observeSchoolsJob: Job? = null
    private val actionMutex = Mutex()

    init {
        if (!accessDenied) {
            observeVisits()
            observeVisitApprovals()
            observePlans()
            observeAssignments()
            observeSchools()
            refreshData()
        }
    }

    private fun observeVisits() {
        observeVisitsJob?.cancel()
        observeVisitsJob = viewModelScope.launch {
            supervisionRepository.getVisits().collect { list ->
                val scopedVisits = list.filter {
                    if (isGeneralSupervisor) {
                        it.employeeId == currentUser.employeeId &&
                            PlanValidator.isValidEducationalAdministrationId(it.administrationId)
                    } else {
                        it.administrationId == currentUser.administrationId &&
                            it.employeeId == currentUser.employeeId
                    }
                }
                allVisits = scopedVisits
                _uiState.update { it.copy(visits = scopedVisits) }
                recomputeEligibleAssignments()
            }
        }
    }

    private fun observeVisitApprovals() {
        observeApprovalsJob?.cancel()
        observeApprovalsJob = viewModelScope.launch {
            supervisionRepository.observeVisitApprovals().collect { list ->
                val scopedApprovals = list.filter {
                    if (isGeneralSupervisor) {
                        it.supervisorId.equals(currentUser.employeeId, ignoreCase = true) &&
                            PlanValidator.isValidEducationalAdministrationId(it.administrationId)
                    } else {
                        it.administrationId == currentUser.administrationId &&
                            it.supervisorId.equals(currentUser.employeeId, ignoreCase = true)
                    }
                }
                allApprovals = scopedApprovals
                val approvalsMap = scopedApprovals.associateBy { it.visitId }
                _uiState.update { it.copy(visitApprovalsByVisitId = approvalsMap) }
                recomputeEligibleAssignments()
            }
        }
    }

    private fun observePlans() {
        observePlansJob?.cancel()
        observePlansJob = viewModelScope.launch {
            observeMonthlyPlansUseCase(
                administrationId = currentUser.administrationId,
                supervisorId = currentUser.employeeId
            ).collect { plans ->
                allPlans = plans
                recomputeEligibleAssignments()
            }
        }
    }

    private fun observeAssignments() {
        observeAssignmentsJob?.cancel()
        observeAssignmentsJob = viewModelScope.launch {
            observePlanAssignmentsUseCase(
                administrationId = if (isGeneralSupervisor) null else currentUser.administrationId,
                supervisorId = currentUser.employeeId
            ).collect { assignments ->
                allAssignments = assignments
                recomputeEligibleAssignments()
            }
        }
    }

    private fun observeSchools() {
        observeSchoolsJob?.cancel()
        observeSchoolsJob = viewModelScope.launch {
            getSchoolsUseCase(if (isGeneralSupervisor) null else currentUser.administrationId).collect { schools ->
                val map = schools
                    .filter {
                        if (isGeneralSupervisor) {
                            it.type == OrgConstants.INSTITUTE_TYPE && it.isActive
                        } else {
                            it.administrationId == currentUser.administrationId
                        }
                    }
                    .associateBy { it.schoolId }
                _uiState.update { it.copy(schoolsById = map) }
            }
        }
    }

    private fun isAuthorizedApproverRecord(approval: VisitApproval): Boolean {
        return approval.approvedByRole in VALID_APPROVER_ROLES &&
            approval.approvedBy.isNotBlank() &&
            approval.approvedByUid.isNotBlank()
    }

    private fun getAssignmentEligibilityErrorMessage(assignment: PlanAssignment): String? {
        val adminMatches = if (isGeneralSupervisor) {
            assignment.administrationId?.let { PlanValidator.isValidEducationalAdministrationId(it) } == true
        } else {
            assignment.administrationId == null || assignment.administrationId == currentUser.administrationId
        }
        val supMatches = assignment.supervisorId == null || assignment.supervisorId == currentUser.employeeId
        if (!adminMatches || !supMatches) {
            return "هذا التكليف لا يتبع الموجه أو الإدارة التعليمية الحالية."
        }
        if (isGeneralSupervisor) {
            val loadedSchool = _uiState.value.schoolsById[assignment.schoolId]
            if (loadedSchool != null && (loadedSchool.type != OrgConstants.INSTITUTE_TYPE || !loadedSchool.isActive)) {
                return "الموجه العام يزور المعاهد النشطة فقط."
            }
        }

        val plansById = allPlans.associateBy { it.planId }
        val parentPlan = plansById[assignment.planId]
        if (parentPlan != null &&
            (parentPlan.status == MonthlyPlanStatus.CANCELLED || parentPlan.status == MonthlyPlanStatus.COMPLETED)
        ) {
            return "الخطة الشهرية المرتبطة بهذا التكليف مغلقة أو ملغاة ولا يمكن تسجيل زيارة جديدة."
        }

        val hasApprovedDecision = assignment.status == PlanAssignmentStatus.COMPLETED ||
            allApprovals.any { approval ->
                approval.assignmentId == assignment.assignmentId &&
                    approval.decision == VisitApprovalDecision.APPROVED &&
                    isAuthorizedApproverRecord(approval)
            }
        if (hasApprovedDecision) {
            return "تم اعتماد زيارة سابقة لهذا التكليف بالفعل، وأُغلق التكليف نهائيًا ولا يمكن تسجيل زيارة جديدة."
        }

        if (!VisitValidator.isAssignmentEligibleForVisit(assignment.status)) {
            return "لا يمكن تسجيل زيارة لهذا التكليف لأنه غير مفتوح للتسجيل حاليًا."
        }

        val visitsForAssignment = allVisits.filter { it.assignmentId == assignment.assignmentId }
        for (existingVisit in visitsForAssignment) {
            val approval = allApprovals.firstOrNull {
                it.visitId == existingVisit.visitId &&
                    it.assignmentId == assignment.assignmentId &&
                    isAuthorizedApproverRecord(it)
            }
            if (approval?.decision == VisitApprovalDecision.APPROVED || existingVisit.status == VisitStatus.APPROVED) {
                return "تم اعتماد زيارة سابقة لهذا التكليف بالفعل، وأُغلق التكليف نهائيًا ولا يمكن تسجيل زيارة جديدة."
            }
            val isOfficiallyRejected = approval?.decision == VisitApprovalDecision.REJECTED
            val isSupersededDuplicate = existingVisit.syncStatus == VisitSyncStatus.DUPLICATE_CONFLICT &&
                visitsForAssignment.any { other ->
                    other.visitId != existingVisit.visitId && other.syncStatus == VisitSyncStatus.SYNCED
                }
            if (!isOfficiallyRejected && !isSupersededDuplicate) {
                return "هذا التكليف لديه بالفعل زيارة مسجلة بانتظار المراجعة والاعتماد، ولا يمكن تسجيل زيارة أخرى قبل صدور قرار رفض رسمي."
            }
        }
        return null
    }

    private fun recomputeEligibleAssignments() {
        val plansById = allPlans.associateBy { it.planId }
        val eligible = allAssignments.filter { asg ->
            getAssignmentEligibilityErrorMessage(asg) == null
        }
        _uiState.update { current ->
            val keptSelected = current.selectedAssignmentId.takeIf { id ->
                eligible.any { it.assignmentId == id }
            } ?: eligible.firstOrNull()?.assignmentId.orEmpty()
            current.copy(
                plansById = plansById,
                eligibleAssignments = eligible,
                selectedAssignmentId = keptSelected
            )
        }
    }

    fun hasLocationPermission(): Boolean = deviceLocationProvider.hasLocationPermission()

    fun openRecordDialog(preselectedAssignment: PlanAssignment? = null) {
        if (accessDenied) return
        recomputeEligibleAssignments()
        if (preselectedAssignment != null) {
            val latestPreselected = allAssignments.firstOrNull {
                it.assignmentId == preselectedAssignment.assignmentId
            } ?: preselectedAssignment
            val blockReason = getAssignmentEligibilityErrorMessage(latestPreselected)
            if (blockReason != null) {
                _uiState.update {
                    it.copy(
                        isRecordDialogVisible = false,
                        errorMessage = blockReason,
                        successMessage = null
                    )
                }
                return
            }
        }

        _uiState.update { current ->
            val eligible = current.eligibleAssignments
            val preselectedId = preselectedAssignment?.assignmentId
                ?.takeIf { id -> eligible.any { it.assignmentId == id } }
                ?: preselectedAssignment?.takeIf {
                    getAssignmentEligibilityErrorMessage(it) == null
                }?.assignmentId
            val chosenId = preselectedId ?: eligible.firstOrNull()?.assignmentId.orEmpty()
            val updatedEligible = if (preselectedAssignment != null &&
                preselectedId != null &&
                eligible.none { it.assignmentId == preselectedAssignment.assignmentId }
            ) {
                eligible + preselectedAssignment
            } else {
                eligible
            }
            current.copy(
                eligibleAssignments = updatedEligible,
                isRecordDialogVisible = true,
                selectedAssignmentId = chosenId,
                notesInput = "",
                isExempted = false,
                isCapturingLocation = false,
                capturedLatitude = null,
                capturedLongitude = null,
                capturedAccuracyMeters = null,
                locationErrorMessage = null,
                formErrorMessage = null,
                showPermissionRationale = false,
                isPermissionDenied = false,
                isPermissionPermanentlyDenied = false
            )
        }
    }

    fun dismissRecordDialog() {
        _uiState.update {
            it.copy(
                isRecordDialogVisible = false,
                isCapturingLocation = false,
                formErrorMessage = null,
                locationErrorMessage = null
            )
        }
    }

    fun selectAssignment(assignmentId: String) {
        _uiState.update { it.copy(selectedAssignmentId = assignmentId, formErrorMessage = null) }
    }

    fun onNotesChange(notes: String) {
        _uiState.update { it.copy(notesInput = notes, formErrorMessage = null) }
    }

    fun onExemptedChange(exempted: Boolean) {
        _uiState.update { it.copy(isExempted = exempted, formErrorMessage = null) }
    }

    fun selectVisitForDetail(visit: Visit?) {
        _uiState.update { it.copy(selectedVisitForDetail = visit) }
    }

    fun clearMessages() {
        _uiState.update {
            it.copy(
                errorMessage = null,
                isRefreshError = if (it.visits.isEmpty()) it.isRefreshError else false,
                successMessage = null,
                syncStatusMessage = null
            )
        }
    }

    fun onShowPermissionRationale() {
        _uiState.update {
            it.copy(
                showPermissionRationale = true,
                isPermissionDenied = false,
                locationErrorMessage = null
            )
        }
    }

    fun onPermissionResult(granted: Boolean, shouldShowRationaleAfterDenial: Boolean) {
        if (granted) {
            _uiState.update {
                it.copy(
                    showPermissionRationale = false,
                    isPermissionDenied = false,
                    isPermissionPermanentlyDenied = false,
                    locationErrorMessage = null
                )
            }
            captureLocation()
        } else {
            val permanentlyDenied = !shouldShowRationaleAfterDenial
            _uiState.update {
                it.copy(
                    isCapturingLocation = false,
                    showPermissionRationale = false,
                    isPermissionDenied = true,
                    isPermissionPermanentlyDenied = permanentlyDenied,
                    locationErrorMessage = if (permanentlyDenied) {
                        "تم رفض صلاحية الموقع الجغرافي بشكل دائم. افتح إعدادات التطبيق لتفعيل إذن الموقع."
                    } else {
                        "تم رفض صلاحية الموقع الجغرافي. يرجى السماح بالوصول إلى الموقع لالتقاط الإحداثيات الفعلية."
                    }
                )
            }
        }
    }

    fun captureLocation() {
        if (accessDenied) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isCapturingLocation = true,
                    locationErrorMessage = null,
                    formErrorMessage = null
                )
            }
            when (val result = deviceLocationProvider.acquireCurrentLocation()) {
                is LocationAcquisitionResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isCapturingLocation = false,
                            capturedLatitude = result.latitude,
                            capturedLongitude = result.longitude,
                            capturedAccuracyMeters = result.accuracyMeters,
                            locationErrorMessage = null,
                            isPermissionDenied = false,
                            isPermissionPermanentlyDenied = false,
                            showPermissionRationale = false
                        )
                    }
                }
                LocationAcquisitionResult.PermissionDenied -> {
                    _uiState.update {
                        it.copy(
                            isCapturingLocation = false,
                            isPermissionDenied = true,
                            locationErrorMessage = "صلاحية الموقع الجغرافي مطلوبة لالتقاط الإحداثيات الفعلية."
                        )
                    }
                }
                LocationAcquisitionResult.LocationServicesDisabled -> {
                    _uiState.update {
                        it.copy(
                            isCapturingLocation = false,
                            locationErrorMessage = "خدمة الموقع (GPS) مغلقة على الجهاز. يرجى تفعيلها ثم إعادة المحاولة."
                        )
                    }
                }
                is LocationAcquisitionResult.Unavailable -> {
                    _uiState.update {
                        it.copy(
                            isCapturingLocation = false,
                            locationErrorMessage = result.message
                        )
                    }
                }
            }
        }
    }

    fun submitVisit() {
        if (accessDenied) return
        viewModelScope.launch {
            if (!actionMutex.tryLock()) return@launch
            try {
                val snapshot = _uiState.value
                val assignment = snapshot.eligibleAssignments.firstOrNull {
                    it.assignmentId == snapshot.selectedAssignmentId
                } ?: allAssignments.firstOrNull {
                    it.assignmentId == snapshot.selectedAssignmentId
                }

                if (assignment == null) {
                    _uiState.update {
                        it.copy(formErrorMessage = "يرجى اختيار تكليف مفتوح صالح قبل حفظ الزيارة.")
                    }
                    return@launch
                }

                val latestAssignment = allAssignments.firstOrNull {
                    it.assignmentId == assignment.assignmentId
                } ?: assignment
                val eligibilityBlock = getAssignmentEligibilityErrorMessage(latestAssignment)
                if (eligibilityBlock != null) {
                    recomputeEligibleAssignments()
                    _uiState.update {
                        it.copy(formErrorMessage = eligibilityBlock)
                    }
                    return@launch
                }

                val lat = snapshot.capturedLatitude
                val lng = snapshot.capturedLongitude
                val accuracy = snapshot.capturedAccuracyMeters
                if (lat == null || lng == null || accuracy == null) {
                    _uiState.update {
                        it.copy(formErrorMessage = "يجب التقاط إحداثيات GPS الفعلية ودقة التحديد قبل حفظ الزيارة.")
                    }
                    return@launch
                }

                val session = authSessionProvider.getCurrentSession()
                if (session == null) {
                    _uiState.update {
                        it.copy(formErrorMessage = "لا توجد جلسة مستخدم مصادق عليها لحفظ الزيارة.")
                    }
                    return@launch
                }

                _uiState.update { it.copy(isSubmitting = true, formErrorMessage = null) }

                val resolvedSchool = snapshot.schoolsById[latestAssignment.schoolId]
                val resolvedAdministrationId = if (isGeneralSupervisor) {
                    latestAssignment.administrationId
                        ?.trim()
                        ?.takeIf { PlanValidator.isValidEducationalAdministrationId(it) }
                        ?: resolvedSchool?.administrationId?.trim().orEmpty()
                } else {
                    currentUser.administrationId
                }

                if (isGeneralSupervisor && !PlanValidator.isValidEducationalAdministrationId(resolvedAdministrationId)) {
                    _uiState.update {
                        it.copy(
                            isSubmitting = false,
                            formErrorMessage = "تعذر تحديد الإدارة التعليمية الأصلية للمعهد."
                        )
                    }
                    return@launch
                }

                val schoolName = resolvedSchool?.name
                    ?.trim()
                    ?.takeIf { it.length >= 2 }
                    ?: if (isGeneralSupervisor) "معهد ${latestAssignment.schoolId}" else "مدرسة ${latestAssignment.schoolId}"

                val createdAtMillis = System.currentTimeMillis()
                val visitId = "vis_${UUID.randomUUID().toString().replace("-", "").take(16)}"
                val googleMapsUrl = VisitValidator.buildGoogleMapsUrl(lat, lng)

                val visit = Visit.createNew(
                    visitId = visitId,
                    uid = session.uid,
                    employeeId = currentUser.employeeId,
                    supervisorName = currentUser.fullName,
                    administrationId = resolvedAdministrationId,
                    schoolId = latestAssignment.schoolId,
                    schoolName = schoolName,
                    planId = latestAssignment.planId,
                    assignmentId = latestAssignment.assignmentId,
                    visitDate = createdAtMillis,
                    latitude = lat,
                    longitude = lng,
                    gpsAccuracyMeters = accuracy,
                    googleMapsUrl = googleMapsUrl,
                    notes = snapshot.notesInput.trim(),
                    isExempted = snapshot.isExempted,
                    createdAt = createdAtMillis,
                    syncStatus = VisitSyncStatus.PENDING
                )

                when (val saveResult = saveVisitUseCase(visit, assignmentStatus = latestAssignment.status)) {
                    SaveVisitResult.Success -> {
                        val supported = syncPendingVisitsUseCase.isTrustedServerTimeSupported()
                        _uiState.update {
                            it.copy(
                                isSubmitting = false,
                                isRecordDialogVisible = false,
                                capturedLatitude = null,
                                capturedLongitude = null,
                                capturedAccuracyMeters = null,
                                notesInput = "",
                                isExempted = false,
                                formErrorMessage = null,
                                successMessage = if (supported) {
                                    "تم حفظ الزيارة محليًا وجدولة مزامنتها عند توفر الاتصال."
                                } else {
                                    "تم حفظ الزيارة محليًا على الجهاز (بانتظار المزامنة). الرفع السحابي مؤجل حتى اعتماد توقيت خادم موثوق."
                                }
                            )
                        }
                    }
                    is SaveVisitResult.Rejected -> {
                        recomputeEligibleAssignments()
                        _uiState.update {
                            it.copy(
                                isSubmitting = false,
                                formErrorMessage = saveResult.message
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isSubmitting = false,
                        formErrorMessage = sanitizeUserFacingError(e, null)
                    )
                }
            } finally {
                actionMutex.unlock()
            }
        }
    }

    fun refreshData() {
        if (accessDenied) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, errorMessage = null, isRefreshError = false) }
            try {
                val targetAdminScope = if (isGeneralSupervisor) null else currentUser.administrationId
                val plansRes = refreshMonthlyPlansUseCase?.invoke(
                    administrationId = currentUser.administrationId,
                    supervisorId = currentUser.employeeId
                )
                val asgRes = refreshPlanAssignmentsUseCase?.invoke(
                    administrationId = targetAdminScope,
                    supervisorId = currentUser.employeeId
                )
                val schoolsRes = refreshSchoolsUseCase?.invoke(targetAdminScope)
                val visitsRes = refreshVisitsUseCase?.invoke(targetAdminScope)

                val failures = listOfNotNull(
                    plansRes?.exceptionOrNull()?.let { "الخطط الشهرية" to it },
                    asgRes?.exceptionOrNull()?.let { "التكليفات" to it },
                    schoolsRes?.exceptionOrNull()?.let { "المعاهد" to it },
                    visitsRes?.exceptionOrNull()?.let { "الزيارات" to it }
                )

                if (failures.isNotEmpty()) {
                    val failedLabels = failures.joinToString("، ") { it.first }
                    val primaryThrowable = visitsRes?.exceptionOrNull() ?: failures.first().second
                    val errorMsg = sanitizeUserFacingError(primaryThrowable, failedLabels)
                    _uiState.update { it.copy(errorMessage = errorMsg, isRefreshError = true) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        errorMessage = sanitizeUserFacingError(e, "الزيارات"),
                        isRefreshError = true
                    )
                }
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun syncNow() {
        if (accessDenied) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSyncing = true,
                    errorMessage = null,
                    successMessage = null,
                    syncStatusMessage = null
                )
            }
            val result = syncPendingVisitsUseCase()
            result.fold(
                onSuccess = { summary ->
                    _uiState.update {
                        it.copy(
                            isSyncing = false,
                            isTrustedServerTimeSupported = summary.isTrustedServerTimeAvailable,
                            syncStatusMessage = summary.statusMessage.takeIf { msg -> msg.isNotBlank() },
                            successMessage = if (summary.uploadedCount > 0 && !summary.authBlocked) {
                                summary.statusMessage
                            } else null,
                            errorMessage = if (summary.authBlocked && summary.statusMessage.isNotBlank()) {
                                summary.statusMessage
                            } else null
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isSyncing = false,
                            errorMessage = sanitizeUserFacingError(error, null)
                        )
                    }
                }
            )
        }
    }

    private fun sanitizeUserFacingError(throwable: Throwable?, failedLabels: String?): String {
        val causes = throwable?.let { generateSequence(it) { err -> err.cause }.toList() }.orEmpty()

        val firestoreException = causes.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
        val networkException = causes.filterIsInstance<FirebaseNetworkException>().firstOrNull()
        val planNetworkException = causes.filterIsInstance<PlanRemoteNetworkException>().firstOrNull()
        val planPermissionException = causes.filterIsInstance<PlanRemotePermissionException>().firstOrNull()
        val securityException = causes.filterIsInstance<SecurityException>().firstOrNull()

        return when {
            firestoreException?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED -> {
                "ليس لديك صلاحية للوصول إلى البيانات المطلوبة من الخادم؛ يرجى التحقق من الصلاحيات والمحاولة مجددًا."
            }
            firestoreException?.code == FirebaseFirestoreException.Code.UNAUTHENTICATED -> {
                "انتهت صلاحية جلسة تسجيل الدخول؛ يرجى إعادة تسجيل الدخول والمحاولة مجددًا."
            }
            planPermissionException != null -> {
                extractSafeArabicMessage(planPermissionException.message)
                    ?: "ليس لديك صلاحية للوصول إلى البيانات المطلوبة من الخادم؛ يرجى التحقق من الصلاحيات والمحاولة مجددًا."
            }
            securityException != null -> {
                extractSafeArabicMessage(securityException.message)
                    ?: "ليس لديك صلاحية للوصول إلى البيانات المطلوبة من الخادم؛ يرجى التحقق من الصلاحيات والمحاولة مجددًا."
            }
            networkException != null ||
                planNetworkException != null ||
                firestoreException?.code == FirebaseFirestoreException.Code.UNAVAILABLE ||
                firestoreException?.code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> {
                "تعذر الاتصال بالخادم حاليًا؛ يرجى التحقق من الشبكة والمحاولة مجددًا."
            }
            firestoreException != null -> {
                if (!failedLabels.isNullOrBlank()) {
                    "تعذر تحديث بيانات ($failedLabels) من الخادم حاليًا؛ يرجى المحاولة مجددًا."
                } else {
                    "تعذر إتمام العملية عبر الخادم حاليًا؛ يرجى المحاولة مجددًا."
                }
            }
            else -> {
                val safeCauseMsg = causes.firstNotNullOfOrNull { extractSafeArabicMessage(it.message) }
                safeCauseMsg ?: if (!failedLabels.isNullOrBlank()) {
                    "تعذر تحديث بعض بيانات ($failedLabels) من الخادم؛ يتم عرض البيانات المخزنة محليًا."
                } else {
                    "تعذر تحديث البيانات من الخادم؛ يرجى المحاولة مجددًا."
                }
            }
        }
    }

    private fun extractSafeArabicMessage(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val hasArabic = trimmed.any { it in '\u0600'..'\u06FF' }
        if (!hasArabic) return null
        val hasUnsafeToken = UNSAFE_RAW_ERROR_TOKENS.any { token ->
            trimmed.contains(token, ignoreCase = true)
        }
        return if (hasUnsafeToken) null else trimmed
    }

    private companion object {
        val VALID_APPROVER_ROLES = setOf("GENERAL_ADMIN", "ADMINISTRATION_MANAGER")
        val UNSAFE_RAW_ERROR_TOKENS = listOf(
            "PERMISSION_DENIED",
            "UNAUTHENTICATED",
            "UNAVAILABLE",
            "DEADLINE_EXCEEDED",
            "Firebase",
            "Firestore",
            "Exception",
            "Missing or insufficient",
            "system.internal",
            "http://",
            "https://"
        )
    }
}
