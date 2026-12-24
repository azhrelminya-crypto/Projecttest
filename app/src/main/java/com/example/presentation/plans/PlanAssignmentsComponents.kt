package com.example.presentation.plans

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.School
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.isAnySupervisor
import com.example.presentation.common.CollapsibleSearchFilterPanel
import com.example.security.PlanDateUtils
import com.example.security.PlanValidator

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlanAssignmentsView(
    uiState: PlanAssignmentsUiState,
    onBackClick: () -> Unit,
    onRefresh: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onStatusFilterChange: (String?) -> Unit,
    onAssignmentClick: (PlanAssignment) -> Unit,
    onDismissDetail: () -> Unit = {},
    onOpenCreateDialog: () -> Unit,
    onOpenEditDialog: (PlanAssignment) -> Unit,
    onDismissCreateDialog: () -> Unit,
    onCreateSchoolChange: (String) -> Unit,
    onCreateTargetDateChange: (Long) -> Unit,
    onCreateStatusChange: (String) -> Unit,
    onSubmitCreate: () -> Unit,
    onDismissEditDialog: () -> Unit,
    onEditSchoolChange: (String) -> Unit,
    onEditTargetDateChange: (Long) -> Unit,
    onEditStatusChange: (String) -> Unit,
    onSubmitEdit: () -> Unit,
    onClearMessages: () -> Unit,
    onSchoolFilterChange: (String?) -> Unit = {},
    onCreateTargetDateInputChange: (String) -> Unit = { str -> PlanDateUtils.parseStrictDateToMillis(str)?.let(onCreateTargetDateChange) },
    onEditTargetDateInputChange: (String) -> Unit = { str -> PlanDateUtils.parseStrictDateToMillis(str)?.let(onEditTargetDateChange) },
    onCreateAdministrationChange: (String) -> Unit = {},
    onEditAdministrationChange: (String) -> Unit = {},
    onRecordVisitForAssignment: ((PlanAssignment) -> Unit)? = null
) {
    BackHandler(onBack = onBackClick)

    val filteredAssignments = remember(
        uiState.assignments,
        uiState.allSchools,
        uiState.searchQuery,
        uiState.selectedStatusFilter,
        uiState.selectedSchoolFilter
    ) {
        uiState.assignments.filter { asg ->
            val schoolName = uiState.allSchools.firstOrNull { it.schoolId == asg.schoolId }?.name.orEmpty()
            val matchesSearch = uiState.searchQuery.isBlank() ||
                asg.assignmentId.contains(uiState.searchQuery, ignoreCase = true) ||
                asg.schoolId.contains(uiState.searchQuery, ignoreCase = true) ||
                schoolName.contains(uiState.searchQuery, ignoreCase = true)
            val matchesSchool = uiState.selectedSchoolFilter == null || asg.schoolId == uiState.selectedSchoolFilter
            val matchesStatus = uiState.selectedStatusFilter == null || asg.status == uiState.selectedStatusFilter
            matchesSearch && matchesSchool && matchesStatus
        }
    }

    val canManage = when (uiState.currentUser.role) {
        UserRole.GENERAL_ADMIN -> true
        UserRole.ADMINISTRATION_MANAGER -> uiState.planAdministrationId == uiState.currentUser.administrationId
        UserRole.GENERAL_SUPERVISOR ->
            uiState.isZonePlan &&
                uiState.planSupervisorId == uiState.currentUser.employeeId &&
                uiState.planStatus in PlanValidator.ZONE_SUPERVISOR_ALLOWED_STATUSES
        UserRole.SUPERVISOR -> false
    }
    val isPlanClosed = uiState.planStatus == MonthlyPlanStatus.COMPLETED || uiState.planStatus == MonthlyPlanStatus.CANCELLED

    Scaffold(
        floatingActionButton = {
            if (canManage && !isPlanClosed && !uiState.isAccessDenied) {
                FloatingActionButton(
                    onClick = onOpenCreateDialog,
                    modifier = Modifier.testTag("add_assignment_fab"),
                    containerColor = MaterialTheme.colorScheme.primary
                ) {
                    Icon(Icons.Default.Add, contentDescription = "إضافة تكليف زيارة")
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Header with Back button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBackClick,
                    modifier = Modifier.testTag("assignments_back_btn")
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "العودة إلى الخطط")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "تكليفات الخطة (${uiState.planMonth}/${uiState.planYear})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "الخطة: ${uiState.planId} | الموجه: ${uiState.planSupervisorId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!uiState.isAccessDenied) {
                    IconButton(onClick = onRefresh, modifier = Modifier.testTag("assignments_refresh_btn")) {
                        Icon(Icons.Default.Refresh, contentDescription = "تحديث التكليفات")
                    }
                }
            }

            if (uiState.isAccessDenied) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .testTag("assignments_access_denied_card")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Security,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = uiState.errorMessage ?: "ليس لديك صلاحية للوصول إلى تكليفات هذه الخطة.",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                return@Scaffold
            }

            var isFilterPanelExpanded by rememberSaveable { mutableStateOf(false) }
            val activeFilterCount = (if (uiState.searchQuery.isNotBlank()) 1 else 0) +
                (if (!uiState.selectedSchoolFilter.isNullOrBlank()) 1 else 0) +
                (if (!uiState.selectedStatusFilter.isNullOrBlank()) 1 else 0)

            CollapsibleSearchFilterPanel(
                expanded = isFilterPanelExpanded,
                onExpandedChange = { isFilterPanelExpanded = it },
                activeFilterCount = activeFilterCount,
                testTagPrefix = "assignments_filter"
            ) {
                // Search Bar
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = onSearchQueryChange,
                    label = { Text("بحث عن تكليف (بالمدرسة أو المعرّف)") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("assignment_search_input"),
                    singleLine = true
                )

                if (uiState.allSchools.isNotEmpty()) {
                    var schoolFilterExpanded by remember { mutableStateOf(false) }
                    val currentSchoolLabel = if (uiState.selectedSchoolFilter.isNullOrBlank()) {
                        "جميع المدارس"
                    } else {
                        uiState.allSchools.firstOrNull { it.schoolId == uiState.selectedSchoolFilter }?.name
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
                            label = { Text("تصفية حسب المدرسة") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = schoolFilterExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor()
                                .testTag("assignment_school_filter_dropdown")
                        )
                        ExposedDropdownMenu(
                            expanded = schoolFilterExpanded,
                            onDismissRequest = { schoolFilterExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("جميع المدارس") },
                                onClick = {
                                    onSchoolFilterChange(null)
                                    schoolFilterExpanded = false
                                }
                            )
                            uiState.allSchools.forEach { school ->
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

                // Status Filter Chips
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item {
                        FilterChip(
                            selected = uiState.selectedStatusFilter == null,
                            onClick = { onStatusFilterChange(null) },
                            label = { Text("الكل") },
                            modifier = Modifier.testTag("filter_assignment_all")
                        )
                    }
                    items(listOf(
                        PlanAssignmentStatus.UPCOMING,
                        PlanAssignmentStatus.DUE_TODAY,
                        PlanAssignmentStatus.OVERDUE,
                        PlanAssignmentStatus.COMPLETED,
                        PlanAssignmentStatus.EXEMPTED
                    )) { status ->
                        FilterChip(
                            selected = uiState.selectedStatusFilter == status,
                            onClick = { onStatusFilterChange(status) },
                            label = { Text(formatAssignmentStatusArabic(status)) },
                            modifier = Modifier.testTag("filter_assignment_$status")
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
                            text = uiState.errorMessage ?: "تعذر الاتصال بالخادم؛ يتم عرض التكليفات المحفوظة محليًا (غير محدثة من الخادم).",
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

            if (filteredAssignments.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (uiState.assignments.isEmpty()) "لا توجد تكليفات مسجلة لهذه الخطة حتى الآن." else "لا توجد تكليفات تطابق البحث.",
                        style = MaterialTheme.typography.bodyMedium,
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
                    items(filteredAssignments, key = { it.assignmentId }) { asg ->
                        PlanAssignmentCard(
                            assignment = asg,
                            school = uiState.allSchools.firstOrNull { it.schoolId == asg.schoolId },
                            administrationName = uiState.administrations.firstOrNull { it.administrationId == asg.administrationId }?.name,
                            currentUser = uiState.currentUser,
                            canManage = canManage,
                            onEditClick = { onOpenEditDialog(asg) },
                            onCardClick = { onAssignmentClick(asg) },
                            onRecordVisitClick = if (
                                onRecordVisitForAssignment != null &&
                                !isPlanClosed &&
                                uiState.currentUser.role.isAnySupervisor &&
                                com.example.security.VisitValidator.isAssignmentEligibleForVisit(asg.status)
                            ) {
                                { onRecordVisitForAssignment(asg) }
                            } else {
                                null
                            }
                        )
                    }
                }
            }
        }
    }

    // Dialogs
    if (uiState.isCreateDialogVisible) {
        CreateAssignmentDialog(
            uiState = uiState,
            onDismiss = onDismissCreateDialog,
            onAdministrationChange = onCreateAdministrationChange,
            onSchoolChange = onCreateSchoolChange,
            onTargetDateInputChange = onCreateTargetDateInputChange,
            onStatusChange = onCreateStatusChange,
            onSubmit = onSubmitCreate
        )
    }

    if (uiState.isEditDialogVisible && uiState.editingAssignment != null) {
        EditAssignmentDialog(
            uiState = uiState,
            onDismiss = onDismissEditDialog,
            onAdministrationChange = onEditAdministrationChange,
            onSchoolChange = onEditSchoolChange,
            onTargetDateInputChange = onEditTargetDateInputChange,
            onStatusChange = onEditStatusChange,
            onSubmit = onSubmitEdit
        )
    }

    if (uiState.selectedAssignmentForDetail != null) {
        AssignmentDetailsDialog(
            assignment = uiState.selectedAssignmentForDetail,
            school = uiState.allSchools.firstOrNull { it.schoolId == uiState.selectedAssignmentForDetail.schoolId },
            onDismiss = onDismissDetail
        )
    }
}

@Composable
fun PlanAssignmentCard(
    assignment: PlanAssignment,
    school: School?,
    currentUser: User,
    onEditClick: () -> Unit,
    onCardClick: () -> Unit,
    onRecordVisitClick: (() -> Unit)? = null,
    administrationName: String? = null,
    canManage: Boolean = currentUser.role != UserRole.SUPERVISOR
) {
    val statusColors = getAssignmentStatusColors(assignment.status)
    val isCompleted = assignment.status == PlanAssignmentStatus.COMPLETED
    val canEdit = canManage

    Card(
        onClick = onCardClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("assignment_card_${assignment.assignmentId}"),
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = school?.name ?: "المدرسة: ${assignment.schoolId}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "معرّف التكليف: ${assignment.assignmentId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = statusColors.first
                ) {
                    Text(
                        text = formatAssignmentStatusArabic(assignment.status),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColors.second
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "التاريخ المستهدف: ${PlanDateUtils.formatDateArabicDisplay(assignment.targetDate)}",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "الإصدار: ${assignment.version ?: 1}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (!assignment.administrationId.isNullOrBlank()) {
                val adminLabel = administrationName ?: assignment.administrationId
                Text(
                    text = "الإدارة التعليمية: $adminLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (!assignment.completedVisitId.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "معرّف الزيارة المعتمدة: ${assignment.completedVisitId}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            if (canEdit || onRecordVisitClick != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onRecordVisitClick != null) {
                        FilledTonalButton(
                            onClick = onRecordVisitClick,
                            modifier = Modifier.testTag("record_visit_for_assignment_${assignment.assignmentId}"),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.LocationOn, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("تسجيل زيارة", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    if (canEdit) {
                        if (isCompleted) {
                            Text(
                                text = "مكتمل (غير قابل للتعديل)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            OutlinedButton(
                                onClick = onEditClick,
                                modifier = Modifier.testTag("edit_assignment_btn_${assignment.assignmentId}"),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("تعديل التكليف", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AssignmentDetailsDialog(
    assignment: PlanAssignment,
    school: School?,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("تفاصيل تكليف الزيارة") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DetailRow("معرّف التكليف:", assignment.assignmentId)
                DetailRow("المدرسة / المعهد:", school?.name ?: assignment.schoolId)
                DetailRow("معرّف المدرسة:", assignment.schoolId)
                DetailRow("معرّف الخطة:", assignment.planId)
                DetailRow("الإدارة التعليمية:", assignment.administrationId.orEmpty())
                DetailRow("الموجه المسؤول:", assignment.supervisorId.orEmpty())
                DetailRow("التاريخ المستهدف:", PlanDateUtils.formatDateArabicDisplay(assignment.targetDate))
                DetailRow("حالة التكليف:", formatAssignmentStatusArabic(assignment.status))
                DetailRow("الإصدار:", "${assignment.version ?: 1}")
                if (!assignment.completedVisitId.isNullOrBlank()) {
                    DetailRow("معرّف الزيارة المعتمدة:", assignment.completedVisitId)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("إغلاق")
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateAssignmentDialog(
    uiState: PlanAssignmentsUiState,
    onDismiss: () -> Unit,
    onSchoolChange: (String) -> Unit,
    onTargetDateInputChange: (String) -> Unit,
    onStatusChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onAdministrationChange: (String) -> Unit = {}
) {
    var adminDropdownExpanded by remember { mutableStateOf(false) }
    var schoolDropdownExpanded by remember { mutableStateOf(false) }
    val isDateInvalid = PlanDateUtils.parseStrictDateToMillis(uiState.createTargetDateInput) == null
    val selectableSchools = remember(
        uiState.availableSchools,
        uiState.isZonePlan,
        uiState.createSelectedAdministrationId
    ) {
        if (uiState.isZonePlan) {
            uiState.availableSchools.filter {
                it.type == OrgConstants.INSTITUTE_TYPE &&
                    it.administrationId == uiState.createSelectedAdministrationId
            }
        } else {
            uiState.availableSchools
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (uiState.isZonePlan) "إضافة تكليف معهد إلى الخطة" else "إضافة تكليف مدرسة إلى الخطة") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (uiState.isZonePlan) {
                    val selectedAdminName = uiState.administrations
                        .firstOrNull { it.administrationId == uiState.createSelectedAdministrationId }
                        ?.name ?: uiState.createSelectedAdministrationId
                    ExposedDropdownMenuBox(
                        expanded = adminDropdownExpanded,
                        onExpandedChange = { adminDropdownExpanded = !adminDropdownExpanded }
                    ) {
                        OutlinedTextField(
                            value = selectedAdminName,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("الإدارة التعليمية") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = adminDropdownExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor()
                                .testTag("create_assignment_admin_dropdown")
                        )
                        ExposedDropdownMenu(
                            expanded = adminDropdownExpanded,
                            onDismissRequest = { adminDropdownExpanded = false }
                        ) {
                            if (uiState.administrations.isEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("لا توجد إدارات تعليمية نشطة") },
                                    onClick = { adminDropdownExpanded = false },
                                    enabled = false
                                )
                            } else {
                                uiState.administrations.forEach { admin ->
                                    DropdownMenuItem(
                                        text = { Text(admin.name) },
                                        onClick = {
                                            onAdministrationChange(admin.administrationId)
                                            adminDropdownExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                // School / Institute Selector
                ExposedDropdownMenuBox(
                    expanded = schoolDropdownExpanded,
                    onExpandedChange = { schoolDropdownExpanded = !schoolDropdownExpanded }
                ) {
                    val selectedSchool = selectableSchools.firstOrNull { it.schoolId == uiState.createSchoolId }
                    OutlinedTextField(
                        value = selectedSchool?.name ?: uiState.createSchoolId,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(if (uiState.isZonePlan) "المعهد الأزهري" else "المدرسة أو المعهد") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = schoolDropdownExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor()
                            .testTag("create_assignment_school_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = schoolDropdownExpanded,
                        onDismissRequest = { schoolDropdownExpanded = false }
                    ) {
                        if (selectableSchools.isEmpty()) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (uiState.isZonePlan) {
                                            "لا توجد معاهد أزهرية نشطة تابعة لهذه الإدارة"
                                        } else {
                                            "لا توجد مدارس نشطة متاحة في هذه الإدارة"
                                        }
                                    )
                                },
                                onClick = { schoolDropdownExpanded = false },
                                enabled = false
                            )
                        } else {
                            selectableSchools.forEach { s ->
                                DropdownMenuItem(
                                    text = { Text("${s.name} (${s.schoolId})") },
                                    onClick = {
                                        onSchoolChange(s.schoolId)
                                        schoolDropdownExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                // Target Date Input
                OutlinedTextField(
                    value = uiState.createTargetDateInput,
                    onValueChange = onTargetDateInputChange,
                    label = { Text("التاريخ المستهدف (yyyy/MM/dd)") },
                    isError = isDateInvalid,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_assignment_date_input"),
                    singleLine = true
                )

                // Status Dropdown (excludes COMPLETED)
                var statusDropdownExpanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(
                    expanded = statusDropdownExpanded,
                    onExpandedChange = { statusDropdownExpanded = !statusDropdownExpanded }
                ) {
                    OutlinedTextField(
                        value = formatAssignmentStatusArabic(uiState.createStatus),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("حالة التكليف المبدئية") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = statusDropdownExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor()
                            .testTag("create_assignment_status_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = statusDropdownExpanded,
                        onDismissRequest = { statusDropdownExpanded = false }
                    ) {
                        listOf(PlanAssignmentStatus.UPCOMING, PlanAssignmentStatus.DUE_TODAY, PlanAssignmentStatus.OVERDUE, PlanAssignmentStatus.EXEMPTED).forEach { st ->
                            DropdownMenuItem(
                                text = { Text(formatAssignmentStatusArabic(st)) },
                                onClick = {
                                    onStatusChange(st)
                                    statusDropdownExpanded = false
                                }
                            )
                        }
                    }
                }

                if (uiState.createFormError != null) {
                    Text(
                        text = uiState.createFormError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                if (uiState.isCreateSubmitting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSubmit,
                enabled = !uiState.isCreateSubmitting && uiState.createSchoolId.isNotBlank(),
                modifier = Modifier.testTag("create_assignment_submit_btn")
            ) {
                Text("إضافة التكليف")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !uiState.isCreateSubmitting) {
                Text("إلغاء")
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditAssignmentDialog(
    uiState: PlanAssignmentsUiState,
    onDismiss: () -> Unit,
    onSchoolChange: (String) -> Unit,
    onTargetDateInputChange: (String) -> Unit,
    onStatusChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onAdministrationChange: (String) -> Unit = {}
) {
    val asg = uiState.editingAssignment ?: return
    var adminDropdownExpanded by remember { mutableStateOf(false) }
    var schoolDropdownExpanded by remember { mutableStateOf(false) }
    val isDateInvalid = PlanDateUtils.parseStrictDateToMillis(uiState.editTargetDateInput) == null
    val selectableSchools = remember(
        uiState.availableSchools,
        uiState.isZonePlan,
        uiState.editSelectedAdministrationId
    ) {
        if (uiState.isZonePlan) {
            uiState.availableSchools.filter {
                it.type == OrgConstants.INSTITUTE_TYPE &&
                    it.administrationId == uiState.editSelectedAdministrationId
            }
        } else {
            uiState.availableSchools
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("تعديل بيانات التكليف (${asg.assignmentId})") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (uiState.isZonePlan) {
                    val selectedAdminName = uiState.administrations
                        .firstOrNull { it.administrationId == uiState.editSelectedAdministrationId }
                        ?.name ?: uiState.editSelectedAdministrationId
                    OutlinedTextField(
                        value = selectedAdminName,
                        onValueChange = {},
                        enabled = false,
                        readOnly = true,
                        label = { Text("الإدارة التعليمية (ثابتة للتكليف)") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("edit_assignment_admin_readonly")
                    )
                }

                ExposedDropdownMenuBox(
                    expanded = schoolDropdownExpanded,
                    onExpandedChange = { schoolDropdownExpanded = !schoolDropdownExpanded }
                ) {
                    val selectedSchool = selectableSchools.firstOrNull { it.schoolId == uiState.editSchoolId }
                        ?: uiState.allSchools.firstOrNull { it.schoolId == uiState.editSchoolId }
                    OutlinedTextField(
                        value = selectedSchool?.name ?: uiState.editSchoolId,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(if (uiState.isZonePlan) "المعهد الأزهري" else "المدرسة أو المعهد") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = schoolDropdownExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor()
                            .testTag("edit_assignment_school_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = schoolDropdownExpanded,
                        onDismissRequest = { schoolDropdownExpanded = false }
                    ) {
                        if (selectableSchools.isEmpty()) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (uiState.isZonePlan) {
                                            "لا توجد معاهد أزهرية نشطة تابعة لهذه الإدارة"
                                        } else {
                                            "لا توجد مدارس نشطة متاحة في هذه الإدارة"
                                        }
                                    )
                                },
                                onClick = { schoolDropdownExpanded = false },
                                enabled = false
                            )
                        } else {
                            selectableSchools.forEach { s ->
                                DropdownMenuItem(
                                    text = { Text("${s.name} (${s.schoolId})") },
                                    onClick = {
                                        onSchoolChange(s.schoolId)
                                        schoolDropdownExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = uiState.editTargetDateInput,
                    onValueChange = onTargetDateInputChange,
                    label = { Text("التاريخ المستهدف (yyyy/MM/dd)") },
                    isError = isDateInvalid,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_assignment_date_input"),
                    singleLine = true
                )

                var statusDropdownExpanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(
                    expanded = statusDropdownExpanded,
                    onExpandedChange = { statusDropdownExpanded = !statusDropdownExpanded }
                ) {
                    OutlinedTextField(
                        value = formatAssignmentStatusArabic(uiState.editStatus),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("حالة التكليف") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = statusDropdownExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor()
                            .testTag("edit_assignment_status_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = statusDropdownExpanded,
                        onDismissRequest = { statusDropdownExpanded = false }
                    ) {
                        listOf(PlanAssignmentStatus.UPCOMING, PlanAssignmentStatus.DUE_TODAY, PlanAssignmentStatus.OVERDUE, PlanAssignmentStatus.EXEMPTED).forEach { st ->
                            DropdownMenuItem(
                                text = { Text(formatAssignmentStatusArabic(st)) },
                                onClick = {
                                    onStatusChange(st)
                                    statusDropdownExpanded = false
                                }
                            )
                        }
                    }
                }

                if (uiState.editFormError != null) {
                    Text(
                        text = uiState.editFormError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                if (uiState.isEditSubmitting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSubmit,
                enabled = !uiState.isEditSubmitting,
                modifier = Modifier.testTag("edit_assignment_submit_btn")
            ) {
                Text("حفظ التعديلات")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !uiState.isEditSubmitting) {
                Text("إلغاء")
            }
        }
    )
}

fun formatAssignmentStatusArabic(status: String): String = when (status) {
    PlanAssignmentStatus.UPCOMING -> "قادم"
    PlanAssignmentStatus.DUE_TODAY -> "اليوم"
    PlanAssignmentStatus.OVERDUE -> "متأخر"
    PlanAssignmentStatus.COMPLETED -> "مكتمل"
    PlanAssignmentStatus.EXEMPTED -> "معفى"
    else -> status
}

fun getAssignmentStatusColors(status: String): Pair<Color, Color> = when (status) {
    PlanAssignmentStatus.UPCOMING -> Color(0xFFE3F2FD) to Color(0xFF1565C0)
    PlanAssignmentStatus.DUE_TODAY -> Color(0xFFFFF3E0) to Color(0xFFE65100)
    PlanAssignmentStatus.OVERDUE -> Color(0xFFFFEBEE) to Color(0xFFC62828)
    PlanAssignmentStatus.COMPLETED -> Color(0xFFE8F5E9) to Color(0xFF2E7D32)
    PlanAssignmentStatus.EXEMPTED -> Color(0xFFECEFF1) to Color(0xFF546E7A)
    else -> Color(0xFFEEEEEE) to Color(0xFF212121)
}
