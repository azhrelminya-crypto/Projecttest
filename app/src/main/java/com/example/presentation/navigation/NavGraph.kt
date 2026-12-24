package com.example.presentation.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.di.AppContainer
import com.example.domain.model.UserRole
import com.example.presentation.admin.GeneralAdminScreen
import com.example.presentation.auth.LoginScreen
import com.example.presentation.auth.LoginViewModel
import com.example.presentation.manager.AdminManagerScreen
import com.example.presentation.supervisor.GeneralSupervisorScreen
import com.example.presentation.supervisor.SupervisorScreen

@Composable
fun SupervisorNavGraph(appContainer: AppContainer) {
    val loginViewModel: LoginViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                LoginViewModel(
                    loginUseCase = appContainer.loginUseCase,
                    verifySessionUseCase = appContainer.verifySessionUseCase,
                    signOutUseCase = appContainer.signOutUseCase,
                    authRepository = appContainer.authRepository
                )
            }
        }
    )

    val loginUiState by loginViewModel.uiState.collectAsStateWithLifecycle()
    val authenticatedUser = loginUiState.authenticatedUser

    if (authenticatedUser == null) {
        LoginScreen(
            uiState = loginUiState,
            onEmployeeIdChange = loginViewModel::onEmployeeIdChange,
            onPasswordChange = loginViewModel::onPasswordChange,
            onTogglePasswordVisibility = loginViewModel::onTogglePasswordVisibility,
            onRememberEmployeeIdChange = loginViewModel::onRememberEmployeeIdChange,
            onKeepSignedInChange = loginViewModel::onKeepSignedInChange,
            onLoginClick = loginViewModel::login
        )
    } else {
        key(authenticatedUser.uid) {
            when (authenticatedUser.role) {
                UserRole.GENERAL_ADMIN -> {
                    GeneralAdminScreen(
                        currentUser = authenticatedUser,
                        onLogout = loginViewModel::logout
                    )
                }
                UserRole.ADMINISTRATION_MANAGER -> {
                    AdminManagerScreen(
                        currentUser = authenticatedUser,
                        onLogout = loginViewModel::logout
                    )
                }
                UserRole.SUPERVISOR -> {
                    SupervisorScreen(
                        currentUser = authenticatedUser,
                        onLogout = loginViewModel::logout
                    )
                }
                UserRole.GENERAL_SUPERVISOR -> {
                    GeneralSupervisorScreen(
                        currentUser = authenticatedUser,
                        onLogout = loginViewModel::logout
                    )
                }
            }
        }
    }
}
