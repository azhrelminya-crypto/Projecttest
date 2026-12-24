package com.example.presentation.plans

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.di.AppContainer
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignment
import com.example.domain.model.UserRole
import com.example.domain.model.isAnySupervisor
import com.example.presentation.common.CollapsibleSearchFilterPanel
import com.example.security.PlanDateUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MonthlyPlansTabContent(
    viewModel: MonthlyPlansViewModel,
    appContainer: AppContainer,
    canSelectAdministration: Boolean,
    canCreateAndEdit: Boolean,
    onRecordVisitForAssignment: ((PlanAssignment) -> Unit)? = null
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    when (uiState.currentViewMode) {
        PlanViewMode.ASSIGNMENTS -> {
            val activePlan = uiState.activePlanForSubView
            if (activePlan != null) {
                val assignmentsViewModel: PlanAssignmentsViewModel = viewModel(
                    key = "asg_${activePlan.planId}_${activePlan.administrationId}_${uiState.currentUser.uid}",
                    factory = viewModelFactory {
                        initializer {
                            PlanAssignmentsViewModel(
                                observePlanAssignmentsUseCase = appContainer.observePlanAssignmentsUseCase,
                                fetchPlanAssignmentsForPlanUseCase = appContainer.fetchPlanAssignmentsForPlanUseCase,
                                createPlanAssignmentUseCase = appContainer.createPlanAssignmentUseCase,
                                updatePlanAssignmentUseCase = appContainer.updatePlanAssignmentUseCase,
                                getSchoolsUseCase = appContainer.getSchoolsUseCase,
                                currentUser = uiState.currentUser,
                                planId = activePlan.planId,
                                planAdministrationId = activePlan.administrationId,
                                planSupervisorId = activePlan.supervisorId,
                                planMonth = activePlan.month,
                                planYear = activePlan.year,
                                planStatus = activePlan.status,
                                observeMonthlyPlanByIdUseCase = appContainer.observeMonthlyPlanByIdUseCase,
                                refreshSchoolsUseCase = appContainer.refreshSchoolsUseCase,
                                getAdministrationsUseCase = appContainer.getAdministrationsUseCase,
                                refreshAdministrationsUseCase = appContainer.refreshAdministrationsUseCase
                            )
                        }
                    }
                )
                LaunchedEffect(
                    activePlan.planId,
                    activePlan.administrationId,
                    activePlan.supervisorId,
                    activePlan.month,
                    activePlan.year,
                    activePlan.status
                ) {
                    assignmentsViewModel.updatePlanDetails(activePlan)
                }
                val asgUiState by assignmentsViewModel.uiState.collectAsStateWithLifecycle()

                PlanAssignmentsView(
                    uiState = asgUiState,
                    onBackClick = viewModel::navigateBackToPlansList,
                    onRefresh = assignmentsViewModel::refresh,
                    onSearchQueryChange = assignmentsViewModel::onSearchQueryChange,
                    onStatusFilterChange = assignmentsViewModel::setStatusFilter,
                    onAssignmentClick = assignmentsViewModel::selectAssignmentForDetail,
                    onDismissDetail = { assignmentsViewModel.selectAssignmentForDetail(null) },
                    onOpenCreateDialog = assignmentsViewModel::openCreateDialog,
                    onOpenEditDialog = assignmentsViewModel::openEditDialog,
                    onDismissCreateDialog = assignmentsViewModel::closeCreateDialog,
                    onCreateSchoolChange = assignmentsViewModel::onCreateSchoolIdChange,
                    onCreateTargetDateChange = assignmentsViewModel::onCreateTargetDateChange,
                    onCreateStatusChange = assignmentsViewModel::onCreateStatusChange,
                    onSubmitCreate = assignmentsViewModel::submitCreateAssignment,
                    onDismissEditDialog = assignmentsViewModel::closeEditDialog,
                    onEditSchoolChange = assignmentsViewModel::onEditSchoolIdChange,
                    onEditTargetDateChange = assignmentsViewModel::onEditTargetDateChange,
                    onEditStatusChange = assignmentsViewModel::onEditStatusChange,
                    onSubmitEdit = assignmentsViewModel::submitUpdateAssignment,
                    onClearMessages = assignmentsViewModel::clearMessages,
                    onSchoolFilterChange = assignmentsViewModel::setSchoolFilter,
                    onCreateTargetDateInputChange = assignmentsViewModel::onCreateTargetDateInputChange,
                    onEditTargetDateInputChange = assignmentsViewModel::onEditTargetDateInputChange,
                    onRecordVisitForAssignment = onRecordVisitForAssignment,
                    onCreateAdministrationChange = assignmentsViewModel::onCreateAdministrationChange,
                    onEditAdministrationChange = assignmentsViewModel::onEditAdministrationChange
                )
            } else {
                LaunchedEffect(Unit) {
                    viewModel.navigateBackToPlansList()
                }
            }
        }

        PlanViewMode.HISTORY -> {
            val activePlan = uiState.activePlanForSubView
            if (activePlan != null && !uiState.currentUser.role.isAnySupervisor) {
                val historyViewModel: PlanHistoryViewModel = viewModel(
                    key = "hist_${activePlan.planId}_${uiState.currentUser.uid}",
                    factory = viewModelFactory {
                        initializer {
                            PlanHistoryViewModel(
                                observePlanHistoryUseCase = appContainer.observePlanHistoryUseCase,
                                refreshPlanHistoryUseCase = appContainer.refreshPlanHistoryUseCase,
                                currentUser = uiState.currentUser,
                                planId = activePlan.planId,
                                planAdministrationId = activePlan.administrationId
                            )
                        }
                    }
                )
                val histUiState by historyViewModel.uiState.collectAsStateWithLifecycle()

                PlanHistoryView(
                    uiState = histUiState,
                    onBackClick = viewModel::navigateBackToPlansList,
                    onRefresh = historyViewModel::refresh,
                    onSearchQueryChange = historyViewModel::onSearchQueryChange,
                    onClearError = historyViewModel::clearError
                )
            } else {
                LaunchedEffect(Unit) {
                    viewModel.navigateBackToPlansList()
                }
            }
        }

        PlanViewMode.PLANS_LIST -> {
            MonthlyPlansListView(
                uiState = uiState,
                canSelectAdministration = canSelectAdministration,
                canCreateAndEdit = canCreateAndEdit,
                onSearchQueryChange = viewModel::onSearchQueryChange,
                onMonthFilterChange = viewModel::setMonthFilter,
                onYearFilterChange = viewModel::setYearFilter,
                onAdministrationFilterChange = viewModel::setAdministrationFilter,
                onSupervisorFilterChange = viewModel::setSupervisorFilter,
                onStatusFilterChange = viewModel::setStatusFilter,
                onRefresh = viewModel::refresh,
                onPlanClick = viewModel::selectPlanForDetail,
                onDismissPlanDetail = { viewModel.selectPlanForDetail(null) },
                onViewAssignments = viewModel::navigateToAssignments,
                onViewHistory = viewModel::navigateToHistory,
                onOpenCreateDialog = viewModel::openCreateDialog,
                onOpenEditDialog = viewModel::openEditDialog,
                onOpenChangeStatusDialog = viewModel::openChangeStatusDialog,
                onDismissCreateDialog = viewModel::closeCreateDialog,
                onCreatePlanIdChange = viewModel::onCreatePlanIdChange,
                onCreateMonthChange = viewModel::onCreateMonthChange,
                onCreateYearChange = viewModel::onCreateYearChange,
                onCreateAdministrationChange = viewModel::onCreateAdministrationChange,
                onCreateSupervisorChange = viewModel::onCreateSupervisorChange,
                onCreateStatusChange = viewModel::onCreateStatusChange,
                onCreateAdminNotesChange = viewModel::onCreateAdminNotesChange,
                onSubmitCreate = viewModel::submitCreatePlan,
                onDismissEditDialog = viewModel::closeEditDialog,
                onEditMonthChange = viewModel::onEditMonthChange,
                onEditYearChange = viewModel::onEditYearChange,
                onEditSupervisorChange = viewModel::onEditSupervisorChange,
                onEditAdminNotesChange = viewModel::onEditAdminNotesChange,
                onSubmitEdit = viewModel::submitUpdatePlan,
                onDismissChangeStatusDialog = viewModel::closeChangeStatusDialog,
                onTargetStatusSelected = viewModel::onTargetStatusSelected,
                onStatusAdminNotesChange = viewModel::onStatusAdminNotesChange,
                onSubmitChangeStatus = viewModel::submitChangePlanStatus,
                onClearMessages = viewModel::clearMessages,
                onSchoolFilterChange = viewModel::setSchoolFilter,
                onCreateMonthInputChange = viewModel::onCreateMonthInputChange,
                onCreateYearInputChange = viewModel::onCreateYearInputChange,
                onEditMonthInputChange = viewModel::onEditMonthInputChange,
                onEditYearInputChange = viewModel::onEditYearInputChange,
                onEditStatusChange = viewModel::onEditStatusChange,
                onDismissZoneBuilderDialog = viewModel::closeZoneBuilderDialog,
                onBuilderPlanIdChange = viewModel::onBuilderPlanIdChange,
                onBuilderMonthInputChange = viewModel::onBuilderMonthInputChange,
                onBuilderYearInputChange = viewModel::onBuilderYearInputChange,
                onBuilderStatusChange = viewModel::onBuilderStatusChange,
                onBuilderAdminSelected = viewModel::onBuilderAdminSelected,
                onBuilderSchoolSelected = viewModel::onBuilderSchoolSelected,
                onBuilderTargetDateInputChange = viewModel::onBuilderTargetDateInputChange,
                onBuilderAddDraftItem = viewModel::addDraftInstituteAssignment,
                onBuilderRemoveDraftItem = viewModel::removeDraftInstituteAssignment,
                onBuilderSubmit = viewModel::submitZoneBuilderPlan,
                onBuilderRefreshLookups = viewModel::refreshBuilderLookups
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MonthlyPlansListView(
    uiState: MonthlyPlansUiState,
    canSelectAdministration: Boolean,
    canCreateAndEdit: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onMonthFilterChange: (Int?) -> Unit,
    onYearFilterChange: (Int?) -> Unit,
    onAdministrationFilterChange: (String?) -> Unit,
    onSupervisorFilterChange: (String?) -> Unit,
    onStatusFilterChange: (String?) -> Unit,
    onRefresh: () -> Unit,
    onPlanClick: (com.example.domain.model.MonthlyPlan) -> Unit,
    onDismissPlanDetail: () -> Unit = {},
    onViewAssignments: (com.example.domain.model.MonthlyPlan) -> Unit,
    onViewHistory: (com.example.domain.model.MonthlyPlan) -> Unit,
    onOpenCreateDialog: () -> Unit,
    onOpenEditDialog: (com.example.domain.model.MonthlyPlan) -> Unit,
    onOpenChangeStatusDialog: (com.example.domain.model.MonthlyPlan) -> Unit,
    onDismissCreateDialog: () -> Unit,
    onCreatePlanIdChange: (String) -> Unit,
    onCreateMonthChange: (Int) -> Unit,
    onCreateYearChange: (Int) -> Unit,
    onCreateAdministrationChange: (String) -> Unit,
    onCreateSupervisorChange: (String) -> Unit,
    onCreateStatusChange: (String) -> Unit,
    onCreateAdminNotesChange: (String) -> Unit,
    onSubmitCreate: () -> Unit,
    onDismissEditDialog: () -> Unit,
    onEditMonthChange: (Int) -> Unit,
    onEditYearChange: (Int) -> Unit,
    onEditSupervisorChange: (String) -> Unit,
    onEditAdminNotesChange: (String) -> Unit,
    onSubmitEdit: () -> Unit,
    onDismissChangeStatusDialog: () -> Unit,
    onTargetStatusSelected: (String) -> Unit,
    onStatusAdminNotesChange: (String) -> Unit,
    onSubmitChangeStatus: () -> Unit,
    onClearMessages: () -> Unit,
    onSchoolFilterChange: (String?) -> Unit = {},
    onCreateMonthInputChange: (String) -> Unit = { str -> str.toIntOrNull()?.let(onCreateMonthChange) },
    onCreateYearInputChange: (String) -> Unit = { str -> str.toIntOrNull()?.let(onCreateYearChange) },
    onEditMonthInputChange: (String) -> Unit = { str -> str.toIntOrNull()?.let(onEditMonthChange) },
    onEditYearInputChange: (String) -> Unit = { str -> str.toIntOrNull()?.let(onEditYearChange) },
    onEditStatusChange: (String) -> Unit = {},
    onDismissZoneBuilderDialog: () -> Unit = {},
    onBuilderPlanIdChange: (String) -> Unit = {},
    onBuilderMonthInputChange: (String) -> Unit = {},
    onBuilderYearInputChange: (String) -> Unit = {},
    onBuilderStatusChange: (String) -> Unit = {},
    onBuilderAdminSelected: (String) -> Unit = {},
    onBuilderSchoolSelected: (String) -> Unit = {},
    onBuilderTargetDateInputChange: (String) -> Unit = {},
    onBuilderAddDraftItem: () -> Unit = {},
    onBuilderRemoveDraftItem: (String) -> Unit = {},
    onBuilderSubmit: () -> Unit = {},
    onBuilderRefreshLookups: () -> Unit = {}
) {
    val filteredPlans = remember(
        uiState.plans,
        uiState.supervisors,
        uiState.searchQuery,
        uiState.selectedMonthFilter,
        uiState.selectedYearFilter,
        uiState.selectedStatusFilter
    ) {
        uiState.plans.filter { plan ->
            val supervisorName = uiState.supervisors.firstOrNull { it.employeeId == plan.supervisorId }?.fullName.orEmpty()
            val matchesSearch = uiState.searchQuery.isBlank() ||
                plan.planId.contains(uiState.searchQuery, ignoreCase = true) ||
                plan.supervisorId.contains(uiState.searchQuery, ignoreCase = true) ||
                supervisorName.contains(uiState.searchQuery, ignoreCase = true) ||
                plan.administrationId.contains(uiState.searchQuery, ignoreCase = true) ||
                (plan.adminNotes?.contains(uiState.searchQuery, ignoreCase = true) == true)
            val matchesMonth = uiState.selectedMonthFilter == null || plan.month == uiState.selectedMonthFilter
            val matchesYear = uiState.selectedYearFilter == null || plan.year == uiState.selectedYearFilter
            val matchesStatus = uiState.selectedStatusFilter == null || plan.status == uiState.selectedStatusFilter
            matchesSearch && matchesMonth && matchesYear && matchesStatus
        }
    }

    var isFilterPanelExpanded by rememberSaveable { mutableStateOf(false) }
    val activeFilterCount = (if (uiState.searchQuery.isNotBlank()) 1 else 0) +
        (if (canSelectAdministration && !uiState.selectedAdministrationFilter.isNullOrBlank() && uiState.selectedAdministrationFilter != "ALL") 1 else 0) +
        (if (!uiState.currentUser.role.isAnySupervisor && !uiState.selectedSupervisorFilter.isNullOrBlank()) 1 else 0) +
        (if (!uiState.selectedSchoolFilter.isNullOrBlank()) 1 else 0) +
        (if (uiState.selectedMonthFilter != null) 1 else 0) +
        (if (uiState.selectedYearFilter != null) 1 else 0) +
        (if (!uiState.selectedStatusFilter.isNullOrBlank()) 1 else 0)

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            CollapsibleSearchFilterPanel(
                expanded = isFilterPanelExpanded,
                onExpandedChange = { isFilterPanelExpanded = it },
                activeFilterCount = activeFilterCount,
                testTagPrefix = "plans_filter",
                trailingAction = {
                    FilledTonalIconButton(
                        onClick = onRefresh,
                        enabled = !uiState.isRefreshing,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("plans_refresh_btn")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "تحديث الخطط")
                    }
                }
            ) {
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = onSearchQueryChange,
                    label = { Text("بحث عن خطة (بالمعرّف أو الموجه أو الملاحظات)") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("plan_search_input"),
                    singleLine = true
                )

                // Administration dropdown if general admin
                if (canSelectAdministration) {
                    var adminFilterExpanded by remember { mutableStateOf(false) }
                    val currentAdminLabel = when {
                        uiState.selectedAdministrationFilter.isNullOrBlank() || uiState.selectedAdministrationFilter == "ALL" ->
                            "جميع الإدارات التعليمية والجهات"
                        uiState.selectedAdministrationFilter == OrgConstants.MINYA_AZHARI_ZONE_ID ->
                            OrgConstants.MINYA_AZHARI_ZONE_NAME
                        else -> uiState.administrations.find {
                            it.administrationId == uiState.selectedAdministrationFilter
                        }?.name ?: uiState.selectedAdministrationFilter
                    }

                    ExposedDropdownMenuBox(
                        expanded = adminFilterExpanded,
                        onExpandedChange = { adminFilterExpanded = !adminFilterExpanded }
                    ) {
                        OutlinedTextField(
                            value = currentAdminLabel ?: "",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("تصفية حسب الإدارة / الجهة") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = adminFilterExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor()
                                .testTag("plan_admin_filter_dropdown")
                        )
                        ExposedDropdownMenu(
                            expanded = adminFilterExpanded,
                            onDismissRequest = { adminFilterExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("جميع الإدارات التعليمية والجهات") },
                                onClick = {
                                    onAdministrationFilterChange(null)
                                    adminFilterExpanded = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(OrgConstants.MINYA_AZHARI_ZONE_NAME) },
                                onClick = {
                                    onAdministrationFilterChange(OrgConstants.MINYA_AZHARI_ZONE_ID)
                                    adminFilterExpanded = false
                                }
                            )
                            uiState.administrations.forEach { admin ->
                                DropdownMenuItem(
                                    text = { Text("${admin.name} (${admin.administrationId})") },
                                    onClick = {
                                        onAdministrationFilterChange(admin.administrationId)
                                        adminFilterExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                // Supervisor & School filters (scoped by role)
                if (!uiState.currentUser.role.isAnySupervisor) {
                    var supFilterExpanded by remember { mutableStateOf(false) }
                    val currentSupLabel = if (uiState.selectedSupervisorFilter.isNullOrBlank()) {
                        "جميع الموجهين"
                    } else {
                        uiState.filterableSupervisors
                            .firstOrNull { it.employeeId == uiState.selectedSupervisorFilter }
                            ?.let { "${it.fullName} (${it.employeeId})" }
                            ?: uiState.selectedSupervisorFilter
                    }

                    ExposedDropdownMenuBox(
                        expanded = supFilterExpanded,
                        onExpandedChange = { supFilterExpanded = !supFilterExpanded }
                    ) {
                        OutlinedTextField(
                            value = currentSupLabel,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("تصفية حسب الموجه") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = supFilterExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor()
                                .testTag("plan_supervisor_filter_dropdown")
                        )
                        ExposedDropdownMenu(
                            expanded = supFilterExpanded,
                            onDismissRequest = { supFilterExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("جميع الموجهين") },
                                onClick = {
                                    onSupervisorFilterChange(null)
                                    supFilterExpanded = false
                                }
                            )
                            if (uiState.filterableSupervisors.isEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("لا يوجد موجهون متاحون ضمن هذا النطاق") },
                                    onClick = { supFilterExpanded = false },
                                    enabled = false
                                )
                            } else {
                                uiState.filterableSupervisors.forEach { sup ->
                                    DropdownMenuItem(
                                        text = { Text("${sup.fullName} (${sup.employeeId})") },
                                        onClick = {
                                            onSupervisorFilterChange(sup.employeeId)
                                            supFilterExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                if (uiState.schools.isNotEmpty()) {
                    val isZoneSup = uiState.currentUser.role == UserRole.GENERAL_SUPERVISOR
                    var schoolFilterExpanded by remember { mutableStateOf(false) }
                    val currentSchoolLabel = if (uiState.selectedSchoolFilter.isNullOrBlank()) {
                        if (isZoneSup) "جميع المعاهد" else "جميع المدارس"
                    } else {
                        uiState.schools
                            .firstOrNull { it.schoolId == uiState.selectedSchoolFilter }
                            ?.let { "${it.name} (${it.schoolId})" }
                            ?: uiState.selectedSchoolFilter
                    }

                    ExposedDropdownMenuBox(
                        expanded = schoolFilterExpanded,
                        onExpandedChange = { schoolFilterExpanded = !schoolFilterExpanded }
                    ) {
                        OutlinedTextField(
                            value = currentSchoolLabel,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(if (isZoneSup) "تصفية حسب المعهد" else "تصفية حسب المدرسة") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = schoolFilterExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor()
                                .testTag("plan_school_filter_dropdown")
                        )
                        ExposedDropdownMenu(
                            expanded = schoolFilterExpanded,
                            onDismissRequest = { schoolFilterExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(if (isZoneSup) "جميع المعاهد" else "جميع المدارس") },
                                onClick = {
                                    onSchoolFilterChange(null)
                                    schoolFilterExpanded = false
                                }
                            )
                            uiState.schools.forEach { school ->
                                DropdownMenuItem(
                                    text = { Text("${school.name} (${school.schoolId})") },
                                    onClick = {
                                        onSchoolFilterChange(school.schoolId)
                                        schoolFilterExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                // Month and Year Filters
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Month selector
                    var monthExpanded by remember { mutableStateOf(false) }
                    ExposedDropdownMenuBox(
                        expanded = monthExpanded,
                        onExpandedChange = { monthExpanded = !monthExpanded },
                        modifier = Modifier.weight(1f)
                    ) {
                        OutlinedTextField(
                            value = uiState.selectedMonthFilter?.let { "شهر $it" } ?: "جميع الشهور",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("الشهر") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = monthExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor()
                                .testTag("plan_month_filter_dropdown")
                        )
                        ExposedDropdownMenu(
                            expanded = monthExpanded,
                            onDismissRequest = { monthExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("جميع الشهور") },
                                onClick = {
                                    onMonthFilterChange(null)
                                    monthExpanded = false
                                }
                            )
                            (1..12).forEach { m ->
                                DropdownMenuItem(
                                    text = { Text("شهر $m") },
                                    onClick = {
                                        onMonthFilterChange(m)
                                        monthExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    // Year selector
                    var yearExpanded by remember { mutableStateOf(false) }
                    val yearOptions = remember(uiState.plans) {
                        (PlanDateUtils.MIN_YEAR..maxOf(2027, PlanDateUtils.currentCanonicalYear() + 2))
                            .union(uiState.plans.map { it.year })
                            .sortedDescending()
                    }
                    ExposedDropdownMenuBox(
                        expanded = yearExpanded,
                        onExpandedChange = { yearExpanded = !yearExpanded },
                        modifier = Modifier.weight(1f)
                    ) {
                        OutlinedTextField(
                            value = uiState.selectedYearFilter?.toString() ?: "جميع السنوات",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("السنة") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = yearExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor()
                                .testTag("plan_year_filter_dropdown")
                        )
                        ExposedDropdownMenu(
                            expanded = yearExpanded,
                            onDismissRequest = { yearExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("جميع السنوات") },
                                onClick = {
                                    onYearFilterChange(null)
                                    yearExpanded = false
                                }
                            )
                            yearOptions.forEach { y ->
                                DropdownMenuItem(
                                    text = { Text("$y") },
                                    onClick = {
                                        onYearFilterChange(y)
                                        yearExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                // Status Filter Chips
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item {
                        FilterChip(
                            selected = uiState.selectedStatusFilter == null,
                            onClick = { onStatusFilterChange(null) },
                            label = { Text("كافة الحالات") },
                            modifier = Modifier.testTag("filter_status_all")
                        )
                    }
                    items(listOf(
                        MonthlyPlanStatus.DRAFT,
                        MonthlyPlanStatus.PENDING_APPROVAL,
                        MonthlyPlanStatus.APPROVED,
                        MonthlyPlanStatus.IN_PROGRESS,
                        MonthlyPlanStatus.COMPLETED,
                        MonthlyPlanStatus.OVERDUE,
                        MonthlyPlanStatus.CANCELLED
                    )) { status ->
                        FilterChip(
                            selected = uiState.selectedStatusFilter == status,
                            onClick = { onStatusFilterChange(status) },
                            label = { Text(formatMonthlyPlanStatusArabic(status)) },
                            modifier = Modifier.testTag("filter_status_$status")
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (uiState.isRefreshing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (uiState.isOfflineCached) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("offline_cache_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.CloudOff,
                            contentDescription = "وضع عدم الاتصال",
                            tint = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = uiState.errorMessage ?: "تعذر الاتصال بالخادم؛ يتم عرض البيانات المحفوظة محليًا (غير محدثة من الخادم).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onRefresh,
                            modifier = Modifier.testTag("offline_retry_button")
                        ) {
                            Text("تحديث")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (uiState.errorMessage != null && !uiState.isOfflineCached) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = uiState.errorMessage,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = onClearMessages) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (uiState.successMessage != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = uiState.successMessage,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = onClearMessages) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Plans List
            if (filteredPlans.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (uiState.plans.isEmpty()) "لا توجد خطط شهرية مسجلة حاليًا." else "لا توجد خطط تطابق شروط التصفية.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredPlans, key = { it.planId }) { plan ->
                        MonthlyPlanCard(
                            plan = plan,
                            currentUser = uiState.currentUser,
                            onViewAssignments = { onViewAssignments(plan) },
                            onViewHistory = { onViewHistory(plan) },
                            onEditClick = { onOpenEditDialog(plan) },
                            onChangeStatusClick = { onOpenChangeStatusDialog(plan) },
                            onCardClick = { onPlanClick(plan) }
                        )
                    }
                }
            }
        }

        // FAB to add plan
        if (canCreateAndEdit) {
            FloatingActionButton(
                onClick = onOpenCreateDialog,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(bottom = 16.dp, end = 16.dp)
                    .testTag("add_monthly_plan_fab"),
                containerColor = MaterialTheme.colorScheme.primary
            ) {
                Icon(Icons.Default.Add, contentDescription = "إنشاء خطة شهرية جديدة")
            }
        }
    }

    // Dialogs
    if (uiState.isCreateDialogVisible) {
        CreateMonthlyPlanDialog(
            uiState = uiState,
            onDismiss = onDismissCreateDialog,
            onPlanIdChange = onCreatePlanIdChange,
            onMonthChange = onCreateMonthChange,
            onYearChange = onCreateYearChange,
            onAdministrationChange = onCreateAdministrationChange,
            onSupervisorChange = onCreateSupervisorChange,
            onStatusChange = onCreateStatusChange,
            onAdminNotesChange = onCreateAdminNotesChange,
            onSubmit = onSubmitCreate,
            onMonthInputChange = onCreateMonthInputChange,
            onYearInputChange = onCreateYearInputChange
        )
    }

    if (uiState.isEditDialogVisible && uiState.editingPlan != null) {
        EditMonthlyPlanDialog(
            uiState = uiState,
            onDismiss = onDismissEditDialog,
            onMonthChange = onEditMonthChange,
            onYearChange = onEditYearChange,
            onSupervisorChange = onEditSupervisorChange,
            onAdminNotesChange = onEditAdminNotesChange,
            onSubmit = onSubmitEdit,
            onMonthInputChange = onEditMonthInputChange,
            onYearInputChange = onEditYearInputChange,
            onStatusChange = onEditStatusChange
        )
    }

    if (uiState.isZoneBuilderDialogVisible) {
        MultiAdminPlanBuilderDialog(
            uiState = uiState,
            onDismiss = onDismissZoneBuilderDialog,
            onPlanIdChange = onBuilderPlanIdChange,
            onMonthInputChange = onBuilderMonthInputChange,
            onYearInputChange = onBuilderYearInputChange,
            onStatusChange = onBuilderStatusChange,
            onAdminSelected = onBuilderAdminSelected,
            onSchoolSelected = onBuilderSchoolSelected,
            onTargetDateInputChange = onBuilderTargetDateInputChange,
            onAddDraftItem = onBuilderAddDraftItem,
            onRemoveDraftItem = onBuilderRemoveDraftItem,
            onSubmit = onBuilderSubmit,
            onRefreshLookups = onBuilderRefreshLookups
        )
    }

    if (uiState.isChangeStatusDialogVisible && uiState.statusTargetPlan != null) {
        ChangePlanStatusDialog(
            uiState = uiState,
            onDismiss = onDismissChangeStatusDialog,
            onTargetStatusSelected = onTargetStatusSelected,
            onAdminNotesChange = onStatusAdminNotesChange,
            onSubmit = onSubmitChangeStatus
        )
    }

    if (uiState.selectedPlanForDetail != null) {
        PlanDetailsDialog(
            plan = uiState.selectedPlanForDetail,
            currentUser = uiState.currentUser,
            onDismiss = onDismissPlanDetail,
            onViewAssignments = { onViewAssignments(uiState.selectedPlanForDetail) },
            onViewHistory = { onViewHistory(uiState.selectedPlanForDetail) }
        )
    }
}
