package com.example.presentation.plans

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.domain.model.Administration
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.isAnySupervisor
import com.example.security.PlanDateUtils
import com.example.security.PlanValidator

@Composable
fun MonthlyPlanCard(
    plan: MonthlyPlan,
    currentUser: User,
    onViewAssignments: () -> Unit,
    onViewHistory: () -> Unit,
    onEditClick: () -> Unit,
    onChangeStatusClick: () -> Unit,
    onCardClick: () -> Unit
) {
    val statusColors = getMonthlyPlanStatusColors(plan.status)

    Card(
        onClick = onCardClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("plan_card_${plan.planId}"),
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
                        text = "خطة شهر ${plan.month} / ${plan.year}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "المعرّف: ${plan.planId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = statusColors.first
                ) {
                    Text(
                        text = formatMonthlyPlanStatusArabic(plan.status),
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
                    text = if (plan.administrationId == OrgConstants.MINYA_AZHARI_ZONE_ID) {
                        "الجهة: ${OrgConstants.MINYA_AZHARI_ZONE_NAME}"
                    } else {
                        "الإدارة: ${plan.administrationId}"
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "الموجه: ${plan.supervisorId}",
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            Text(
                text = "الإصدار: ${plan.version}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!plan.adminNotes.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "ملاحظات: ${plan.adminNotes}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onViewAssignments,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("plan_assignments_btn_${plan.planId}"),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Default.Assignment, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("التكليفات", style = MaterialTheme.typography.labelMedium)
                }

                val canViewHistoryAndChangeStatus = !currentUser.role.isAnySupervisor
                val canEditPlan = when (currentUser.role) {
                    UserRole.GENERAL_ADMIN, UserRole.ADMINISTRATION_MANAGER ->
                        plan.status != MonthlyPlanStatus.COMPLETED && plan.status != MonthlyPlanStatus.CANCELLED
                    UserRole.GENERAL_SUPERVISOR ->
                        plan.administrationId == OrgConstants.MINYA_AZHARI_ZONE_ID &&
                            plan.supervisorId == currentUser.employeeId &&
                            plan.status in PlanValidator.ZONE_SUPERVISOR_ALLOWED_STATUSES
                    UserRole.SUPERVISOR -> false
                }

                if (canViewHistoryAndChangeStatus) {
                    OutlinedButton(
                        onClick = onViewHistory,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("plan_history_btn_${plan.planId}"),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("السجل", style = MaterialTheme.typography.labelMedium)
                    }

                    if (plan.status != MonthlyPlanStatus.COMPLETED && plan.status != MonthlyPlanStatus.CANCELLED) {
                        FilledTonalButton(
                            onClick = onChangeStatusClick,
                            modifier = Modifier.testTag("plan_change_status_btn_${plan.planId}"),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text("الحالة", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                if (canEditPlan) {
                    IconButton(
                        onClick = onEditClick,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("plan_edit_btn_${plan.planId}")
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = "تعديل الخطة", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun PlanDetailsDialog(
    plan: MonthlyPlan,
    currentUser: User,
    onDismiss: () -> Unit,
    onViewAssignments: () -> Unit,
    onViewHistory: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("تفاصيل الخطة الشهرية (${plan.month}/${plan.year})")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DetailRow("معرّف الخطة:", plan.planId)
                DetailRow("الجهة / الإدارة:", OrgConstants.formatAdministrationDisplay(plan.administrationId))
                DetailRow("الموجه المسؤول:", plan.supervisorId)
                DetailRow("الشهر / السنة:", "${plan.month} / ${plan.year}")
                DetailRow("الحالة الحالية:", formatMonthlyPlanStatusArabic(plan.status))
                DetailRow("رقم الإصدار:", "${plan.version}")
                if (!plan.createdBy.isNullOrBlank()) {
                    DetailRow("أنشئت بواسطة:", plan.createdBy)
                }
                if (plan.createdAt != null && plan.createdAt > 0L) {
                    DetailRow("تاريخ الإنشاء:", PlanDateUtils.formatDateTimeArabicDisplay(plan.createdAt))
                }
                if (plan.updatedAt != null && plan.updatedAt > 0L) {
                    DetailRow("آخر تحديث:", PlanDateUtils.formatDateTimeArabicDisplay(plan.updatedAt))
                }
                if (!plan.adminNotes.isNullOrBlank()) {
                    DetailRow("ملاحظات الإدارة:", plan.adminNotes)
                }
            }
        },
        confirmButton = {
            Button(onClick = onViewAssignments) {
                Text("عرض التكليفات")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!currentUser.role.isAnySupervisor) {
                    OutlinedButton(onClick = onViewHistory) {
                        Text("سجل التغييرات")
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("إغلاق")
                }
            }
        }
    )
}

@Composable
fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
        Text(text = value, style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateMonthlyPlanDialog(
    uiState: MonthlyPlansUiState,
    onDismiss: () -> Unit,
    onPlanIdChange: (String) -> Unit,
    onMonthChange: (Int) -> Unit,
    onYearChange: (Int) -> Unit,
    onAdministrationChange: (String) -> Unit,
    onSupervisorChange: (String) -> Unit,
    onStatusChange: (String) -> Unit,
    onAdminNotesChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onMonthInputChange: (String) -> Unit = { str -> str.toIntOrNull()?.let(onMonthChange) },
    onYearInputChange: (String) -> Unit = { str -> str.toIntOrNull()?.let(onYearChange) }
) {
    val canSelectAdmin = uiState.currentUser.role == UserRole.GENERAL_ADMIN
    val isMonthInvalid = PlanDateUtils.parseMonthInput(uiState.createPlanMonthInput) == null
    val isYearInvalid = PlanDateUtils.parseYearInput(uiState.createPlanYearInput) == null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إنشاء خطة شهرية جديدة") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = uiState.createPlanId,
                    onValueChange = onPlanIdChange,
                    label = { Text("معرّف الخطة (Plan ID)") },
                    supportingText = if (uiState.isCreatePlanIdManuallyEdited) {
                        { Text("معرّف مخصص (لن يُستبدل تلقائيًا عند تغيير الإدارة).") }
                    } else null,
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_plan_id_input")
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = uiState.createPlanMonthInput,
                        onValueChange = onMonthInputChange,
                        label = { Text("الشهر (1-12)") },
                        isError = isMonthInvalid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("create_plan_month_input"),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = uiState.createPlanYearInput,
                        onValueChange = onYearInputChange,
                        label = { Text("السنة (2024-2100)") },
                        isError = isYearInvalid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("create_plan_year_input"),
                        singleLine = true
                    )
                }

                if (canSelectAdmin) {
                    var adminDropdownExpanded by remember { mutableStateOf(false) }
                    val activeAdmins = remember(uiState.administrations) {
                        uiState.administrations.filter { it.isActive }.ifEmpty { uiState.administrations }
                    }
                    ExposedDropdownMenuBox(
                        expanded = adminDropdownExpanded,
                        onExpandedChange = { adminDropdownExpanded = !adminDropdownExpanded }
                    ) {
                        val selectedAdminDisplay = when {
                            uiState.createPlanAdministrationId == OrgConstants.MINYA_AZHARI_ZONE_ID ->
                                OrgConstants.MINYA_AZHARI_ZONE_NAME
                            else -> activeAdmins.firstOrNull {
                                it.administrationId == uiState.createPlanAdministrationId
                            }?.let { "${it.name} (${it.administrationId})" }
                                ?: uiState.createPlanAdministrationId
                        }
                        OutlinedTextField(
                            value = selectedAdminDisplay,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("الإدارة التعليمية / الجهة") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = adminDropdownExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor()
                                .testTag("create_plan_admin_dropdown")
                        )
                        ExposedDropdownMenu(
                            expanded = adminDropdownExpanded,
                            onDismissRequest = { adminDropdownExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("${OrgConstants.MINYA_AZHARI_ZONE_NAME} (خطط الموجه العام)") },
                                onClick = {
                                    onAdministrationChange(OrgConstants.MINYA_AZHARI_ZONE_ID)
                                    adminDropdownExpanded = false
                                }
                            )
                            activeAdmins.forEach { admin ->
                                DropdownMenuItem(
                                    text = { Text("${admin.name} (${admin.administrationId})") },
                                    onClick = {
                                        onAdministrationChange(admin.administrationId)
                                        adminDropdownExpanded = false
                                    }
                                )
                            }
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = OrgConstants.formatAdministrationDisplay(uiState.currentUser.administrationId),
                        onValueChange = {},
                        enabled = false,
                        label = { Text("الإدارة التعليمية (مقيدة بحسابك)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Supervisor Dropdown
                var supDropdownExpanded by remember { mutableStateOf(false) }
                val currentAdmin = if (canSelectAdmin) uiState.createPlanAdministrationId else uiState.currentUser.administrationId
                val filteredSupervisors = remember(uiState.supervisors, currentAdmin) {
                    uiState.supervisors.filter {
                        PlanValidator.canSupervisorBeAssignedToPlan(it, currentAdmin) &&
                            it.isActive &&
                            it.isApproved
                    }
                }

                ExposedDropdownMenuBox(
                    expanded = supDropdownExpanded,
                    onExpandedChange = { supDropdownExpanded = !supDropdownExpanded }
                ) {
                    val selectedSup = filteredSupervisors.firstOrNull { it.employeeId == uiState.createPlanSupervisorId }
                    OutlinedTextField(
                        value = selectedSup?.let { "${it.fullName} (${it.employeeId})" } ?: uiState.createPlanSupervisorId,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("الموجه المكلف") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = supDropdownExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor()
                            .testTag("create_plan_supervisor_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = supDropdownExpanded,
                        onDismissRequest = { supDropdownExpanded = false }
                    ) {
                        if (filteredSupervisors.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text("لا يوجد موجهون متاحون لهذه الإدارة") },
                                onClick = { supDropdownExpanded = false },
                                enabled = false
                            )
                        } else {
                            filteredSupervisors.forEach { sup ->
                                DropdownMenuItem(
                                    text = { Text("${sup.fullName} (${sup.employeeId})") },
                                    onClick = {
                                        onSupervisorChange(sup.employeeId)
                                        supDropdownExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                // Initial Status Dropdown
                var statusDropdownExpanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(
                    expanded = statusDropdownExpanded,
                    onExpandedChange = { statusDropdownExpanded = !statusDropdownExpanded }
                ) {
                    OutlinedTextField(
                        value = formatMonthlyPlanStatusArabic(uiState.createPlanStatus),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("حالة الخطة المبدئية") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = statusDropdownExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor()
                            .testTag("create_plan_status_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = statusDropdownExpanded,
                        onDismissRequest = { statusDropdownExpanded = false }
                    ) {
                        listOf(MonthlyPlanStatus.DRAFT, MonthlyPlanStatus.PENDING_APPROVAL, MonthlyPlanStatus.APPROVED).forEach { st ->
                            DropdownMenuItem(
                                text = { Text(formatMonthlyPlanStatusArabic(st)) },
                                onClick = {
                                    onStatusChange(st)
                                    statusDropdownExpanded = false
                                }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = uiState.createPlanAdminNotes,
                    onValueChange = onAdminNotesChange,
                    label = { Text("ملاحظات إدارية (اختياري)") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_plan_notes_input")
                )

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
                enabled = !uiState.isCreateSubmitting,
                modifier = Modifier.testTag("create_plan_submit_btn")
            ) {
                Text("إنشاء الخطة")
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
fun EditMonthlyPlanDialog(
    uiState: MonthlyPlansUiState,
    onDismiss: () -> Unit,
    onMonthChange: (Int) -> Unit,
    onYearChange: (Int) -> Unit,
    onSupervisorChange: (String) -> Unit,
    onAdminNotesChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onMonthInputChange: (String) -> Unit = { str -> str.toIntOrNull()?.let(onMonthChange) },
    onYearInputChange: (String) -> Unit = { str -> str.toIntOrNull()?.let(onYearChange) },
    onStatusChange: (String) -> Unit = {}
) {
    val plan = uiState.editingPlan ?: return
    val isGeneralSupervisor = uiState.currentUser.role == UserRole.GENERAL_SUPERVISOR
    val isMonthInvalid = PlanDateUtils.parseMonthInput(uiState.editPlanMonthInput) == null
    val isYearInvalid = PlanDateUtils.parseYearInput(uiState.editPlanYearInput) == null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("تعديل بيانات الخطة الشهرية (${plan.planId})") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = uiState.editPlanMonthInput,
                        onValueChange = onMonthInputChange,
                        label = { Text("الشهر (1-12)") },
                        isError = isMonthInvalid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("edit_plan_month_input"),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = uiState.editPlanYearInput,
                        onValueChange = onYearInputChange,
                        label = { Text("السنة (2024-2100)") },
                        isError = isYearInvalid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("edit_plan_year_input"),
                        singleLine = true
                    )
                }

                if (isGeneralSupervisor) {
                    Text(
                        text = "حالة الخطة",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PlanValidator.ZONE_SUPERVISOR_ALLOWED_STATUSES.forEach { st ->
                            FilterChip(
                                selected = uiState.editPlanStatus == st,
                                onClick = { onStatusChange(st) },
                                label = { Text(formatMonthlyPlanStatusArabic(st)) },
                                modifier = Modifier.testTag("edit_plan_status_chip_$st")
                            )
                        }
                    }
                } else {
                    var supDropdownExpanded by remember { mutableStateOf(false) }
                    val supervisorsInAdmin = remember(uiState.supervisors, plan.administrationId) {
                        uiState.supervisors.filter {
                            PlanValidator.canSupervisorBeAssignedToPlan(it, plan.administrationId) &&
                                it.isActive &&
                                it.isApproved
                        }
                    }

                    ExposedDropdownMenuBox(
                        expanded = supDropdownExpanded,
                        onExpandedChange = { supDropdownExpanded = !supDropdownExpanded }
                    ) {
                        val selectedSup = supervisorsInAdmin.firstOrNull { it.employeeId == uiState.editPlanSupervisorId }
                        OutlinedTextField(
                            value = selectedSup?.let { "${it.fullName} (${it.employeeId})" } ?: uiState.editPlanSupervisorId,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("الموجه المكلف") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = supDropdownExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor()
                                .testTag("edit_plan_supervisor_dropdown")
                        )
                        ExposedDropdownMenu(
                            expanded = supDropdownExpanded,
                            onDismissRequest = { supDropdownExpanded = false }
                        ) {
                            if (supervisorsInAdmin.isEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("لا يوجد موجهون متاحون لهذه الجهة") },
                                    onClick = { supDropdownExpanded = false },
                                    enabled = false
                                )
                            } else {
                                supervisorsInAdmin.forEach { sup ->
                                    DropdownMenuItem(
                                        text = { Text("${sup.fullName} (${sup.employeeId})") },
                                        onClick = {
                                            onSupervisorChange(sup.employeeId)
                                            supDropdownExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = uiState.editPlanAdminNotes,
                        onValueChange = onAdminNotesChange,
                        label = { Text("الملاحظات الإدارية") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("edit_plan_notes_input")
                    )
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
                modifier = Modifier.testTag("edit_plan_submit_btn")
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChangePlanStatusDialog(
    uiState: MonthlyPlansUiState,
    onDismiss: () -> Unit,
    onTargetStatusSelected: (String) -> Unit,
    onAdminNotesChange: (String) -> Unit,
    onSubmit: () -> Unit
) {
    val plan = uiState.statusTargetPlan ?: return

    val allowedTransitions = remember(plan.status) {
        when (plan.status) {
            MonthlyPlanStatus.DRAFT -> listOf(MonthlyPlanStatus.PENDING_APPROVAL, MonthlyPlanStatus.APPROVED, MonthlyPlanStatus.CANCELLED)
            MonthlyPlanStatus.PENDING_APPROVAL -> listOf(MonthlyPlanStatus.APPROVED, MonthlyPlanStatus.DRAFT, MonthlyPlanStatus.CANCELLED)
            MonthlyPlanStatus.APPROVED -> listOf(MonthlyPlanStatus.IN_PROGRESS, MonthlyPlanStatus.COMPLETED, MonthlyPlanStatus.OVERDUE, MonthlyPlanStatus.CANCELLED)
            MonthlyPlanStatus.IN_PROGRESS -> listOf(MonthlyPlanStatus.COMPLETED, MonthlyPlanStatus.OVERDUE, MonthlyPlanStatus.CANCELLED)
            MonthlyPlanStatus.OVERDUE -> listOf(MonthlyPlanStatus.IN_PROGRESS, MonthlyPlanStatus.COMPLETED, MonthlyPlanStatus.CANCELLED)
            else -> emptyList()
        }
    }

    var showConfirmation by remember { mutableStateOf(false) }

    if (showConfirmation) {
        AlertDialog(
            onDismissRequest = { showConfirmation = false },
            title = { Text("تأكيد تغيير حالة الخطة") },
            text = {
                Text("هل أنت متأكد من تغيير حالة الخطة '${plan.planId}' من ${formatMonthlyPlanStatusArabic(plan.status)} إلى ${formatMonthlyPlanStatusArabic(uiState.targetStatus)}؟")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showConfirmation = false
                        onSubmit()
                    },
                    modifier = Modifier.testTag("confirm_status_change_btn")
                ) {
                    Text("نعم، تأكيد")
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmation = false }) {
                    Text("تراجع")
                }
            }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("تغيير حالة الخطة (${plan.planId})") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "الحالة الحالية: ${formatMonthlyPlanStatusArabic(plan.status)}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    text = "اختر الحالة المستهدفة:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                allowedTransitions.forEach { target ->
                    val isSelected = uiState.targetStatus == target
                    Card(
                        onClick = { onTargetStatusSelected(target) },
                        colors = CardDefaults.cardColors(
                            containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("target_status_option_$target")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = { onTargetStatusSelected(target) }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = formatMonthlyPlanStatusArabic(target),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = uiState.statusAdminNotes,
                    onValueChange = onAdminNotesChange,
                    label = { Text("ملاحظات إدارية للحالة") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("status_notes_input")
                )

                if (uiState.statusFormError != null) {
                    Text(
                        text = uiState.statusFormError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                if (uiState.isStatusSubmitting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { showConfirmation = true },
                enabled = uiState.targetStatus.isNotBlank() && !uiState.isStatusSubmitting,
                modifier = Modifier.testTag("change_status_submit_btn")
            ) {
                Text("تغيير الحالة")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !uiState.isStatusSubmitting) {
                Text("إلغاء")
            }
        }
    )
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

fun getMonthlyPlanStatusColors(status: String): Pair<Color, Color> = when (status) {
    MonthlyPlanStatus.DRAFT -> Color(0xFFECEFF1) to Color(0xFF455A64)
    MonthlyPlanStatus.PENDING_APPROVAL -> Color(0xFFFFF3E0) to Color(0xFFE65100)
    MonthlyPlanStatus.APPROVED -> Color(0xFFE3F2FD) to Color(0xFF1565C0)
    MonthlyPlanStatus.IN_PROGRESS -> Color(0xFFE0F2F1) to Color(0xFF00695C)
    MonthlyPlanStatus.COMPLETED -> Color(0xFFE8F5E9) to Color(0xFF2E7D32)
    MonthlyPlanStatus.OVERDUE -> Color(0xFFFFEBEE) to Color(0xFFC62828)
    MonthlyPlanStatus.CANCELLED -> Color(0xFFCFD8DC) to Color(0xFF37474F)
    else -> Color(0xFFEEEEEE) to Color(0xFF212121)
}
