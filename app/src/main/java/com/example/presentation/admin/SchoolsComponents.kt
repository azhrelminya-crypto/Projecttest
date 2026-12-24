package com.example.presentation.admin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.domain.model.Administration
import com.example.domain.model.School
import com.example.presentation.common.CollapsibleSearchFilterPanel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SchoolsTabContent(
    uiState: SchoolsUiState,
    canSelectAdministration: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onAdministrationFilterChange: (String?) -> Unit,
    onRefresh: () -> Unit,
    onEditClick: (School) -> Unit,
    onDismissDialog: () -> Unit,
    onSchoolIdChange: (String) -> Unit,
    onNameChange: (String) -> Unit,
    onTypeChange: (String) -> Unit,
    onAdministrationIdChange: (String) -> Unit,
    onAddressChange: (String) -> Unit,
    onLatitudeChange: (String) -> Unit,
    onLongitudeChange: (String) -> Unit,
    onActiveChange: (Boolean) -> Unit,
    onSaveClick: () -> Unit,
    onClearMessages: () -> Unit
) {
    if (uiState.isAccessDenied) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag("schools_access_denied_state"),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(24.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = "غير مصرح بالوصول",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(48.dp)
                )
                Text(
                    text = uiState.errorMessage ?: "ليس لديك صلاحية للوصول إلى المدارس.",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center
                )
            }
        }
        return
    }

    val filteredSchools = remember(uiState.schools, uiState.searchQuery) {
        if (uiState.searchQuery.isBlank()) {
            uiState.schools
        } else {
            uiState.schools.filter {
                it.name.contains(uiState.searchQuery, ignoreCase = true) ||
                    it.schoolId.contains(uiState.searchQuery, ignoreCase = true) ||
                    it.address.contains(uiState.searchQuery, ignoreCase = true) ||
                    it.administrationId.contains(uiState.searchQuery, ignoreCase = true)
            }
        }
    }

    var isFilterPanelExpanded by rememberSaveable { mutableStateOf(false) }
    val activeFilterCount = (if (uiState.searchQuery.isNotBlank()) 1 else 0) +
        (if (canSelectAdministration && !uiState.selectedAdministrationFilter.isNullOrBlank() && uiState.selectedAdministrationFilter != "ALL") 1 else 0)

    Column(modifier = Modifier.fillMaxSize()) {
        CollapsibleSearchFilterPanel(
            expanded = isFilterPanelExpanded,
            onExpandedChange = { isFilterPanelExpanded = it },
            activeFilterCount = activeFilterCount,
            testTagPrefix = "schools_filter",
            trailingAction = {
                FilledTonalIconButton(
                    onClick = onRefresh,
                    enabled = !uiState.isRefreshing,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("schools_refresh_btn")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "تحديث المدارس")
                }
            }
        ) {
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchQueryChange,
                label = { Text("بحث عن مدرسة أو معهد (بالاسم أو المعرّف أو العنوان)") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("school_search_input"),
                singleLine = true
            )

            if (canSelectAdministration) {
                var expanded by remember { mutableStateOf(false) }
                val currentFilterLabel = if (uiState.selectedAdministrationFilter.isNullOrBlank() || uiState.selectedAdministrationFilter == "ALL") {
                    "جميع الإدارات التعليمية"
                } else {
                    uiState.administrations.find { it.administrationId == uiState.selectedAdministrationFilter }?.name
                        ?: uiState.selectedAdministrationFilter
                }

                ExposedDropdownMenuBox(
                    expanded = expanded,
                    onExpandedChange = { expanded = !expanded },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = currentFilterLabel,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("تصفية حسب الإدارة التعليمية") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor()
                            .testTag("school_admin_filter_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("جميع الإدارات التعليمية") },
                            onClick = {
                                onAdministrationFilterChange(null)
                                expanded = false
                            }
                        )
                        uiState.administrations.forEach { admin ->
                            DropdownMenuItem(
                                text = { Text("${admin.name} (${admin.administrationId})") },
                                onClick = {
                                    onAdministrationFilterChange(admin.administrationId)
                                    expanded = false
                                }
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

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
                        text = uiState.errorMessage ?: "تعذر الاتصال بالخادم؛ يتم عرض المدارس المحفوظة محليًا (غير محدثة من الخادم).",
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
        } else if (!uiState.isServerVerified && !uiState.isRefreshing && uiState.errorMessage == null && filteredSchools.isNotEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("schools_unverified_cache_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.SyncProblem,
                        contentDescription = "غير متحقق من الخادم",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "المدارس المعروضة من التخزين المحلي ولم يُتحقق من حداثتها من الخادم بعد.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onRefresh) {
                        Text("تحقق")
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (uiState.successMessage != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("school_success_banner")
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

        if (uiState.errorMessage != null && !uiState.isOfflineCached) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("school_error_banner")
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

        if (uiState.isRefreshing) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (filteredSchools.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "لا توجد مدارس أو معاهد مسجلة.",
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
                items(filteredSchools, key = { it.schoolId }) { school ->
                    SchoolCard(school = school, onEditClick = { onEditClick(school) })
                }
            }
        }
    }

    if (uiState.isDialogVisible) {
        SchoolDialog(
            uiState = uiState,
            onDismiss = onDismissDialog,
            onSchoolIdChange = onSchoolIdChange,
            onNameChange = onNameChange,
            onTypeChange = onTypeChange,
            onAdministrationIdChange = onAdministrationIdChange,
            onAddressChange = onAddressChange,
            onLatitudeChange = onLatitudeChange,
            onLongitudeChange = onLongitudeChange,
            onActiveChange = onActiveChange,
            onSave = onSaveClick
        )
    }
}

@Composable
fun SchoolCard(
    school: School,
    onEditClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("school_item_${school.schoolId}"),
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = school.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = if (school.type == "SCHOOL") MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.tertiaryContainer
                        ) {
                            Text(
                                text = if (school.type == "SCHOOL") "مدرسة" else "معهد",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "المعرّف: ${school.schoolId} | الإدارة: ${school.administrationId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onEditClick,
                    modifier = Modifier.testTag("edit_school_${school.schoolId}")
                ) {
                    Icon(Icons.Default.Edit, contentDescription = "تعديل المدرسة")
                }
            }

            if (school.address.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "العنوان: ${school.address}",
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "الإحداثيات: (${school.latitude}, ${school.longitude})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = if (school.isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer
                ) {
                    Text(
                        text = if (school.isActive) "نشط" else "متوقف",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        color = if (school.isActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SchoolDialog(
    uiState: SchoolsUiState,
    onDismiss: () -> Unit,
    onSchoolIdChange: (String) -> Unit,
    onNameChange: (String) -> Unit,
    onTypeChange: (String) -> Unit,
    onAdministrationIdChange: (String) -> Unit,
    onAddressChange: (String) -> Unit,
    onLatitudeChange: (String) -> Unit,
    onLongitudeChange: (String) -> Unit,
    onActiveChange: (Boolean) -> Unit,
    onSave: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (uiState.isEditing) "تعديل بيانات المدرسة" else "إضافة مدرسة أو معهد جديد") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = uiState.dialogSchoolId,
                    onValueChange = onSchoolIdChange,
                    label = { Text("معرّف المدرسة (مثال: sch_101)") },
                    enabled = !uiState.isEditing,
                    isError = uiState.schoolIdError != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dialog_school_id_input"),
                    singleLine = true
                )
                if (uiState.schoolIdError != null) {
                    Text(uiState.schoolIdError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                }

                OutlinedTextField(
                    value = uiState.dialogName,
                    onValueChange = onNameChange,
                    label = { Text("اسم المدرسة / المعهد") },
                    isError = uiState.nameError != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dialog_school_name_input"),
                    singleLine = true
                )
                if (uiState.nameError != null) {
                    Text(uiState.nameError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                }

                // Type selector: SCHOOL vs INSTITUTE (immutable after creation to protect historical links)
                val canEditType = !uiState.isEditing
                Text("نوع المؤسسة:", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = uiState.dialogType == "SCHOOL",
                            onClick = { if (canEditType) onTypeChange("SCHOOL") },
                            enabled = canEditType,
                            modifier = Modifier.testTag("dialog_type_school_radio")
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("مدرسة (SCHOOL)")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = uiState.dialogType == "INSTITUTE",
                            onClick = { if (canEditType) onTypeChange("INSTITUTE") },
                            enabled = canEditType,
                            modifier = Modifier.testTag("dialog_type_institute_radio")
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("معهد (INSTITUTE)")
                    }
                }
                if (!canEditType) {
                    Text(
                        "لا يمكن تغيير نوع المؤسسة بعد إنشائها لحماية سلامة العلاقات والبيانات التاريخية.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Administration dropdown
                var adminExpanded by remember { mutableStateOf(false) }
                val canEditAdmin = !uiState.isEditing || uiState.canChangeAdministration
                val selectedAdminName = uiState.administrations.find {
                    it.administrationId.equals(uiState.dialogAdministrationId, ignoreCase = true)
                }?.name ?: uiState.dialogAdministrationId

                ExposedDropdownMenuBox(
                    expanded = canEditAdmin && adminExpanded,
                    onExpandedChange = { if (canEditAdmin) adminExpanded = !adminExpanded },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = if (uiState.dialogAdministrationId.isBlank()) "اختر الإدارة التعليمية" else "$selectedAdminName (${uiState.dialogAdministrationId})",
                        onValueChange = {},
                        readOnly = true,
                        enabled = canEditAdmin,
                        label = { Text("الإدارة التعليمية التابعة لها") },
                        trailingIcon = if (canEditAdmin) {
                            { ExposedDropdownMenuDefaults.TrailingIcon(expanded = adminExpanded) }
                        } else null,
                        isError = uiState.administrationIdError != null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor()
                            .testTag("dialog_school_admin_dropdown")
                    )
                    if (canEditAdmin) {
                        ExposedDropdownMenu(
                            expanded = adminExpanded,
                            onDismissRequest = { adminExpanded = false }
                        ) {
                            uiState.administrations.forEach { admin ->
                                DropdownMenuItem(
                                    text = { Text("${admin.name} (${admin.administrationId})") },
                                    onClick = {
                                        onAdministrationIdChange(admin.administrationId)
                                        adminExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }
                if (uiState.administrationIdError != null) {
                    Text(uiState.administrationIdError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                }

                OutlinedTextField(
                    value = uiState.dialogAddress,
                    onValueChange = onAddressChange,
                    label = { Text("العنوان") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dialog_school_address_input"),
                    singleLine = true
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = uiState.dialogLatitude,
                        onValueChange = onLatitudeChange,
                        label = { Text("خط العرض (Latitude)") },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("dialog_school_lat_input"),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = uiState.dialogLongitude,
                        onValueChange = onLongitudeChange,
                        label = { Text("خط الطول (Longitude)") },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("dialog_school_lng_input"),
                        singleLine = true
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("حالة النشاط (مفعل)", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = uiState.dialogIsActive,
                        onCheckedChange = onActiveChange,
                        modifier = Modifier.testTag("dialog_school_active_switch")
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSave,
                enabled = !uiState.isLoading,
                modifier = Modifier.testTag("dialog_school_save_button")
            ) {
                if (uiState.isLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Text("حفظ")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("dialog_school_cancel_button")) {
                Text("إلغاء")
            }
        }
    )
}
