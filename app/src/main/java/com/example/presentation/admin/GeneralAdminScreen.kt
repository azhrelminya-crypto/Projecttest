package com.example.presentation.admin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.MainActivity
import com.example.domain.model.Administration
import com.example.domain.model.User
import com.example.presentation.common.CollapsibleSearchFilterPanel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GeneralAdminScreen(
    currentUser: User,
    onLogout: () -> Unit
) {
    var selectedTab by remember { mutableStateOf(0) }
    val tabs = listOf("الخطط", "الإدارات", "المدارس", "الموجهين", "التقارير")

    val context = LocalContext.current
    val appContainer = (context as MainActivity).appContainer

    val monthlyPlansViewModel: com.example.presentation.plans.MonthlyPlansViewModel = viewModel(
        key = "plans_${currentUser.uid}_${currentUser.role.name}_${currentUser.administrationId}",
        factory = viewModelFactory {
            initializer {
                com.example.presentation.plans.MonthlyPlansViewModel(
                    observeMonthlyPlansUseCase = appContainer.observeMonthlyPlansUseCase,
                    observeMonthlyPlanByIdUseCase = appContainer.observeMonthlyPlanByIdUseCase,
                    refreshMonthlyPlansUseCase = appContainer.refreshMonthlyPlansUseCase,
                    createMonthlyPlanUseCase = appContainer.createMonthlyPlanUseCase,
                    updateMonthlyPlanUseCase = appContainer.updateMonthlyPlanUseCase,
                    changeMonthlyPlanStatusUseCase = appContainer.changeMonthlyPlanStatusUseCase,
                    getAdministrationsUseCase = appContainer.getAdministrationsUseCase,
                    getUsersUseCase = appContainer.getUsersUseCase,
                    currentUser = currentUser,
                    initialAdministrationFilter = null,
                    refreshAdministrationsUseCase = appContainer.refreshAdministrationsUseCase,
                    refreshUsersUseCase = appContainer.refreshUsersUseCase,
                    getSchoolsUseCase = appContainer.getSchoolsUseCase,
                    refreshSchoolsUseCase = appContainer.refreshSchoolsUseCase,
                    observePlanAssignmentsUseCase = appContainer.observePlanAssignmentsUseCase
                )
            }
        }
    )

    val administrationsViewModel: GeneralAdminAdministrationsViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                GeneralAdminAdministrationsViewModel(
                    getAdministrationsUseCase = appContainer.getAdministrationsUseCase,
                    refreshAdministrationsUseCase = appContainer.refreshAdministrationsUseCase,
                    saveAdministrationUseCase = appContainer.saveAdministrationUseCase
                )
            }
        }
    )

    val adminUiState by administrationsViewModel.uiState.collectAsStateWithLifecycle()

    val schoolsViewModel: SchoolsViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                SchoolsViewModel(
                    getSchoolsUseCase = appContainer.getSchoolsUseCase,
                    refreshSchoolsUseCase = appContainer.refreshSchoolsUseCase,
                    saveSchoolUseCase = appContainer.saveSchoolUseCase,
                    getAdministrationsUseCase = appContainer.getAdministrationsUseCase,
                    refreshAdministrationsUseCase = appContainer.refreshAdministrationsUseCase,
                    initialAdministrationFilter = null
                )
            }
        }
    )

    val schoolsUiState by schoolsViewModel.uiState.collectAsStateWithLifecycle()

    val usersViewModel: UsersViewModel = viewModel(
        key = "users_${currentUser.uid}_${currentUser.role.name}_${currentUser.administrationId}",
        factory = viewModelFactory {
            initializer {
                UsersViewModel(
                    getUsersUseCase = appContainer.getUsersUseCase,
                    refreshUsersUseCase = appContainer.refreshUsersUseCase,
                    getAdministrationsUseCase = appContainer.getAdministrationsUseCase,
                    refreshAdministrationsUseCase = appContainer.refreshAdministrationsUseCase,
                    currentUser = currentUser,
                    initialAdministrationFilter = null,
                    createSupervisorUseCase = appContainer.createSupervisorUseCase
                )
            }
        }
    )

    val usersUiState by usersViewModel.uiState.collectAsStateWithLifecycle()

    val reportsViewModel: ReportsViewModel = viewModel(
        key = "reports_${currentUser.uid}",
        factory = viewModelFactory {
            initializer {
                ReportsViewModel(
                    observeMonthlyPlansUseCase = appContainer.observeMonthlyPlansUseCase,
                    refreshMonthlyPlansUseCase = appContainer.refreshMonthlyPlansUseCase,
                    supervisionRepository = appContainer.supervisionRepository,
                    getAdministrationsUseCase = appContainer.getAdministrationsUseCase,
                    refreshAdministrationsUseCase = appContainer.refreshAdministrationsUseCase,
                    getUsersUseCase = appContainer.getUsersUseCase,
                    refreshUsersUseCase = appContainer.refreshUsersUseCase,
                    getSchoolsUseCase = appContainer.getSchoolsUseCase,
                    refreshSchoolsUseCase = appContainer.refreshSchoolsUseCase,
                    currentUser = currentUser,
                    refreshVisitsUseCase = appContainer.refreshVisitsUseCase,
                    submitVisitDecisionUseCase = appContainer.submitVisitDecisionUseCase
                )
            }
        }
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("لوحة المدير العام", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "${currentUser.fullName} (${currentUser.employeeId})",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = onLogout,
                        modifier = Modifier.testTag("logout_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = "تسجيل الخروج")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = MaterialTheme.colorScheme.onPrimary,
                    actionIconContentColor = MaterialTheme.colorScheme.onPrimary
                )
            )
        },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { index, title ->
                    NavigationBarItem(
                        icon = {
                            when (index) {
                                0 -> Icon(Icons.Default.DateRange, contentDescription = null)
                                1 -> Icon(Icons.Default.Business, contentDescription = null)
                                2 -> Icon(Icons.Default.School, contentDescription = null)
                                3 -> Icon(Icons.Default.People, contentDescription = null)
                                else -> Icon(Icons.Default.BarChart, contentDescription = null)
                            }
                        },
                        label = { Text(title) },
                        selected = selectedTab == index,
                        onClick = { selectedTab = index }
                    )
                }
            }
        },
        floatingActionButton = {
            if (selectedTab == 1 && !adminUiState.isAccessDenied) {
                FloatingActionButton(
                    onClick = administrationsViewModel::openAddDialog,
                    modifier = Modifier.testTag("add_administration_fab"),
                    containerColor = MaterialTheme.colorScheme.primary
                ) {
                    Icon(Icons.Default.Add, contentDescription = "إضافة إدارة جديدة")
                }
            } else if (selectedTab == 2 && !schoolsUiState.isAccessDenied) {
                FloatingActionButton(
                    onClick = schoolsViewModel::openAddDialog,
                    modifier = Modifier.testTag("add_school_fab"),
                    containerColor = MaterialTheme.colorScheme.primary
                ) {
                    Icon(Icons.Default.Add, contentDescription = "إضافة مدرسة جديدة")
                }
            }
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(16.dp)
        ) {
            when (selectedTab) {
                0 -> com.example.presentation.plans.MonthlyPlansTabContent(
                    viewModel = monthlyPlansViewModel,
                    appContainer = appContainer,
                    canSelectAdministration = true,
                    canCreateAndEdit = true
                )
                1 -> AdministrationsTabContent(
                    uiState = adminUiState,
                    onSearchQueryChange = administrationsViewModel::onSearchQueryChange,
                    onRefresh = administrationsViewModel::refresh,
                    onEditClick = administrationsViewModel::openEditDialog,
                    onDismissDialog = administrationsViewModel::closeDialog,
                    onIdChange = administrationsViewModel::onDialogIdChange,
                    onNameChange = administrationsViewModel::onDialogNameChange,
                    onManagerChange = administrationsViewModel::onDialogManagerChange,
                    onContactChange = administrationsViewModel::onDialogContactChange,
                    onActiveChange = administrationsViewModel::onDialogActiveChange,
                    onSaveClick = administrationsViewModel::saveAdministration,
                    onClearMessages = administrationsViewModel::clearMessages
                )
                2 -> SchoolsTabContent(
                    uiState = schoolsUiState,
                    canSelectAdministration = true,
                    onSearchQueryChange = schoolsViewModel::onSearchQueryChange,
                    onAdministrationFilterChange = schoolsViewModel::setAdministrationFilter,
                    onRefresh = schoolsViewModel::refresh,
                    onEditClick = schoolsViewModel::openEditDialog,
                    onDismissDialog = schoolsViewModel::closeDialog,
                    onSchoolIdChange = schoolsViewModel::onDialogSchoolIdChange,
                    onNameChange = schoolsViewModel::onDialogNameChange,
                    onTypeChange = schoolsViewModel::onDialogTypeChange,
                    onAdministrationIdChange = schoolsViewModel::onDialogAdministrationIdChange,
                    onAddressChange = schoolsViewModel::onDialogAddressChange,
                    onLatitudeChange = schoolsViewModel::onDialogLatitudeChange,
                    onLongitudeChange = schoolsViewModel::onDialogLongitudeChange,
                    onActiveChange = schoolsViewModel::onDialogActiveChange,
                    onSaveClick = schoolsViewModel::saveSchool,
                    onClearMessages = schoolsViewModel::clearMessages
                )
                3 -> UsersTabContent(
                    uiState = usersUiState,
                    onSearchQueryChange = usersViewModel::onSearchQueryChange,
                    onRoleFilterChange = usersViewModel::setRoleFilter,
                    onAdministrationFilterChange = usersViewModel::setAdministrationFilter,
                    onRefresh = usersViewModel::refresh,
                    onUserClick = usersViewModel::selectUserForDetail,
                    onDismissDetail = { usersViewModel.selectUserForDetail(null) },
                    onClearError = usersViewModel::clearError,
                    onAddSupervisorClick = usersViewModel::openAddSupervisorDialog,
                    onDismissAddSupervisorDialog = usersViewModel::closeAddSupervisorDialog,
                    onCreateSupervisor = usersViewModel::createSupervisor,
                    onClearSuccess = usersViewModel::clearSuccessMessage
                )
                4 -> ReportsTabContent(viewModel = reportsViewModel)
            }
        }
    }
}

