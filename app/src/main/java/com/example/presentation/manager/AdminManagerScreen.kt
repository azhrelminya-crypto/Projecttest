package com.example.presentation.manager

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.MainActivity
import com.example.domain.model.User
import com.example.presentation.admin.ReportsTabContent
import com.example.presentation.admin.ReportsViewModel
import com.example.presentation.admin.SchoolsTabContent
import com.example.presentation.admin.SchoolsViewModel
import com.example.presentation.admin.UsersTabContent
import com.example.presentation.admin.UsersViewModel
import com.example.presentation.plans.MonthlyPlansTabContent
import com.example.presentation.plans.MonthlyPlansViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminManagerScreen(
    currentUser: User,
    onLogout: () -> Unit
) {
    var selectedTab by remember { mutableStateOf(0) }
    val tabs = listOf("الخطط", "المدارس", "الموجهين", "التقارير")

    val context = LocalContext.current
    val appContainer = (context as MainActivity).appContainer

    val monthlyPlansViewModel: MonthlyPlansViewModel = viewModel(
        key = "plans_${currentUser.uid}_${currentUser.role.name}_${currentUser.administrationId}",
        factory = viewModelFactory {
            initializer {
                MonthlyPlansViewModel(
                    observeMonthlyPlansUseCase = appContainer.observeMonthlyPlansUseCase,
                    observeMonthlyPlanByIdUseCase = appContainer.observeMonthlyPlanByIdUseCase,
                    refreshMonthlyPlansUseCase = appContainer.refreshMonthlyPlansUseCase,
                    createMonthlyPlanUseCase = appContainer.createMonthlyPlanUseCase,
                    updateMonthlyPlanUseCase = appContainer.updateMonthlyPlanUseCase,
                    changeMonthlyPlanStatusUseCase = appContainer.changeMonthlyPlanStatusUseCase,
                    getAdministrationsUseCase = appContainer.getAdministrationsUseCase,
                    getUsersUseCase = appContainer.getUsersUseCase,
                    currentUser = currentUser,
                    initialAdministrationFilter = currentUser.administrationId,
                    refreshUsersUseCase = appContainer.refreshUsersUseCase,
                    getSchoolsUseCase = appContainer.getSchoolsUseCase,
                    refreshSchoolsUseCase = appContainer.refreshSchoolsUseCase,
                    observePlanAssignmentsUseCase = appContainer.observePlanAssignmentsUseCase
                )
            }
        }
    )

    val schoolsViewModel: SchoolsViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                SchoolsViewModel(
                    getSchoolsUseCase = appContainer.getSchoolsUseCase,
                    refreshSchoolsUseCase = appContainer.refreshSchoolsUseCase,
                    saveSchoolUseCase = appContainer.saveSchoolUseCase,
                    getAdministrationsUseCase = appContainer.getAdministrationsUseCase,
                    refreshAdministrationsUseCase = appContainer.refreshAdministrationsUseCase,
                    initialAdministrationFilter = currentUser.administrationId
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
                    initialAdministrationFilter = currentUser.administrationId
                )
            }
        }
    )

    val usersUiState by usersViewModel.uiState.collectAsStateWithLifecycle()

    val reportsViewModel: ReportsViewModel = viewModel(
        key = "reports_${currentUser.uid}_${currentUser.administrationId}",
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
                        Text("لوحة مدير الإدارة التعليمية", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "${currentUser.fullName} | إدارة: ${currentUser.administrationId}",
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
                    containerColor = MaterialTheme.colorScheme.secondary,
                    titleContentColor = MaterialTheme.colorScheme.onSecondary,
                    actionIconContentColor = MaterialTheme.colorScheme.onSecondary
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
                                1 -> Icon(Icons.Default.School, contentDescription = null)
                                2 -> Icon(Icons.Default.People, contentDescription = null)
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
            if (selectedTab == 1 && !schoolsUiState.isAccessDenied) {
                FloatingActionButton(
                    onClick = { schoolsViewModel.openAddDialog(currentUser.administrationId) },
                    modifier = Modifier.testTag("add_school_fab"),
                    containerColor = MaterialTheme.colorScheme.secondary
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
                0 -> MonthlyPlansTabContent(
                    viewModel = monthlyPlansViewModel,
                    appContainer = appContainer,
                    canSelectAdministration = false,
                    canCreateAndEdit = true
                )
                1 -> SchoolsTabContent(
                    uiState = schoolsUiState,
                    canSelectAdministration = false,
                    onSearchQueryChange = schoolsViewModel::onSearchQueryChange,
                    onAdministrationFilterChange = {},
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
                2 -> UsersTabContent(
                    uiState = usersUiState,
                    onSearchQueryChange = usersViewModel::onSearchQueryChange,
                    onRoleFilterChange = usersViewModel::setRoleFilter,
                    onAdministrationFilterChange = usersViewModel::setAdministrationFilter,
                    onRefresh = usersViewModel::refresh,
                    onUserClick = usersViewModel::selectUserForDetail,
                    onDismissDetail = { usersViewModel.selectUserForDetail(null) },
                    onClearError = usersViewModel::clearError
                )
                3 -> ReportsTabContent(viewModel = reportsViewModel)
            }
        }
    }
}
