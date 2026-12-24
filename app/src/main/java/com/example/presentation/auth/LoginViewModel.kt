package com.example.presentation.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.AuthOutcome
import com.example.domain.model.SignOutResult
import com.example.domain.model.User
import com.example.domain.repository.AuthRepository
import com.example.domain.usecase.LoginUseCase
import com.example.domain.usecase.SignOutUseCase
import com.example.domain.usecase.VerifySessionUseCase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LoginUiState(
    val employeeIdInput: String = "",
    val passwordInput: String = "",
    val isPasswordVisible: Boolean = false,
    val rememberEmployeeId: Boolean = false,
    val keepSignedIn: Boolean = false,
    val isLoading: Boolean = false,
    val isCheckingSession: Boolean = true,
    val errorMessage: String? = null,
    val authenticatedUser: User? = null,
    val isOfflineUnverifiedSession: Boolean = false
)

class LoginViewModel(
    private val loginUseCase: LoginUseCase,
    private val verifySessionUseCase: VerifySessionUseCase,
    private val signOutUseCase: SignOutUseCase,
    private val authRepository: AuthRepository
) : ViewModel() {

    internal val authRepositoryRef: AuthRepository
        get() = authRepository

    private val _uiState = MutableStateFlow(
        LoginUiState(
            employeeIdInput = authRepository.getRememberedEmployeeId(),
            rememberEmployeeId = authRepository.isRememberEmployeeIdEnabled(),
            keepSignedIn = authRepository.isKeepSignedInEnabled()
        )
    )
    val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

    init {
        checkExistingSession()
    }

    private fun checkExistingSession() {
        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingSession = true) }
            when (val outcome = verifySessionUseCase()) {
                is AuthOutcome.Success -> {
                    _uiState.update {
                        it.copy(
                            isCheckingSession = false,
                            authenticatedUser = outcome.user,
                            isOfflineUnverifiedSession = !outcome.isServerVerifiedInSession,
                            errorMessage = null
                        )
                    }
                }
                is AuthOutcome.Failure -> {
                    _uiState.update {
                        it.copy(
                            isCheckingSession = false,
                            authenticatedUser = null,
                            isOfflineUnverifiedSession = false,
                            errorMessage = outcome.message
                        )
                    }
                }
                null -> {
                    _uiState.update {
                        it.copy(
                            isCheckingSession = false,
                            authenticatedUser = null,
                            isOfflineUnverifiedSession = false
                        )
                    }
                }
            }
        }
    }

    fun onEmployeeIdChange(value: String) {
        _uiState.update { it.copy(employeeIdInput = value, errorMessage = null) }
    }

    fun onPasswordChange(value: String) {
        _uiState.update { it.copy(passwordInput = value, errorMessage = null) }
    }

    fun onTogglePasswordVisibility() {
        _uiState.update { it.copy(isPasswordVisible = !it.isPasswordVisible) }
    }

    fun onRememberEmployeeIdChange(checked: Boolean) {
        _uiState.update { it.copy(rememberEmployeeId = checked) }
    }

    fun onKeepSignedInChange(checked: Boolean) {
        _uiState.update { it.copy(keepSignedIn = checked) }
    }

    fun login() {
        val current = _uiState.value
        if (current.isLoading || current.isCheckingSession) return

        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            when (
                val outcome = loginUseCase(
                    employeeId = current.employeeIdInput,
                    password = current.passwordInput,
                    rememberEmployeeId = current.rememberEmployeeId,
                    keepSignedIn = current.keepSignedIn
                )
            ) {
                is AuthOutcome.Success -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            passwordInput = "",
                            errorMessage = null,
                            authenticatedUser = outcome.user,
                            isOfflineUnverifiedSession = !outcome.isServerVerifiedInSession
                        )
                    }
                }
                is AuthOutcome.Failure -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            authenticatedUser = null,
                            isOfflineUnverifiedSession = false,
                            errorMessage = outcome.message
                        )
                    }
                }
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            val result = signOutUseCase()
            _uiState.update {
                when (result) {
                    SignOutResult.Completed -> it.copy(
                        passwordInput = "",
                        keepSignedIn = false,
                        authenticatedUser = null,
                        isOfflineUnverifiedSession = false,
                        errorMessage = null
                    )
                    is SignOutResult.OperationInProgress -> it.copy(
                        passwordInput = "",
                        keepSignedIn = false,
                        authenticatedUser = null,
                        isOfflineUnverifiedSession = false,
                        errorMessage = result.message
                    )
                }
            }
        }
    }
}
