package com.example.presentation.admin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.domain.model.Administration
import com.example.domain.model.OrgConstants
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.presentation.common.CollapsibleSearchFilterPanel
import com.example.security.EmployeeIdAuthMapper
import com.example.security.PlanDateUtils
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsersTabContent(
    uiState: UsersUiState,
    onSearchQueryChange: (String) -> Unit,
    onRoleFilterChange: (UserRole?) -> Unit,
    onAdministrationFilterChange: (String?) -> Unit,
    onRefresh: () -> Unit,
    onUserClick: (User) -> Unit,
    onDismissDetail: () -> Unit,
    onClearError: () -> Unit,
    onAddSupervisorClick: (() -> Unit)? = null,
    onDismissAddSupervisorDialog: () -> Unit = {},
    onCreateSupervisor: (employeeId: String, fullName: String, administrationId: String, password: String, specialization: String?, phone: String?, role: UserRole) -> Unit = { _, _, _, _, _, _, _ -> },
    onClearSuccess: () -> Unit = {}
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        if (uiState.isAccessDenied) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("users_access_denied_state"),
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
                        text = uiState.errorMessage ?: "ليس لديك صلاحية للوصول إلى دليل المستخدمين.",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center
                    )
                }
            }
            return@CompositionLocalProvider
        }

        val currentUser = uiState.currentUser
        val adminNamesMap = remember(uiState.administrations) {
            uiState.administrations.associateBy({ it.administrationId }, { it.name })
        }

        val filteredUsers = remember(
            uiState.users,
            uiState.searchQuery,
            uiState.selectedRoleFilter,
            uiState.selectedAdministrationFilter,
            currentUser
        ) {
            uiState.users.filter { user ->
                val matchesScope = when (currentUser?.role) {
                    UserRole.ADMINISTRATION_MANAGER ->
                        user.role == UserRole.SUPERVISOR && user.administrationId == currentUser.administrationId
                    UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> false
                    UserRole.GENERAL_ADMIN -> true
                    null -> false
                }
                if (!matchesScope) return@filter false

                val query = uiState.searchQuery.trim()
                val matchesSearch = query.isBlank() ||
                    user.fullName.contains(query, ignoreCase = true) ||
                    user.employeeId.contains(query, ignoreCase = true)

                val matchesRole = if (currentUser?.role == UserRole.ADMINISTRATION_MANAGER) {
                    user.role == UserRole.SUPERVISOR
                } else {
                    uiState.selectedRoleFilter == null || user.role == uiState.selectedRoleFilter
                }

                val matchesAdmin = if (currentUser?.role == UserRole.ADMINISTRATION_MANAGER) {
                    user.administrationId == currentUser.administrationId
                } else {
                    uiState.selectedAdministrationFilter.isNullOrBlank() ||
                        uiState.selectedAdministrationFilter == "ALL" ||
                        user.administrationId == uiState.selectedAdministrationFilter
                }

                matchesSearch && matchesRole && matchesAdmin
            }
        }

        val canAddSupervisor = currentUser?.role == UserRole.GENERAL_ADMIN &&
            !uiState.isAccessDenied &&
            onAddSupervisorClick != null

        var isFilterPanelExpanded by rememberSaveable { mutableStateOf(false) }
        val activeFilterCount = (if (uiState.searchQuery.isNotBlank()) 1 else 0) +
            (if (currentUser?.role == UserRole.GENERAL_ADMIN && uiState.selectedRoleFilter != null) 1 else 0) +
            (if (currentUser?.role == UserRole.GENERAL_ADMIN && !uiState.selectedAdministrationFilter.isNullOrBlank() && uiState.selectedAdministrationFilter != "ALL") 1 else 0)

        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
            CollapsibleSearchFilterPanel(
                expanded = isFilterPanelExpanded,
                onExpandedChange = { isFilterPanelExpanded = it },
                activeFilterCount = activeFilterCount,
                testTagPrefix = "users_filter",
                trailingAction = {
                    FilledTonalIconButton(
                        onClick = onRefresh,
                        enabled = !uiState.isRefreshing,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("refresh_users_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "تحديث دليل المستخدمين"
                        )
                    }
                }
            ) {
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = onSearchQueryChange,
                    label = { Text("بحث بالاسم أو الرقم الوظيفي") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (uiState.searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { onSearchQueryChange("") },
                                modifier = Modifier.testTag("clear_user_search_button")
                            ) {
                                Icon(Icons.Default.Clear, contentDescription = "مسح البحث")
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("user_search_input"),
                    singleLine = true
                )

                if (currentUser?.role == UserRole.GENERAL_ADMIN) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        var roleMenuExpanded by remember { mutableStateOf(false) }
                        ExposedDropdownMenuBox(
                            expanded = roleMenuExpanded,
                            onExpandedChange = { roleMenuExpanded = !roleMenuExpanded },
                            modifier = Modifier.weight(1f)
                        ) {
                            OutlinedTextField(
                                value = when (uiState.selectedRoleFilter) {
                                    UserRole.GENERAL_ADMIN -> "مدير عام"
                                    UserRole.ADMINISTRATION_MANAGER -> "مدير إدارة"
                                    UserRole.SUPERVISOR -> "موجه"
                                    UserRole.GENERAL_SUPERVISOR -> OrgConstants.GENERAL_SUPERVISOR_LABEL_AR
                                    null -> "جميع الأدوار"
                                },
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("الدور") },
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = roleMenuExpanded) },
                                modifier = Modifier
                                    .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                                    .fillMaxWidth()
                                    .testTag("role_filter_dropdown"),
                                textStyle = MaterialTheme.typography.bodySmall
                            )
                            ExposedDropdownMenu(
                                expanded = roleMenuExpanded,
                                onDismissRequest = { roleMenuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("جميع الأدوار") },
                                    onClick = {
                                        onRoleFilterChange(null)
                                        roleMenuExpanded = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("موجه") },
                                    onClick = {
                                        onRoleFilterChange(UserRole.SUPERVISOR)
                                        roleMenuExpanded = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(OrgConstants.GENERAL_SUPERVISOR_LABEL_AR) },
                                    onClick = {
                                        onRoleFilterChange(UserRole.GENERAL_SUPERVISOR)
                                        roleMenuExpanded = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("مدير إدارة") },
                                    onClick = {
                                        onRoleFilterChange(UserRole.ADMINISTRATION_MANAGER)
                                        roleMenuExpanded = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("مدير عام") },
                                    onClick = {
                                        onRoleFilterChange(UserRole.GENERAL_ADMIN)
                                        roleMenuExpanded = false
                                    }
                                )
                            }
                        }

                        var adminMenuExpanded by remember { mutableStateOf(false) }
                        ExposedDropdownMenuBox(
                            expanded = adminMenuExpanded,
                            onExpandedChange = { adminMenuExpanded = !adminMenuExpanded },
                            modifier = Modifier.weight(1f)
                        ) {
                            val selectedAdminName = when (val filterId = uiState.selectedAdministrationFilter) {
                                null, "", "ALL" -> "جميع الإدارات"
                                OrgConstants.MINYA_AZHARI_ZONE_ID -> OrgConstants.MINYA_AZHARI_ZONE_NAME
                                else -> adminNamesMap[filterId] ?: filterId
                            }
                            OutlinedTextField(
                                value = selectedAdminName,
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("الإدارة") },
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = adminMenuExpanded) },
                                modifier = Modifier
                                    .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                                    .fillMaxWidth()
                                    .testTag("admin_filter_dropdown"),
                                textStyle = MaterialTheme.typography.bodySmall
                            )
                            ExposedDropdownMenu(
                                expanded = adminMenuExpanded,
                                onDismissRequest = { adminMenuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("جميع الإدارات") },
                                    onClick = {
                                        onAdministrationFilterChange(null)
                                        adminMenuExpanded = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(OrgConstants.MINYA_AZHARI_ZONE_NAME) },
                                    onClick = {
                                        onAdministrationFilterChange(OrgConstants.MINYA_AZHARI_ZONE_ID)
                                        adminMenuExpanded = false
                                    }
                                )
                                uiState.administrations.forEach { admin ->
                                    DropdownMenuItem(
                                        text = { Text(admin.name) },
                                        onClick = {
                                            onAdministrationFilterChange(admin.administrationId)
                                            adminMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (currentUser?.role == UserRole.ADMINISTRATION_MANAGER) {
                val managerAdminLabel = adminNamesMap[currentUser.administrationId] ?: currentUser.administrationId
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manager_scope_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VerifiedUser,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "نطاق العرض: موجهو إدارة $managerAdminLabel فقط (للعرض فقط)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (uiState.isOfflineCachedNotice) {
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
                            text = uiState.errorMessage
                                ?: "تعذر التحقق من الخادم؛ يتم عرض البيانات المخزنة محليًا وقد تكون غير محدثة.",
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
            } else if (!uiState.isServerVerified && !uiState.isRefreshing && uiState.errorMessage == null && filteredUsers.isNotEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("users_unverified_cache_banner")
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
                            text = "البيانات المعروضة من التخزين المحلي ولم يُتحقق من حداثتها من الخادم بعد.",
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
                            .testTag("users_success_banner")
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
                            IconButton(
                                onClick = onClearSuccess,
                                modifier = Modifier.testTag("clear_users_success_button")
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "إغلاق إشعار النجاح")
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                if (uiState.errorMessage != null && !uiState.isOfflineCachedNotice) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("users_error_banner")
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
                        TextButton(onClick = onRefresh) {
                            Text("إعادة")
                        }
                        IconButton(onClick = onClearError) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق التنبيه")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (uiState.isRefreshing) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("users_refresh_indicator")
                )
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (uiState.isLoading && filteredUsers.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f)
                        .testTag("users_loading_indicator"),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "جاري تحميل دليل المستخدمين...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else if (filteredUsers.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f)
                        .testTag("users_empty_state"),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PeopleOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = "لا توجد ملفات مستخدمين مطابقة.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                Text(
                    text = "عدد السجلات المعروضة: ${filteredUsers.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f)
                        .testTag("users_list"),
                    contentPadding = PaddingValues(bottom = if (canAddSupervisor) 80.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredUsers, key = { it.employeeId }) { user ->
                        val adminLabel = OrgConstants.formatAdministrationDisplay(
                            user.administrationId,
                            adminNamesMap
                        )
                        UserCard(
                            user = user,
                            administrationDisplay = adminLabel,
                            onClick = { onUserClick(user) }
                        )
                    }
                }
            }
            }

            if (canAddSupervisor) {
                FloatingActionButton(
                    onClick = { onAddSupervisorClick() },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp)
                        .testTag("add_supervisor_fab"),
                    containerColor = MaterialTheme.colorScheme.primary
                ) {
                    Icon(Icons.Default.Add, contentDescription = "إضافة موجه جديد")
                }
            }
        }

        if (uiState.selectedUserForDetail != null) {
            val detailUser = uiState.selectedUserForDetail
            val adminLabel = OrgConstants.formatAdministrationDisplay(
                detailUser.administrationId,
                adminNamesMap
            )
            UserDetailDialog(
                user = detailUser,
                administrationDisplay = adminLabel,
                onDismiss = onDismissDetail
            )
        }

        if (uiState.isAddSupervisorDialogOpen && currentUser?.role == UserRole.GENERAL_ADMIN) {
            AddSupervisorDialog(
                administrations = uiState.administrations.filter {
                    it.administrationId != "ALL" && it.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID
                },
                isCreating = uiState.isCreatingSupervisor,
                serverError = uiState.createSupervisorError,
                onDismiss = onDismissAddSupervisorDialog,
                onCreate = onCreateSupervisor
            )
        }
    }
}