@Composable
fun AdministrationsTabContent(
    uiState: AdministrationsUiState,
    onSearchQueryChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onEditClick: (Administration) -> Unit,
    onDismissDialog: () -> Unit,
    onIdChange: (String) -> Unit,
    onNameChange: (String) -> Unit,
    onManagerChange: (String) -> Unit,
    onContactChange: (String) -> Unit,
    onActiveChange: (Boolean) -> Unit,
    onSaveClick: () -> Unit,
    onClearMessages: () -> Unit
) {
    if (uiState.isAccessDenied) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag("administrations_access_denied_state"),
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
                    text = uiState.errorMessage ?: "ليس لديك صلاحية للوصول إلى الإدارات التعليمية.",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center
                )
            }
        }
        return
    }

    val filteredAdministrations = remember(uiState.administrations, uiState.searchQuery) {
        if (uiState.searchQuery.isBlank()) {
            uiState.administrations
        } else {
            uiState.administrations.filter {
                it.name.contains(uiState.searchQuery, ignoreCase = true) ||
                    it.administrationId.contains(uiState.searchQuery, ignoreCase = true) ||
                    it.managerName.contains(uiState.searchQuery, ignoreCase = true)
            }
        }
    }

    var isFilterPanelExpanded by rememberSaveable { mutableStateOf(false) }
    val activeFilterCount = if (uiState.searchQuery.isNotBlank()) 1 else 0

    Column(modifier = Modifier.fillMaxSize()) {
        CollapsibleSearchFilterPanel(
            expanded = isFilterPanelExpanded,
            onExpandedChange = { isFilterPanelExpanded = it },
            activeFilterCount = activeFilterCount,
            testTagPrefix = "administrations_filter",
            trailingAction = {
                FilledTonalIconButton(
                    onClick = onRefresh,
                    enabled = !uiState.isRefreshing,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("administrations_refresh_btn")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "تحديث الإدارات")
                }
            }
        ) {
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchQueryChange,
                label = { Text("بحث عن إدارة (بالاسم أو المعرّف)") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("administration_search_input"),
                singleLine = true
            )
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
                        text = uiState.errorMessage ?: "تعذر الاتصال بالخادم؛ يتم عرض الإدارات المحفوظة محليًا (غير محدثة من الخادم).",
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
        } else if (!uiState.isServerVerified && !uiState.isRefreshing && uiState.errorMessage == null && filteredAdministrations.isNotEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("administrations_unverified_cache_banner")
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
                        text = "الإدارات المعروضة من التخزين المحلي ولم يُتحقق من حداثتها من الخادم بعد.",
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
                    .testTag("admin_success_banner")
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
                    .testTag("admin_error_banner")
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

        if (filteredAdministrations.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "لا توجد إدارات تعليمية مسجلة.",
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
                items(filteredAdministrations, key = { it.administrationId }) { admin ->
                    AdministrationCard(administration = admin, onEditClick = { onEditClick(admin) })
                }
            }
        }
    }

    if (uiState.isDialogVisible) {
        AdministrationDialog(uiState = uiState, onDismiss = onDismissDialog, onIdChange = onIdChange, onNameChange = onNameChange, onManagerChange = onManagerChange, onContactChange = onContactChange, onActiveChange = onActiveChange, onSave = onSaveClick)
    }
}

