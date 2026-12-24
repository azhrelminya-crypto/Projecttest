package com.example.presentation.supervisor

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.MainActivity
import com.example.domain.model.OrgConstants
import com.example.domain.model.User
import com.example.presentation.plans.MonthlyPlansTabContent
import com.example.presentation.plans.MonthlyPlansViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GeneralSupervisorScreen(
    currentUser: User,
    onLogout: () -> Unit
) {
    var selectedTab by remember { mutableStateOf(0) }
    val tabs = listOf("الخطط والتكليفات", "تسجيل الزيارات")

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
                    initialAdministrationFilter = OrgConstants.MINYA_AZHARI_ZONE_ID,
                    initialSupervisorFilter = currentUser.employeeId,
                    refreshAdministrationsUseCase = appContainer.refreshAdministrationsUseCase,
                    refreshUsersUseCase = appContainer.refreshUsersUseCase,
                    getSchoolsUseCase = appContainer.getSchoolsUseCase,
                    refreshSchoolsUseCase = appContainer.refreshSchoolsUseCase,
                    observePlanAssignmentsUseCase = appContainer.observePlanAssignmentsUseCase,
                    createPlanAssignmentUseCase = appContainer.createPlanAssignmentUseCase,
                    createZonePlanWithAssignmentsUseCase = appContainer.createZonePlanWithAssignmentsUseCase
                )
            }
        }
    )

    val visitsViewModel: SupervisorVisitsViewModel = viewModel(
        key = "gen_sup_visits_${currentUser.uid}_${currentUser.administrationId}",
        factory = viewModelFactory {
            initializer {
                SupervisorVisitsViewModel(
                    supervisionRepository = appContainer.supervisionRepository,
                    observeMonthlyPlansUseCase = appContainer.observeMonthlyPlansUseCase,
                    observePlanAssignmentsUseCase = appContainer.observePlanAssignmentsUseCase,
                    getSchoolsUseCase = appContainer.getSchoolsUseCase,
                    saveVisitUseCase = appContainer.saveVisitUseCase,
                    syncPendingVisitsUseCase = appContainer.syncPendingVisitsUseCase,
                    deviceLocationProvider = appContainer.deviceLocationProvider,
                    authSessionProvider = appContainer.authSessionProvider,
                    currentUser = currentUser,
                    refreshMonthlyPlansUseCase = appContainer.refreshMonthlyPlansUseCase,
                    refreshPlanAssignmentsUseCase = appContainer.refreshPlanAssignmentsUseCase,
                    refreshSchoolsUseCase = appContainer.refreshSchoolsUseCase,
                    refreshVisitsUseCase = appContainer.refreshVisitsUseCase
                )
            }
        }
    )

    val visitsUiState by visitsViewModel.uiState.collectAsStateWithLifecycle()

    val exceptionRequestViewModel: ExceptionRequestViewModel = viewModel(
        key = "gen_sup_exc_${currentUser.uid}_${currentUser.administrationId}",
        factory = viewModelFactory {
            initializer {
                ExceptionRequestViewModel(
                    observeMonthlyPlansUseCase = appContainer.observeMonthlyPlansUseCase,
                    observePlanAssignmentsUseCase = appContainer.observePlanAssignmentsUseCase,
                    getSchoolsUseCase = appContainer.getSchoolsUseCase,
                    submitExceptionRequestUseCase = appContainer.submitExceptionRequestUseCase,
                    currentUser = currentUser
                )
            }
        }
    )
    val exceptionUiState by exceptionRequestViewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(exceptionUiState.successMessage) {
        val msg = exceptionUiState.successMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            exceptionRequestViewModel.clearSuccessMessage()
        }
    }

    val locationPermissions = remember {
        arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = (results[Manifest.permission.ACCESS_FINE_LOCATION] == true) ||
            (results[Manifest.permission.ACCESS_COARSE_LOCATION] == true)
        val activity = context.findActivity()
        val shouldShowRationale = if (activity != null) {
            ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) || ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        } else {
            false
        }
        visitsViewModel.onPermissionResult(
            granted = granted,
            shouldShowRationaleAfterDenial = shouldShowRationale
        )
    }

    val onCaptureGpsRequested: () -> Unit = {
        if (visitsViewModel.hasLocationPermission()) {
            visitsViewModel.captureLocation()
        } else {
            val activity = context.findActivity()
            val shouldShowRationale = if (activity != null) {
                ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) || ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            } else {
                false
            }
            if (shouldShowRationale && !visitsUiState.showPermissionRationale) {
                visitsViewModel.onShowPermissionRationale()
            } else {
                permissionLauncher.launch(locationPermissions)
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("لوحة ${OrgConstants.GENERAL_SUPERVISOR_LABEL_AR}", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "${currentUser.fullName} (${currentUser.employeeId}) | ${OrgConstants.MINYA_AZHARI_ZONE_NAME}",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = exceptionRequestViewModel::openDialog,
                        modifier = Modifier.testTag("open_exception_request_button")
                    ) {
                        Icon(Icons.Default.ReportProblem, contentDescription = "تقديم طلب استثناء")
                    }
                    IconButton(
                        onClick = onLogout,
                        modifier = Modifier.testTag("logout_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = "تسجيل الخروج")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.tertiary,
                    titleContentColor = MaterialTheme.colorScheme.onTertiary,
                    actionIconContentColor = MaterialTheme.colorScheme.onTertiary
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
                                else -> Icon(Icons.Default.LocationOn, contentDescription = null)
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
            if (selectedTab == 1 && !visitsUiState.isAccessDenied) {
                FloatingActionButton(
                    onClick = { visitsViewModel.openRecordDialog() },
                    containerColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("record_visit_fab")
                ) {
                    Icon(Icons.Default.LocationOn, contentDescription = "تسجيل زيارة جديدة")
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
                    canCreateAndEdit = true,
                    onRecordVisitForAssignment = { assignment ->
                        selectedTab = 1
                        visitsViewModel.openRecordDialog(preselectedAssignment = assignment)
                    }
                )
                1 -> SupervisorVisitsTabContent(
                    uiState = visitsUiState,
                    onRefresh = visitsViewModel::refreshData,
                    onSyncNow = visitsViewModel::syncNow,
                    onVisitClick = visitsViewModel::selectVisitForDetail,
                    onDismissVisitDetail = { visitsViewModel.selectVisitForDetail(null) },
                    onClearMessages = visitsViewModel::clearMessages
                )
            }
        }
    }

    if (visitsUiState.isRecordDialogVisible) {
        RecordVisitDialog(
            uiState = visitsUiState,
            onDismiss = visitsViewModel::dismissRecordDialog,
            onSelectAssignment = visitsViewModel::selectAssignment,
            onCaptureGpsClick = onCaptureGpsRequested,
            onRequestPermissionFromRationale = {
                permissionLauncher.launch(locationPermissions)
            },
            onOpenAppSettings = {
                val intent = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)
                )
                context.startActivity(intent)
            },
            onNotesChange = visitsViewModel::onNotesChange,
            onExemptedChange = visitsViewModel::onExemptedChange,
            onSubmit = visitsViewModel::submitVisit
        )
    }

    if (exceptionUiState.isDialogVisible) {
        ExceptionRequestDialog(
            uiState = exceptionUiState,
            onDismiss = exceptionRequestViewModel::dismissDialog,
            onSelectAssignment = exceptionRequestViewModel::selectAssignment,
            onReasonChange = exceptionRequestViewModel::onReasonChange,
            onSubmit = exceptionRequestViewModel::submit
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
