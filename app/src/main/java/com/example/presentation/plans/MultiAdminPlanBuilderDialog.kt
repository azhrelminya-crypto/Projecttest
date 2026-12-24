package com.example.presentation.plans

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.domain.model.OrgConstants
import com.example.security.PlanDateUtils
import com.example.security.PlanValidator

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MultiAdminPlanBuilderDialog(
    uiState: MonthlyPlansUiState,
    onDismiss: () -> Unit,
    onPlanIdChange: (String) -> Unit,
    onMonthInputChange: (String) -> Unit,
    onYearInputChange: (String) -> Unit,
    onStatusChange: (String) -> Unit,
    onAdminSelected: (String) -> Unit,
    onSchoolSelected: (String) -> Unit,
    onTargetDateInputChange: (String) -> Unit,
    onAddDraftItem: () -> Unit,
    onRemoveDraftItem: (String) -> Unit,
    onSubmit: () -> Unit,
    onRefreshLookups: () -> Unit = {}
) {
    val activeAdmins = remember(uiState.administrations) {
        uiState.administrations.filter {
            it.isActive && PlanValidator.isValidEducationalAdministrationId(it.administrationId)
        }
    }
    val institutesInSelectedAdmin = remember(uiState.schools, uiState.builderSelectedAdminId) {
        uiState.schools.filter {
            it.type == OrgConstants.INSTITUTE_TYPE &&
                it.isActive &&
                PlanValidator.isValidEducationalAdministrationId(it.administrationId) &&
                it.administrationId == uiState.builderSelectedAdminId
        }
    }
    val groupedDrafts = remember(uiState.builderDraftItems) {
        uiState.builderDraftItems.groupBy { it.administrationId }
    }
    val isMonthInvalid = PlanDateUtils.parseMonthInput(uiState.builderMonthInput) == null
    val isYearInvalid = PlanDateUtils.parseYearInput(uiState.builderYearInput) == null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("إعداد خطة الموجه العام")
                Text(
                    text = OrgConstants.MINYA_AZHARI_ZONE_NAME,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Step 1: Plan Metadata
                OutlinedTextField(
                    value = uiState.builderPlanId,
                    onValueChange = onPlanIdChange,
                    enabled = !uiState.builderPlanAlreadyCreated && !uiState.isBuilderSubmitting,
                    label = { Text("معرّف الخطة") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("builder_plan_id_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = uiState.builderMonthInput,
                        onValueChange = onMonthInputChange,
                        enabled = !uiState.builderPlanAlreadyCreated && !uiState.isBuilderSubmitting,
                        label = { Text("الشهر (1-12)") },
                        isError = isMonthInvalid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("builder_plan_month_input")
                    )
                    OutlinedTextField(
                        value = uiState.builderYearInput,
                        onValueChange = onYearInputChange,
                        enabled = !uiState.builderPlanAlreadyCreated && !uiState.isBuilderSubmitting,
                        label = { Text("السنة (2024-2100)") },
                        isError = isYearInvalid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("builder_plan_year_input")
                    )
                }

                Text(
                    text = "حالة الخطة المبدئية:",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PlanValidator.ZONE_SUPERVISOR_ALLOWED_STATUSES.forEach { st ->
                        FilterChip(
                            selected = uiState.builderStatus == st,
                            onClick = {
                                if (!uiState.builderPlanAlreadyCreated && !uiState.isBuilderSubmitting) {
                                    onStatusChange(st)
                                }
                            },
                            enabled = !uiState.builderPlanAlreadyCreated && !uiState.isBuilderSubmitting,
                            label = { Text(formatMonthlyPlanStatusArabic(st)) },
                            modifier = Modifier.testTag("builder_status_chip_$st")
                        )
                    }
                }

                HorizontalDivider()

                // Step 2: Educational Administration -> Institutes Only
                Text(
                    text = "إضافة تكليفات المعاهد من الإدارات التعليمية",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )

                if (uiState.isBuilderLoadingLookups) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("builder_lookups_loading"),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = "جاري تحميل الإدارات التعليمية والمعاهد النشطة...",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (uiState.builderLookupError != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = uiState.builderLookupError,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("builder_lookup_error")
                            )
                            TextButton(
                                onClick = onRefreshLookups,
                                enabled = !uiState.isBuilderLoadingLookups && !uiState.isBuilderSubmitting,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("builder_retry_lookups_btn")
                            ) {
                                Text("إعادة المحاولة")
                            }
                        }
                    }
                } else if (!uiState.isBuilderLoadingLookups && (activeAdmins.isEmpty() || uiState.schools.isEmpty())) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (activeAdmins.isEmpty()) {
                                "لا توجد إدارات تعليمية نشطة متاحة حاليًا."
                            } else {
                                "لا توجد معاهد أزهرية نشطة محمّلة حاليًا."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onRefreshLookups,
                            enabled = !uiState.isBuilderSubmitting,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("builder_retry_lookups_btn")
                        ) {
                            Text("تحديث")
                        }
                    }
                }

                var adminExpanded by remember { mutableStateOf(false) }
                val selectedAdminLabel = activeAdmins.firstOrNull {
                    it.administrationId == uiState.builderSelectedAdminId
                }?.let { "${it.name} (${it.administrationId})" }
                    ?: "اختر الإدارة التعليمية أولًا"

                ExposedDropdownMenuBox(
                    expanded = adminExpanded,
                    onExpandedChange = { adminExpanded = !adminExpanded }
                ) {
                    OutlinedTextField(
                        value = selectedAdminLabel,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("1. الإدارة التعليمية") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = adminExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor()
                            .testTag("builder_admin_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = adminExpanded,
                        onDismissRequest = { adminExpanded = false }
                    ) {
                        if (activeAdmins.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text("لا توجد إدارات تعليمية نشطة") },
                                onClick = { adminExpanded = false },
                                enabled = false
                            )
                        } else {
                            activeAdmins.forEach { admin ->
                                DropdownMenuItem(
                                    text = { Text("${admin.name} (${admin.administrationId})") },
                                    onClick = {
                                        onAdminSelected(admin.administrationId)
                                        adminExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                var instituteExpanded by remember { mutableStateOf(false) }
                val selectedInstituteLabel = when {
                    uiState.builderSelectedAdminId.isBlank() -> "اختر الإدارة التعليمية أولًا"
                    institutesInSelectedAdmin.isEmpty() -> "لا توجد معاهد أزهرية نشطة في هذه الإدارة"
                    else -> institutesInSelectedAdmin.firstOrNull {
                        it.schoolId == uiState.builderSelectedSchoolId
                    }?.let { "${it.name} (${it.schoolId})" } ?: "اختر المعهد الأزهري"
                }

                ExposedDropdownMenuBox(
                    expanded = instituteExpanded,
                    onExpandedChange = {
                        if (uiState.builderSelectedAdminId.isNotBlank()) {
                            instituteExpanded = !instituteExpanded
                        }
                    }
                ) {
                    OutlinedTextField(
                        value = selectedInstituteLabel,
                        onValueChange = {},
                        readOnly = true,
                        enabled = uiState.builderSelectedAdminId.isNotBlank(),
                        label = { Text("2. المعهد الأزهري (المعاهد فقط)") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = instituteExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor()
                            .testTag("builder_institute_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = instituteExpanded,
                        onDismissRequest = { instituteExpanded = false }
                    ) {
                        if (institutesInSelectedAdmin.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text("لا توجد معاهد أزهرية نشطة في هذه الإدارة") },
                                onClick = { instituteExpanded = false },
                                enabled = false
                            )
                        } else {
                            institutesInSelectedAdmin.forEach { institute ->
                                DropdownMenuItem(
                                    text = { Text("${institute.name} (${institute.schoolId})") },
                                    onClick = {
                                        onSchoolSelected(institute.schoolId)
                                        instituteExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                val parsedTargetDate = PlanDateUtils.parseStrictDateToMillis(uiState.builderTargetDateInput)
                OutlinedTextField(
                    value = uiState.builderTargetDateInput,
                    onValueChange = onTargetDateInputChange,
                    label = { Text("3. تاريخ الزيارة المستهدف (yyyy/MM/dd)") },
                    isError = parsedTargetDate == null,
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("builder_target_date_input")
                )

                FilledTonalButton(
                    onClick = onAddDraftItem,
                    enabled = !uiState.isBuilderSubmitting &&
                        uiState.builderSelectedAdminId.isNotBlank() &&
                        uiState.builderSelectedSchoolId.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("builder_add_institute_btn")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("إضافة المعهد للخطة")
                }

                // Step 3: Grouped Review
                HorizontalDivider()
                Text(
                    text = if (groupedDrafts.isEmpty()) {
                        "المعاهد المختارة (0)"
                    } else {
                        "المعاهد المختارة (${uiState.builderDraftItems.size}) من ${groupedDrafts.size} إدارة"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )

                if (groupedDrafts.isEmpty()) {
                    Text(
                        text = "لم تتم إضافة معاهد بعد. اختر الإدارة ثم المعهد واضغط إضافة.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        groupedDrafts.forEach { (adminId, itemsInAdmin) ->
                            val adminName = itemsInAdmin.firstOrNull()?.administrationName ?: adminId
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("builder_group_admin_$adminId")
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "إدارة: $adminName ($adminId) (${itemsInAdmin.size})",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    itemsInAdmin.forEach { item ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "${item.schoolName} (${item.schoolId})",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Medium
                                                )
                                                Text(
                                                    text = "تاريخ الزيارة: ${PlanDateUtils.formatDateArabicDisplay(item.targetDateMillis)}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            IconButton(
                                                onClick = { onRemoveDraftItem(item.draftKey) },
                                                enabled = !uiState.isBuilderSubmitting,
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .testTag("builder_remove_item_${item.draftKey}")
                                            ) {
                                                Icon(
                                                    Icons.Default.Delete,
                                                    contentDescription = "إزالة المعهد من الخطة",
                                                    tint = MaterialTheme.colorScheme.error
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (uiState.builderFormError != null) {
                    Text(
                        text = uiState.builderFormError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("builder_form_error")
                    )
                }

                if (uiState.isBuilderSubmitting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSubmit,
                enabled = !uiState.isBuilderSubmitting && uiState.builderDraftItems.isNotEmpty(),
                modifier = Modifier.testTag("builder_submit_btn")
            ) {
                Text(
                    if (uiState.builderPlanAlreadyCreated) {
                        "إعادة إرسال التكليفات المتبقية"
                    } else {
                        "حفظ الخطة والتكليفات"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !uiState.isBuilderSubmitting,
                modifier = Modifier.testTag("builder_cancel_btn")
            ) {
                Text("إلغاء")
            }
        }
    )
}
