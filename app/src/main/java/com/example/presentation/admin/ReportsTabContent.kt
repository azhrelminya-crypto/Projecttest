package com.example.presentation.admin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitApproval
import com.example.domain.model.VisitApprovalDecision
import com.example.domain.model.VisitStatus
import com.example.presentation.common.CollapsibleSearchFilterPanel
import com.example.security.PlanDateUtils

private const val FILTER_PENDING_REVIEW = "PENDING_REVIEW"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportsTabContent(
    viewModel: ReportsViewModel
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val approvalsByVisitId = remember(uiState.visitApprovals) {
        uiState.visitApprovals.associateBy { it.visitId }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("reports_tab_content")
    ) {
        // Top Navigation Tabs within Reports
        TabRow(selectedTabIndex = uiState.selectedTab) {
            Tab(
                selected = uiState.selectedTab == 0,
                onClick = { viewModel.setSelectedTab(0) },
                text = { Text("الإحصائيات الشاملة") },
                icon = { Icon(Icons.Default.BarChart, contentDescription = null) },
                modifier = Modifier.testTag("tab_stats")
            )
            Tab(
                selected = uiState.selectedTab == 1,
                onClick = { viewModel.setSelectedTab(1) },
                text = { Text("تقارير الخطط") },
                icon = { Icon(Icons.Default.DateRange, contentDescription = null) },
                modifier = Modifier.testTag("tab_plans")
            )
            Tab(
                selected = uiState.selectedTab == 2,
                onClick = { viewModel.setSelectedTab(2) },
                text = { Text("تقارير الزيارات") },
                icon = { Icon(Icons.Default.LocationOn, contentDescription = null) },
                modifier = Modifier.testTag("tab_visits")
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (uiState.successMessage != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .testTag("reports_success_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = uiState.successMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = viewModel::clearMessages) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        // Offline / Error banner
        if (uiState.isOfflineCached || uiState.errorMessage != null) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (uiState.isOfflineCached) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.errorContainer
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .testTag("reports_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (uiState.isOfflineCached) Icons.Default.CloudOff else Icons.Default.Error,
                        contentDescription = null,
                        tint = if (uiState.isOfflineCached) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onErrorContainer
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = uiState.errorMessage ?: "يتم عرض البيانات المخزنة محليًا على الجهاز.",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (uiState.isOfflineCached) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = viewModel::refresh) {
                        Text("تحديث")
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (uiState.isRefreshing) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Spacer(modifier = Modifier.height(8.dp))
        }

        when (uiState.selectedTab) {
            0 -> ReportsStatisticsView(uiState = uiState, approvalsByVisitId = approvalsByVisitId)
            1 -> ReportsPlansView(uiState = uiState, viewModel = viewModel)
            2 -> ReportsVisitsView(uiState = uiState, viewModel = viewModel, approvalsByVisitId = approvalsByVisitId)
        }
    }

    // Detail Dialogs
    val selectedPlan = uiState.selectedPlanForDetail
    if (selectedPlan != null) {
        PlanReportDetailDialog(
            plan = selectedPlan,
            supervisors = uiState.supervisors,
            onDismiss = { viewModel.selectPlanForDetail(null) }
        )
    }

    val selectedVisit = uiState.selectedVisitForDetail
    if (selectedVisit != null) {
        val canDecideSelected = when (uiState.currentUser.role) {
            UserRole.GENERAL_ADMIN -> true
            UserRole.ADMINISTRATION_MANAGER -> selectedVisit.administrationId == uiState.currentUser.administrationId
            UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> false
        }
        VisitReportDetailDialog(
            visit = selectedVisit,
            approval = approvalsByVisitId[selectedVisit.visitId],
            canDecide = canDecideSelected,
            notesInput = uiState.visitDecisionNotesInput,
            isSubmitting = uiState.isSubmittingVisitDecision,
            decisionError = uiState.visitDecisionError,
            onNotesChange = viewModel::onVisitDecisionNotesChange,
            onApprove = { viewModel.submitVisitDecision(selectedVisit, VisitApprovalDecision.APPROVED) },
            onReject = { viewModel.submitVisitDecision(selectedVisit, VisitApprovalDecision.REJECTED) },
            onDismiss = { viewModel.selectVisitForDetail(null) }
        )
    }
}

@Composable
fun ReportsStatisticsView(
    uiState: ReportsUiState,
    approvalsByVisitId: Map<String, VisitApproval> = uiState.visitApprovals.associateBy { it.visitId }
) {
    val totalPlans = uiState.plans.size
    val approvedPlans = uiState.plans.count { it.status == MonthlyPlanStatus.APPROVED }
    val pendingPlans = uiState.plans.count { it.status == MonthlyPlanStatus.PENDING_APPROVAL || it.status == MonthlyPlanStatus.DRAFT }
    val draftPlans = uiState.plans.count { it.status == MonthlyPlanStatus.DRAFT }

    val totalVisits = uiState.visits.size
    val approvedVisits = uiState.visits.count { approvalsByVisitId[it.visitId]?.decision == VisitApprovalDecision.APPROVED }
    val rejectedVisits = uiState.visits.count { approvalsByVisitId[it.visitId]?.decision == VisitApprovalDecision.REJECTED }
    val pendingVisits = uiState.visits.count { approvalsByVisitId[it.visitId] == null && it.status == VisitStatus.SUBMITTED }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "ملخص إحصائيات النظام (البيانات المحلية المتاحة على الجهاز)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(vertical = 4.dp)
            )
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StatCard(
                    title = "إجمالي الخطط",
                    count = totalPlans.toString(),
                    icon = Icons.Default.DateRange,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.weight(1f)
                )
                StatCard(
                    title = "الخطط المعتمدة",
                    count = approvedPlans.toString(),
                    icon = Icons.Default.CheckCircle,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StatCard(
                    title = "الخطط المعلقة",
                    count = pendingPlans.toString(),
                    icon = Icons.Default.Pending,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.weight(1f)
                )
                StatCard(
                    title = "الخطط المسودة",
                    count = draftPlans.toString(),
                    icon = Icons.Default.EditNote,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "إحصائيات الزيارات الميدانية",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StatCard(
                    title = "إجمالي الزيارات",
                    count = totalVisits.toString(),
                    icon = Icons.Default.LocationOn,
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.weight(1f)
                )
                StatCard(
                    title = "الزيارات المعتمدة",
                    count = approvedVisits.toString(),
                    icon = Icons.Default.Verified,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StatCard(
                    title = "بانتظار المراجعة",
                    count = pendingVisits.toString(),
                    icon = Icons.Default.HourglassTop,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.weight(1f)
                )
                StatCard(
                    title = "الزيارات المرفوضة",
                    count = rejectedVisits.toString(),
                    icon = Icons.Default.Cancel,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            Spacer(modifier = Modifier.height(16.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "ملاحظة حول نطاق البيانات:",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (uiState.canSelectAdministrationFilter) {
                            "تعكس هذه الإحصائيات السجلات المتوفرة محليًا في قاعدة بيانات التطبيق للمدير العام، وتعتمد حالات الزيارات على قرارات الاعتماد الرسمية في الخادم."
                        } else {
                            "تعكس هذه الإحصائيات السجلات المقيدة بنطاق الإدارة التعليمية (${uiState.currentUser.administrationId}) فقط، وتعتمد حالات الزيارات على قرارات الاعتماد الرسمية."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

@Composable
fun StatCard(
    title: String,
    count: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = color),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
            Text(text = count, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportsPlansView(
    uiState: ReportsUiState,
    viewModel: ReportsViewModel
) {
    val filteredPlans = remember(
        uiState.plans,
        uiState.searchQuery,
        uiState.selectedAdministrationFilter,
        uiState.selectedSupervisorFilter,
        uiState.selectedMonthFilter,
        uiState.selectedYearFilter,
        uiState.selectedStatusFilter
    ) {
        uiState.plans.filter { plan ->
            val sup = uiState.supervisors.firstOrNull { it.employeeId == plan.supervisorId }
            val supName = sup?.fullName.orEmpty()
            val matchesSearch = uiState.searchQuery.isBlank() ||
                plan.planId.contains(uiState.searchQuery, ignoreCase = true) ||
                plan.supervisorId.contains(uiState.searchQuery, ignoreCase = true) ||
                supName.contains(uiState.searchQuery, ignoreCase = true) ||
                plan.administrationId.contains(uiState.searchQuery, ignoreCase = true)

            val matchesAdmin = uiState.selectedAdministrationFilter.isNullOrBlank() ||
                uiState.selectedAdministrationFilter == "ALL" ||
                plan.administrationId == uiState.selectedAdministrationFilter

            val matchesSupervisor = uiState.selectedSupervisorFilter.isNullOrBlank() ||
                plan.supervisorId == uiState.selectedSupervisorFilter

            val matchesMonth = uiState.selectedMonthFilter == null || plan.month == uiState.selectedMonthFilter
            val matchesYear = uiState.selectedYearFilter == null || plan.year == uiState.selectedYearFilter
            val matchesStatus = uiState.selectedStatusFilter.isNullOrBlank() || plan.status == uiState.selectedStatusFilter

            matchesSearch && matchesAdmin && matchesSupervisor && matchesMonth && matchesYear && matchesStatus
        }
    }

    var isFilterPanelExpanded by rememberSaveable { mutableStateOf(false) }
    val activeFilterCount = (if (uiState.searchQuery.isNotBlank()) 1 else 0) +
        (if (uiState.canSelectAdministrationFilter && !uiState.selectedAdministrationFilter.isNullOrBlank() && uiState.selectedAdministrationFilter != "ALL") 1 else 0) +
        (if (!uiState.selectedSupervisorFilter.isNullOrBlank()) 1 else 0) +
        (if (uiState.selectedMonthFilter != null) 1 else 0) +
        (if (uiState.selectedYearFilter != null) 1 else 0) +
        (if (!uiState.selectedStatusFilter.isNullOrBlank()) 1 else 0)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        CollapsibleSearchFilterPanel(
            expanded = isFilterPanelExpanded,
            onExpandedChange = { isFilterPanelExpanded = it },
            activeFilterCount = activeFilterCount,
            testTagPrefix = "report_plans_filter"
        ) {
            // Search & Filters
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = viewModel::onSearchQueryChange,
                label = { Text("بحث في الخطط (بالمعرّف أو الموجه أو الإدارة)") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("report_plan_search"),
                singleLine = true
            )

            // Administration dropdown filter (General Admin only)
            if (uiState.canSelectAdministrationFilter) {
                var adminExpanded by remember { mutableStateOf(false) }
                val adminLabel = uiState.selectedAdministrationFilter?.let { id ->
                    if (id == OrgConstants.MINYA_AZHARI_ZONE_ID) {
                        OrgConstants.MINYA_AZHARI_ZONE_NAME
                    } else {
                        uiState.administrations.find { it.administrationId == id }?.name ?: id
                    }
                } ?: "جميع الإدارات التعليمية"

                ExposedDropdownMenuBox(expanded = adminExpanded, onExpandedChange = { adminExpanded = !adminExpanded }) {
                    OutlinedTextField(
                        value = adminLabel,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("تصفية حسب الإدارة التعليمية") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = adminExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor()
                    )
                    ExposedDropdownMenu(expanded = adminExpanded, onDismissRequest = { adminExpanded = false }) {
                        DropdownMenuItem(text = { Text("جميع الإدارات التعليمية") }, onClick = {
                            viewModel.setAdministrationFilter(null)
                            adminExpanded = false
                        })
                        DropdownMenuItem(text = { Text(OrgConstants.MINYA_AZHARI_ZONE_NAME) }, onClick = {
                            viewModel.setAdministrationFilter(OrgConstants.MINYA_AZHARI_ZONE_ID)
                            adminExpanded = false
                        })
                        uiState.administrations.forEach { admin ->
                            DropdownMenuItem(text = { Text("${admin.name} (${admin.administrationId})") }, onClick = {
                                viewModel.setAdministrationFilter(admin.administrationId)
                                adminExpanded = false
                            })
                        }
                    }
                }
            }

            // Supervisor dropdown filter
            var supExpanded by remember { mutableStateOf(false) }
            val supLabel = uiState.selectedSupervisorFilter?.let { id ->
                uiState.supervisors.find { it.employeeId == id }?.let { "${it.fullName} ($id)" } ?: id
            } ?: "جميع الموجهين"

            ExposedDropdownMenuBox(expanded = supExpanded, onExpandedChange = { supExpanded = !supExpanded }) {
                OutlinedTextField(
                    value = supLabel,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("تصفية حسب الموجه") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = supExpanded) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor()
                )
                ExposedDropdownMenu(expanded = supExpanded, onDismissRequest = { supExpanded = false }) {
                    DropdownMenuItem(text = { Text("جميع الموجهين") }, onClick = {
                        viewModel.setSupervisorFilter(null)
                        supExpanded = false
                    })
                    uiState.supervisors.filter { uiState.selectedAdministrationFilter.isNullOrBlank() || uiState.selectedAdministrationFilter == "ALL" || it.administrationId == uiState.selectedAdministrationFilter }.forEach { sup ->
                        DropdownMenuItem(text = { Text("${sup.fullName} (${sup.employeeId})") }, onClick = {
                            viewModel.setSupervisorFilter(sup.employeeId)
                            supExpanded = false
                        })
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
                        onClick = { viewModel.setStatusFilter(null) },
                        label = { Text("كافة الحالات") }
                    )
                }
                items(listOf(MonthlyPlanStatus.APPROVED, MonthlyPlanStatus.PENDING_APPROVAL, MonthlyPlanStatus.DRAFT, MonthlyPlanStatus.CANCELLED)) { st ->
                    FilterChip(
                        selected = uiState.selectedStatusFilter == st,
                        onClick = { viewModel.setStatusFilter(st) },
                        label = { Text(formatMonthlyPlanStatusArabic(st)) }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (filteredPlans.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "لا توجد خطط تطابق معايير التصفية.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredPlans, key = { it.planId }) { plan ->
                    val sup = uiState.supervisors.firstOrNull { it.employeeId == plan.supervisorId }
                    PlanReportCard(plan = plan, supervisorName = sup?.fullName ?: plan.supervisorId, onClick = { viewModel.selectPlanForDetail(plan) })
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportsVisitsView(
    uiState: ReportsUiState,
    viewModel: ReportsViewModel,
    approvalsByVisitId: Map<String, VisitApproval> = uiState.visitApprovals.associateBy { it.visitId }
) {
    val filteredVisits = remember(
        uiState.visits,
        approvalsByVisitId,
        uiState.searchQuery,
        uiState.selectedAdministrationFilter,
        uiState.selectedSupervisorFilter,
        uiState.selectedSchoolFilter,
        uiState.selectedStatusFilter
    ) {
        uiState.visits.filter { visit ->
            val matchesSearch = uiState.searchQuery.isBlank() ||
                visit.visitId.contains(uiState.searchQuery, ignoreCase = true) ||
                visit.schoolName.contains(uiState.searchQuery, ignoreCase = true) ||
                visit.supervisorName.contains(uiState.searchQuery, ignoreCase = true) ||
                visit.notes.contains(uiState.searchQuery, ignoreCase = true)

            val matchesAdmin = uiState.selectedAdministrationFilter.isNullOrBlank() ||
                uiState.selectedAdministrationFilter == "ALL" ||
                visit.administrationId == uiState.selectedAdministrationFilter

            val matchesSupervisor = uiState.selectedSupervisorFilter.isNullOrBlank() ||
                visit.employeeId == uiState.selectedSupervisorFilter

            val matchesSchool = uiState.selectedSchoolFilter.isNullOrBlank() ||
                visit.schoolId == uiState.selectedSchoolFilter

            val reviewStatus = approvalsByVisitId[visit.visitId]?.decision ?: FILTER_PENDING_REVIEW
            val matchesStatus = uiState.selectedStatusFilter.isNullOrBlank() ||
                reviewStatus == uiState.selectedStatusFilter

            matchesSearch && matchesAdmin && matchesSupervisor && matchesSchool && matchesStatus
        }
    }

    var isFilterPanelExpanded by rememberSaveable { mutableStateOf(false) }
    val activeFilterCount = (if (uiState.searchQuery.isNotBlank()) 1 else 0) +
        (if (uiState.canSelectAdministrationFilter && !uiState.selectedAdministrationFilter.isNullOrBlank() && uiState.selectedAdministrationFilter != "ALL") 1 else 0) +
        (if (!uiState.selectedSupervisorFilter.isNullOrBlank()) 1 else 0) +
        (if (!uiState.selectedSchoolFilter.isNullOrBlank()) 1 else 0) +
        (if (!uiState.selectedStatusFilter.isNullOrBlank()) 1 else 0)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        CollapsibleSearchFilterPanel(
            expanded = isFilterPanelExpanded,
            onExpandedChange = { isFilterPanelExpanded = it },
            activeFilterCount = activeFilterCount,
            testTagPrefix = "report_visits_filter"
        ) {
            // Search & Filters
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = viewModel::onSearchQueryChange,
                label = { Text("بحث في الزيارات (بالمدرسة، الموجه، الملاحظات)") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("report_visit_search"),
                singleLine = true
            )

            // Administration dropdown filter (General Admin only)
            if (uiState.canSelectAdministrationFilter) {
                var adminExpanded by remember { mutableStateOf(false) }
                val adminLabel = uiState.selectedAdministrationFilter?.let { id ->
                    uiState.administrations.find { it.administrationId == id }?.name ?: id
                } ?: "جميع الإدارات التعليمية"

                ExposedDropdownMenuBox(expanded = adminExpanded, onExpandedChange = { adminExpanded = !adminExpanded }) {
                    OutlinedTextField(
                        value = adminLabel,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("تصفية حسب الإدارة التعليمية") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = adminExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor()
                    )
                    ExposedDropdownMenu(expanded = adminExpanded, onDismissRequest = { adminExpanded = false }) {
                        DropdownMenuItem(text = { Text("جميع الإدارات التعليمية") }, onClick = {
                            viewModel.setAdministrationFilter(null)
                            adminExpanded = false
                        })
                        uiState.administrations.forEach { admin ->
                            DropdownMenuItem(text = { Text("${admin.name} (${admin.administrationId})") }, onClick = {
                                viewModel.setAdministrationFilter(admin.administrationId)
                                adminExpanded = false
                            })
                        }
                    }
                }
            }

            // Supervisor dropdown filter (includes General Supervisors who have visits in the selected/scoped administration)
            run {
                val availableSupervisors = remember(
                    uiState.supervisors,
                    uiState.visits,
                    uiState.selectedAdministrationFilter
                ) {
                    val selectedAdmin = uiState.selectedAdministrationFilter
                    if (selectedAdmin.isNullOrBlank() || selectedAdmin == "ALL") {
                        uiState.supervisors
                    } else {
                        val visitSupIdsInAdmin = uiState.visits
                            .asSequence()
                            .filter { it.administrationId == selectedAdmin }
                            .map { it.employeeId }
                            .toHashSet()
                        uiState.supervisors.filter {
                            it.administrationId == selectedAdmin || it.employeeId in visitSupIdsInAdmin
                        }
                    }
                }
                var supExpanded by remember { mutableStateOf(false) }
                val supLabel = uiState.selectedSupervisorFilter?.let { id ->
                    availableSupervisors.find { it.employeeId == id }?.let { "${it.fullName} ($id)" }
                        ?: uiState.supervisors.find { it.employeeId == id }?.let { "${it.fullName} ($id)" }
                        ?: id
                } ?: "جميع الموجهين"

                ExposedDropdownMenuBox(expanded = supExpanded, onExpandedChange = { supExpanded = !supExpanded }) {
                    OutlinedTextField(
                        value = supLabel,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("تصفية حسب الموجه") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = supExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor()
                            .testTag("report_visit_supervisor_filter")
                    )
                    ExposedDropdownMenu(expanded = supExpanded, onDismissRequest = { supExpanded = false }) {
                        DropdownMenuItem(text = { Text("جميع الموجهين") }, onClick = {
                            viewModel.setSupervisorFilter(null)
                            supExpanded = false
                        })
                        availableSupervisors.forEach { sup ->
                            DropdownMenuItem(text = { Text("${sup.fullName} (${sup.employeeId})") }, onClick = {
                                viewModel.setSupervisorFilter(sup.employeeId)
                                supExpanded = false
                            })
                        }
                    }
                }
            }

            // Status Filter Chips (derived from visit_approvals)
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    FilterChip(
                        selected = uiState.selectedStatusFilter == null,
                        onClick = { viewModel.setStatusFilter(null) },
                        label = { Text("كافة الحالات") },
                        modifier = Modifier.testTag("visit_filter_all")
                    )
                }
                item {
                    FilterChip(
                        selected = uiState.selectedStatusFilter == FILTER_PENDING_REVIEW,
                        onClick = { viewModel.setStatusFilter(FILTER_PENDING_REVIEW) },
                        label = { Text("بانتظار المراجعة") },
                        modifier = Modifier.testTag("visit_filter_pending")
                    )
                }
                item {
                    FilterChip(
                        selected = uiState.selectedStatusFilter == VisitApprovalDecision.APPROVED,
                        onClick = { viewModel.setStatusFilter(VisitApprovalDecision.APPROVED) },
                        label = { Text("معتمدة") },
                        modifier = Modifier.testTag("visit_filter_approved")
                    )
                }
                item {
                    FilterChip(
                        selected = uiState.selectedStatusFilter == VisitApprovalDecision.REJECTED,
                        onClick = { viewModel.setStatusFilter(VisitApprovalDecision.REJECTED) },
                        label = { Text("مرفوضة") },
                        modifier = Modifier.testTag("visit_filter_rejected")
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (filteredVisits.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "لا توجد زيارات تطابق معايير التصفية.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredVisits, key = { it.visitId }) { visit ->
                    VisitReportCard(
                        visit = visit,
                        approval = approvalsByVisitId[visit.visitId],
                        onClick = { viewModel.selectVisitForDetail(visit) }
                    )
                }
            }
        }
    }
}

@Composable
fun PlanReportCard(
    plan: MonthlyPlan,
    supervisorName: String,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        onClick = onClick
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "خطة شهر ${plan.month} / ${plan.year}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = getPlanStatusColor(plan.status)
                ) {
                    Text(
                        text = formatMonthlyPlanStatusArabic(plan.status),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            val adminDisplay = OrgConstants.formatAdministrationDisplay(plan.administrationId)
            Text(text = "الموجه: $supervisorName (${plan.supervisorId})", style = MaterialTheme.typography.bodyMedium)
            Text(
                text = if (plan.administrationId == OrgConstants.MINYA_AZHARI_ZONE_ID) {
                    "الجهة التنظيمية: $adminDisplay"
                } else {
                    "الإدارة التعليمية: $adminDisplay"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
            if (!plan.adminNotes.isNullOrBlank()) {
                Text(text = "ملاحظات: ${plan.adminNotes}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun VisitReportCard(
    visit: Visit,
    approval: VisitApproval? = null,
    onClick: () -> Unit
) {
    val (statusLabel, badgeColor) = when (approval?.decision) {
        VisitApprovalDecision.APPROVED -> "معتمدة" to MaterialTheme.colorScheme.primaryContainer
        VisitApprovalDecision.REJECTED -> "مرفوضة" to MaterialTheme.colorScheme.errorContainer
        else -> "بانتظار المراجعة" to MaterialTheme.colorScheme.secondaryContainer
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("visit_report_card_${visit.visitId}"),
        shape = RoundedCornerShape(12.dp),
        onClick = onClick
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = visit.schoolName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = badgeColor
                ) {
                    Text(
                        text = statusLabel,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            Text(text = "الموجه: ${visit.supervisorName}", style = MaterialTheme.typography.bodyMedium)
            Text(text = "التاريخ: ${PlanDateUtils.formatDateTimeArabicDisplay(visit.visitDate)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (visit.notes.isNotBlank()) {
                Text(text = "ملاحظات الزيارة: ${visit.notes}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun PlanReportDetailDialog(
    plan: MonthlyPlan,
    supervisors: List<User>,
    onDismiss: () -> Unit
) {
    val sup = supervisors.firstOrNull { it.employeeId == plan.supervisorId }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("تفاصيل الخطة الشهرية") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = "معرّف الخطة: ${plan.planId}", style = MaterialTheme.typography.bodyMedium)
                Text(text = "الشهر والسنة: شهر ${plan.month} لسنة ${plan.year}", style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = if (plan.administrationId == OrgConstants.MINYA_AZHARI_ZONE_ID) {
                        "الجهة التنظيمية: ${OrgConstants.MINYA_AZHARI_ZONE_NAME}"
                    } else {
                        "الإدارة التعليمية: ${plan.administrationId}"
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(text = "الموجه: ${sup?.fullName ?: plan.supervisorId}", style = MaterialTheme.typography.bodyMedium)
                Text(text = "الحالة: ${formatMonthlyPlanStatusArabic(plan.status)}", style = MaterialTheme.typography.bodyMedium)
                Text(text = "الإصدار: ${plan.version}", style = MaterialTheme.typography.bodyMedium)
                if (!plan.adminNotes.isNullOrBlank()) {
                    Text(text = "ملاحظات إدارية: ${plan.adminNotes}", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("إغلاق")
            }
        }
    )
}

@Composable
fun VisitReportDetailDialog(
    visit: Visit,
    approval: VisitApproval? = null,
    canDecide: Boolean = false,
    notesInput: String = "",
    isSubmitting: Boolean = false,
    decisionError: String? = null,
    onNotesChange: (String) -> Unit = {},
    onApprove: () -> Unit = {},
    onReject: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val statusText = when (approval?.decision) {
        VisitApprovalDecision.APPROVED -> "معتمدة (أُغلق التكليف نهائيًا)"
        VisitApprovalDecision.REJECTED -> "مرفوضة (أُعيد فتح التكليف لزيارة بديلة)"
        else -> "مسلمة - بانتظار القرار الإداري"
    }
    val canSubmitDecision = canDecide && approval == null && visit.status == VisitStatus.SUBMITTED

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        title = { Text("تفاصيل الزيارة الميدانية") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(text = "المدرسة: ${visit.schoolName}", style = MaterialTheme.typography.bodyMedium)
                Text(text = "الموجه: ${visit.supervisorName} (${visit.employeeId})", style = MaterialTheme.typography.bodyMedium)
                Text(text = "الإدارة التعليمية: ${visit.administrationId}", style = MaterialTheme.typography.bodyMedium)
                Text(text = "التكليف: ${visit.assignmentId ?: "-"}", style = MaterialTheme.typography.bodyMedium)
                Text(text = "التاريخ والوقت: ${PlanDateUtils.formatDateTimeArabicDisplay(visit.visitDate)}", style = MaterialTheme.typography.bodyMedium)
                Text(text = "حالة الاعتماد: $statusText", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(text = "الإحداثيات: خط عرض ${visit.latitude}, خط طول ${visit.longitude}", style = MaterialTheme.typography.bodyMedium)
                Text(text = "دقة GPS: ${visit.gpsAccuracyMeters} متر", style = MaterialTheme.typography.bodyMedium)
                if (visit.notes.isNotBlank()) {
                    Text(text = "ملاحظات الزيارة: ${visit.notes}", style = MaterialTheme.typography.bodyMedium)
                }

                if (approval != null) {
                    HorizontalDivider()
                    Text(
                        text = "بيانات القرار الإداري:",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(text = "متخذ القرار: ${approval.approvedBy} (${approval.approvedByRole})", style = MaterialTheme.typography.bodySmall)
                    if (!approval.notes.isNullOrBlank()) {
                        Text(text = "ملاحظات القرار: ${approval.notes}", style = MaterialTheme.typography.bodySmall)
                    }
                } else if (canSubmitDecision) {
                    HorizontalDivider()
                    OutlinedTextField(
                        value = notesInput,
                        onValueChange = onNotesChange,
                        enabled = !isSubmitting,
                        label = { Text("ملاحظات القرار الإداري (اختياري عند الاعتماد / مستحسن عند الرفض)") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("visit_decision_notes_input")
                    )
                    if (decisionError != null) {
                        Text(
                            text = decisionError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("visit_decision_error")
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onApprove,
                            enabled = !isSubmitting,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("approve_visit_button")
                        ) {
                            if (isSubmitting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            } else {
                                Text("اعتماد")
                            }
                        }
                        OutlinedButton(
                            onClick = onReject,
                            enabled = !isSubmitting,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("reject_visit_button")
                        ) {
                            Text("رفض")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSubmitting,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("إغلاق")
            }
        }
    )
}

@Composable
fun getPlanStatusColor(status: String) = when (status) {
    MonthlyPlanStatus.APPROVED -> MaterialTheme.colorScheme.primaryContainer
    MonthlyPlanStatus.PENDING_APPROVAL -> MaterialTheme.colorScheme.secondaryContainer
    MonthlyPlanStatus.CANCELLED -> MaterialTheme.colorScheme.errorContainer
    else -> MaterialTheme.colorScheme.surfaceVariant
}

fun formatMonthlyPlanStatusArabic(status: String): String = when (status) {
    MonthlyPlanStatus.DRAFT -> "مسودة"
    MonthlyPlanStatus.PENDING_APPROVAL -> "بانتظار الاعتماد"
    MonthlyPlanStatus.APPROVED -> "معتمدة"
    MonthlyPlanStatus.IN_PROGRESS -> "قيد التنفيذ"
    MonthlyPlanStatus.COMPLETED -> "مكتملة"
    MonthlyPlanStatus.OVERDUE -> "متأخرة"
    MonthlyPlanStatus.CANCELLED -> "ملغاة"
    else -> status
}