@Composable
fun UserCard(
    user: User,
    administrationDisplay: String = user.administrationId,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("user_item_${user.employeeId}"),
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
                Text(
                    text = user.fullName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = when (user.role) {
                        UserRole.GENERAL_ADMIN -> MaterialTheme.colorScheme.primaryContainer
                        UserRole.ADMINISTRATION_MANAGER -> MaterialTheme.colorScheme.secondaryContainer
                        UserRole.GENERAL_SUPERVISOR -> MaterialTheme.colorScheme.primaryContainer
                        UserRole.SUPERVISOR -> MaterialTheme.colorScheme.tertiaryContainer
                    }
                ) {
                    Text(
                        text = roleArabicLabel(user.role),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "الرقم الوظيفي: ${user.employeeId}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = if (user.role == UserRole.GENERAL_SUPERVISOR) {
                    "التبعية التنظيمية: $administrationDisplay"
                } else {
                    "الإدارة التعليمية: $administrationDisplay"
                },
                style = MaterialTheme.typography.bodyMedium
            )
            if (!user.specialization.isNullOrBlank()) {
                Text(
                    text = "التخصص: ${user.specialization}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = if (user.isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer
                ) {
                    Text(
                        text = if (user.isActive) "نشط" else "معطل",
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = if (user.isApproved) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = if (user.isApproved) "معتمد" else "بانتظار الاعتماد",
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }
    }
}

@Composable
fun UserDetailDialog(
    user: User,
    administrationDisplay: String = user.administrationId,
    onDismiss: () -> Unit
) {
    val createdDateStr = remember(user.createdAt) {
        if (user.createdAt <= 0L) {
            "غير متوفر"
        } else {
            PlanDateUtils.formatDateTimeArabicDisplay(user.createdAt)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("user_detail_dialog"),
        title = { Text(text = "الملف الوظيفي للمستخدم") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DetailRow(label = "الاسم الكامل", value = user.fullName)
                DetailRow(label = "الرقم الوظيفي", value = user.employeeId)
                DetailRow(label = "الدور الوظيفي", value = roleArabicLabel(user.role))
                DetailRow(
                    label = if (user.role == UserRole.GENERAL_SUPERVISOR) "التبعية التنظيمية" else "الإدارة التعليمية",
                    value = administrationDisplay
                )
                DetailRow(label = "التخصص", value = user.specialization ?: "غير متوفر")
                DetailRow(label = "رقم الهاتف", value = user.phone ?: "غير متوفر")
                DetailRow(label = "حالة الحساب", value = if (user.isActive) "نشط" else "معطل")
                DetailRow(label = "حالة الاعتماد", value = if (user.isApproved) "معتمد" else "بانتظار الاعتماد")
                DetailRow(label = "تاريخ الإنشاء", value = createdDateStr)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "ملاحظة: هذا الملف للعرض فقط؛ البيانات الأمنية ومعرفات الدخول محمية ولا تُعرض هنا.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                modifier = Modifier.testTag("close_user_detail_button")
            ) {
                Text("إغلاق")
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
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End
        )
    }
}

private fun roleArabicLabel(role: UserRole): String {
    return OrgConstants.roleDisplayName(role)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddSupervisorDialog(
    administrations: List<Administration>,
    isCreating: Boolean,
    serverError: String?,
    onDismiss: () -> Unit,
    onCreate: (employeeId: String, fullName: String, administrationId: String, password: String, specialization: String?, phone: String?, role: UserRole) -> Unit
) {
    var selectedRoleName by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedRole: UserRole? = remember(selectedRoleName) {
        selectedRoleName?.let { savedName ->
            UserRole.entries.firstOrNull {
                it.name == savedName && (it == UserRole.SUPERVISOR || it == UserRole.GENERAL_SUPERVISOR)
            }
        }
    }
    var employeeId by remember { mutableStateOf("") }
    var fullName by remember { mutableStateOf("") }
    var selectedAdminId by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var specialization by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var adminMenuExpanded by remember { mutableStateOf(false) }

    var employeeIdError by remember { mutableStateOf<String?>(null) }
    var fullNameError by remember { mutableStateOf<String?>(null) }
    var roleError by remember { mutableStateOf<String?>(null) }
    var adminError by remember { mutableStateOf<String?>(null) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var specializationError by remember { mutableStateOf<String?>(null) }
    var phoneError by remember { mutableStateOf<String?>(null) }

    val selectedAdmin = remember(administrations, selectedAdminId) {
        administrations.firstOrNull { it.administrationId == selectedAdminId }
    }
    val selectedAdminName = selectedAdmin?.name
        ?: selectedAdminId.ifBlank { "اختر الإدارة التعليمية" }
    val resolvedAdminId = when (selectedRole) {
        UserRole.GENERAL_SUPERVISOR -> OrgConstants.MINYA_AZHARI_ZONE_ID
        UserRole.SUPERVISOR -> selectedAdmin?.administrationId.orEmpty()
        else -> ""
    }

    AlertDialog(
        onDismissRequest = { if (!isCreating) onDismiss() },
        modifier = Modifier.testTag("add_supervisor_dialog"),
        title = { Text(text = "إضافة موجه جديد") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!serverError.isNullOrBlank()) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("supervisor_server_error")
                    ) {
                        Text(
                            text = serverError,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = employeeId,
                    onValueChange = {
                        employeeId = it
                        employeeIdError = null
                    },
                    label = { Text("الرقم الوظيفي") },
                    placeholder = { Text("مثال: sup101") },
                    supportingText = { Text("حروف إنجليزية وأرقام وشرطة فقط (3 إلى 40 حرفًا)") },
                    enabled = !isCreating,
                    singleLine = true,
                    isError = employeeIdError != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("supervisor_employee_id_input")
                )
                if (employeeIdError != null) {
                    Text(
                        text = employeeIdError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("supervisor_employee_id_error")
                    )
                }

                OutlinedTextField(
                    value = fullName,
                    onValueChange = {
                        fullName = it
                        fullNameError = null
                    },
                    label = { Text("الاسم الكامل للموجه") },
                    enabled = !isCreating,
                    singleLine = true,
                    isError = fullNameError != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("supervisor_full_name_input")
                )
                if (fullNameError != null) {
                    Text(
                        text = fullNameError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("supervisor_full_name_error")
                    )
                }

                Text(
                    text = "نوع الحساب التوجيهي",
                    style = MaterialTheme.typography.labelLarge
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = selectedRole == UserRole.SUPERVISOR,
                        onClick = {
                            if (!isCreating) {
                                selectedRoleName = UserRole.SUPERVISOR.name
                                roleError = null
                                adminError = null
                            }
                        },
                        enabled = !isCreating,
                        label = { Text("موجه") },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("supervisor_role_regular_chip")
                    )
                    FilterChip(
                        selected = selectedRole == UserRole.GENERAL_SUPERVISOR,
                        onClick = {
                            if (!isCreating) {
                                selectedRoleName = UserRole.GENERAL_SUPERVISOR.name
                                roleError = null
                                adminError = null
                            }
                        },
                        enabled = !isCreating,
                        label = { Text(OrgConstants.GENERAL_SUPERVISOR_LABEL_AR) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("supervisor_role_general_chip")
                    )
                }
                if (roleError != null) {
                    Text(
                        text = roleError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("supervisor_role_error")
                    )
                }

                when (selectedRole) {
                    UserRole.GENERAL_SUPERVISOR -> {
                        OutlinedTextField(
                            value = OrgConstants.MINYA_AZHARI_ZONE_NAME,
                            onValueChange = {},
                            readOnly = true,
                            enabled = false,
                            label = { Text("التبعية التنظيمية") },
                            supportingText = { Text("يتبع الموجه العام منطقة المنيا الأزهرية مباشرة ويخطط لمعاهد الإدارات كافة.") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("general_supervisor_zone_field")
                        )
                    }
                    UserRole.SUPERVISOR -> {
                        ExposedDropdownMenuBox(
                            expanded = adminMenuExpanded,
                            onExpandedChange = { if (!isCreating) adminMenuExpanded = !adminMenuExpanded }
                        ) {
                            OutlinedTextField(
                                value = selectedAdminName,
                                onValueChange = {},
                                readOnly = true,
                                enabled = !isCreating,
                                label = { Text("الإدارة التعليمية") },
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = adminMenuExpanded) },
                                isError = adminError != null,
                                modifier = Modifier
                                    .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = !isCreating)
                                    .fillMaxWidth()
                                    .testTag("supervisor_admin_dropdown")
                            )
                            ExposedDropdownMenu(
                                expanded = adminMenuExpanded,
                                onDismissRequest = { adminMenuExpanded = false }
                            ) {
                                if (administrations.isEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text("لا توجد إدارات متاحة") },
                                        onClick = { adminMenuExpanded = false }
                                    )
                                } else {
                                    administrations.forEach { admin ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    if (admin.isActive) admin.name else "${admin.name} (معطلة)"
                                                )
                                            },
                                            onClick = {
                                                selectedAdminId = admin.administrationId
                                                adminError = null
                                                adminMenuExpanded = false
                                            },
                                            modifier = Modifier.testTag("supervisor_admin_option_${admin.administrationId}")
                                        )
                                    }
                                }
                            }
                        }
                        if (adminError != null) {
                            Text(
                                text = adminError!!,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("supervisor_admin_error")
                            )
                        }
                    }
                    else -> {
                        Text(
                            text = "يرجى اختيار نوع الحساب التوجيهي أولًا لتحديد التبعية التنظيمية أو الإدارة التعليمية.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("supervisor_role_required_hint")
                        )
                    }
                }

                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        passwordError = null
                    },
                    label = { Text("كلمة المرور الأولية") },
                    supportingText = { Text("6 أحرف على الأقل") },
                    enabled = !isCreating,
                    singleLine = true,
                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (passwordVisible) "إخفاء كلمة المرور" else "إظهار كلمة المرور"
                            )
                        }
                    },
                    isError = passwordError != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("supervisor_password_input")
                )
                if (passwordError != null) {
                    Text(
                        text = passwordError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("supervisor_password_error")
                    )
                }

                OutlinedTextField(
                    value = specialization,
                    onValueChange = {
                        specialization = it
                        specializationError = null
                    },
                    label = { Text("التخصص (اختياري)") },
                    enabled = !isCreating,
                    singleLine = true,
                    isError = specializationError != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("supervisor_specialization_input")
                )
                if (specializationError != null) {
                    Text(
                        text = specializationError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("supervisor_specialization_error")
                    )
                }

                OutlinedTextField(
                    value = phone,
                    onValueChange = {
                        phone = it
                        phoneError = null
                    },
                    label = { Text("رقم الهاتف (اختياري)") },
                    enabled = !isCreating,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    isError = phoneError != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("supervisor_phone_input")
                )
                if (phoneError != null) {
                    Text(
                        text = phoneError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("supervisor_phone_error")
                    )
                }

                if (selectedRole != null) {
                    val summaryRoleLabel = if (selectedRole == UserRole.GENERAL_SUPERVISOR) {
                        "${OrgConstants.GENERAL_SUPERVISOR_LABEL_AR} (${UserRole.GENERAL_SUPERVISOR.name})"
                    } else {
                        "موجه (${UserRole.SUPERVISOR.name})"
                    }
                    val summaryAdminLabel = if (selectedRole == UserRole.GENERAL_SUPERVISOR) {
                        "${OrgConstants.MINYA_AZHARI_ZONE_NAME} (${OrgConstants.MINYA_AZHARI_ZONE_ID})"
                    } else if (selectedAdmin != null) {
                        "${selectedAdmin.name} (${selectedAdmin.administrationId})"
                    } else {
                        "لم يتم اختيار إدارة تعليمية بعد"
                    }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("supervisor_confirmation_summary")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "ملخص التأكيد قبل إنشاء الحساب",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "الدور: $summaryRoleLabel",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("supervisor_summary_role")
                            )
                            Text(
                                text = if (selectedRole == UserRole.GENERAL_SUPERVISOR) {
                                    "التبعية التنظيمية: $summaryAdminLabel"
                                } else {
                                    "الإدارة التعليمية: $summaryAdminLabel"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("supervisor_summary_admin")
                            )
                        }
                    }
                }

                Text(
                    text = "سيتم إنشاء الحساب بحالة نشط (isActive=true) وقيد انتظار الاعتماد (isApproved=false).",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (isCreating) {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(32.dp))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val normId = EmployeeIdAuthMapper.normalize(employeeId)
                    val trimmedName = fullName.trim()
                    val roleToSubmit = selectedRole
                    val adminToSubmit = resolvedAdminId.trim()
                    val trimmedSpec = specialization.trim().ifEmpty { null }
                    val trimmedPhone = phone.trim().ifEmpty { null }

                    var valid = true
                    if (!EmployeeIdAuthMapper.isValidNormalizedId(normId)) {
                        employeeIdError = "صيغة الرقم الوظيفي غير صالحة (3 إلى 40 حرفًا إنجليزيًا أو رقمًا)."
                        valid = false
                    }
                    if (trimmedName.length < 2 || trimmedName.length > 100) {
                        fullNameError = "الاسم الكامل يجب أن يكون بين حرفين و100 حرف."
                        valid = false
                    }
                    if (roleToSubmit == null) {
                        roleError = "يرجى اختيار نوع الحساب التوجيهي أولًا (موجه أو موجه عام)."
                        valid = false
                    } else if (!EmployeeIdAuthMapper.isValidAdministrationBinding(roleToSubmit, adminToSubmit)) {
                        adminError = if (roleToSubmit == UserRole.GENERAL_SUPERVISOR) {
                            "الموجه العام يجب أن يكون مرتبطًا بـ ${OrgConstants.MINYA_AZHARI_ZONE_NAME}."
                        } else {
                            "يرجى اختيار إدارة تعليمية محددة للموجه."
                        }
                        valid = false
                    }
                    if (password.length < 6) {
                        passwordError = "كلمة المرور الأولية يجب أن تكون 6 أحرف على الأقل."
                        valid = false
                    }
                    if (trimmedSpec != null && trimmedSpec.length > 100) {
                        specializationError = "التخصص يجب ألا يتجاوز 100 حرف."
                        valid = false
                    }
                    if (trimmedPhone != null && trimmedPhone.length > 30) {
                        phoneError = "رقم الهاتف يجب ألا يتجاوز 30 حرفًا."
                        valid = false
                    }

                    if (valid && roleToSubmit != null) {
                        onCreate(
                            normId,
                            trimmedName,
                            adminToSubmit,
                            password,
                            trimmedSpec,
                            trimmedPhone,
                            roleToSubmit
                        )
                    }
                },
                enabled = !isCreating,
                modifier = Modifier.testTag("save_supervisor_button")
            ) {
                Text("إنشاء الحساب")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isCreating,
                modifier = Modifier.testTag("cancel_add_supervisor_button")
            ) {
                Text("إلغاء")
            }
        }
    )
}