@Composable
fun AdministrationCard(
    administration: Administration,
    onEditClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_item_${administration.administrationId}"),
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
                    text = administration.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                IconButton(
                    onClick = onEditClick,
                    modifier = Modifier.testTag("edit_admin_${administration.administrationId}")
                ) {
                    Icon(Icons.Default.Edit, contentDescription = "تعديل الإدارة")
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "المعرّف: ${administration.administrationId}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = "مدير الإدارة: ${administration.managerName}",
                style = MaterialTheme.typography.bodyMedium
            )
            if (administration.contactInfo.isNotBlank()) {
                Text(
                    text = "معلومات الاتصال: ${administration.contactInfo}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = if (administration.isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer
            ) {
                Text(
                    text = if (administration.isActive) "نشطة" else "معطلة",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (administration.isActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    }
}

@Composable
fun AdministrationDialog(
    uiState: AdministrationsUiState,
    onDismiss: () -> Unit,
    onIdChange: (String) -> Unit,
    onNameChange: (String) -> Unit,
    onManagerChange: (String) -> Unit,
    onContactChange: (String) -> Unit,
    onActiveChange: (Boolean) -> Unit,
    onSave: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = if (uiState.isEditing) "تعديل بيانات الإدارة" else "إضافة إدارة تعليمية جديدة")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = uiState.dialogAdministrationId,
                    onValueChange = onIdChange,
                    label = { Text("معرّف الإدارة (Administration ID)") },
                    enabled = !uiState.isEditing,
                    singleLine = true,
                    isError = uiState.idError != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("admin_id_input")
                )
                if (uiState.idError != null) {
                    Text(text = uiState.idError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                OutlinedTextField(
                    value = uiState.dialogName,
                    onValueChange = onNameChange,
                    label = { Text("اسم الإدارة التعليمية") },
                    singleLine = true,
                    isError = uiState.nameError != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("admin_name_input")
                )
                if (uiState.nameError != null) {
                    Text(text = uiState.nameError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                OutlinedTextField(
                    value = uiState.dialogManagerName,
                    onValueChange = onManagerChange,
                    label = { Text("اسم مدير الإدارة") },
                    singleLine = true,
                    isError = uiState.managerNameError != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("admin_manager_input")
                )
                if (uiState.managerNameError != null) {
                    Text(text = uiState.managerNameError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                OutlinedTextField(
                    value = uiState.dialogContactInfo,
                    onValueChange = onContactChange,
                    label = { Text("معلومات الاتصال (اختياري)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("admin_contact_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = "الإدارة نشطة")
                    Switch(
                        checked = uiState.dialogIsActive,
                        onCheckedChange = onActiveChange,
                        modifier = Modifier.testTag("admin_active_switch")
                    )
                }

                if (uiState.isLoading) {
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(32.dp))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSave,
                enabled = !uiState.isLoading,
                modifier = Modifier.testTag("admin_save_button")
            ) {
                Text("حفظ")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !uiState.isLoading
            ) {
                Text("إلغاء")
            }
        }
    )
}

@Composable
fun AdminTabContent(title: String, description: String) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(text = title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
