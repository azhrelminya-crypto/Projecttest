package com.example.presentation.plans

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.remote.PlanFirestoreSupport
import com.example.data.remote.PlanRemoteNetworkException
import com.example.data.remote.PlanRemotePermissionException
import com.example.domain.model.PlanHistory
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.isAnySupervisor
import com.example.domain.usecase.ObservePlanHistoryUseCase
import com.example.domain.usecase.RefreshPlanHistoryUseCase
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PlanHistoryUiState(
    val currentUser: User,
    val planId: String,
    val planAdministrationId: String,
    val historyEntries: List<PlanHistory> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isOfflineCached: Boolean = false,
    val isServerVerified: Boolean = false,
    val isAccessDenied: Boolean = false,
    val errorMessage: String? = null,
    val searchQuery: String = ""
)

class PlanHistoryViewModel(
    private val observePlanHistoryUseCase: ObservePlanHistoryUseCase,
    private val refreshPlanHistoryUseCase: RefreshPlanHistoryUseCase,
    private val currentUser: User,
    val planId: String,
    val planAdministrationId: String
) : ViewModel() {

    private val isDenied: Boolean = when {
        !currentUser.isActive || !currentUser.isApproved -> true
        currentUser.role.isAnySupervisor -> true
        currentUser.role == UserRole.ADMINISTRATION_MANAGER -> planAdministrationId != currentUser.administrationId
        currentUser.role == UserRole.GENERAL_ADMIN -> false
        else -> true
    }

    private val accessDeniedMessage: String? = when {
        !currentUser.isActive || !currentUser.isApproved ->
            "الحساب الحالي غير نشط أو غير معتمد للوصول إلى سجل تغييرات الخطة."
        currentUser.role.isAnySupervisor ->
            "الموجه لا يملك صلاحية الاطلاع على سجل تغييرات الخطط الشهرية."
        currentUser.role == UserRole.ADMINISTRATION_MANAGER && planAdministrationId != currentUser.administrationId ->
            "مدير الإدارة لا يملك صلاحية عرض سجل تغييرات خطة تتبع إدارة تعليمية أخرى."
        else -> null
    }

    private val _uiState = MutableStateFlow(
        PlanHistoryUiState(
            currentUser = currentUser,
            planId = planId,
            planAdministrationId = planAdministrationId,
            isAccessDenied = isDenied,
            errorMessage = accessDeniedMessage
        )
    )
    val uiState: StateFlow<PlanHistoryUiState> = _uiState.asStateFlow()

    private var observeJob: Job? = null
    private var refreshJob: Job? = null

    init {
        if (!isDenied) {
            observeHistory()
            refresh()
        }
    }

    private fun observeHistory() {
        if (isDenied) return
        observeJob?.cancel()
        observeJob = viewModelScope.launch {
            observePlanHistoryUseCase(planId = planId, administrationId = planAdministrationId).collect { list ->
                _uiState.update { current ->
                    current.copy(
                        historyEntries = if (current.isAccessDenied) emptyList() else list
                    )
                }
            }
        }
    }

    fun refresh() {
        if (isDenied || _uiState.value.isAccessDenied) return
        refreshJob?.cancel()
        val activeJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRefreshing = true,
                    errorMessage = null,
                    isOfflineCached = false,
                    isServerVerified = false
                )
            }
            val result = refreshPlanHistoryUseCase(planId = planId, administrationId = planAdministrationId)

            if (coroutineContext[Job]?.isActive == true) {
                if (result.isFailure) {
                    val ex = result.exceptionOrNull()
                    if (ex is PlanRemotePermissionException || ex is SecurityException) {
                        observeJob?.cancel()
                        _uiState.update {
                            it.copy(
                                isRefreshing = false,
                                isOfflineCached = false,
                                isServerVerified = false,
                                isAccessDenied = true,
                                historyEntries = emptyList(),
                                errorMessage = ex.message ?: "ليس لديك صلاحية لعرض هذا السجل."
                            )
                        }
                    } else {
                        val isNetwork = PlanFirestoreSupport.isNetworkFailure(ex)
                        val msg = when {
                            isNetwork -> "تعذر الاتصال بالخادم؛ يتم عرض السجلات المحفوظة محليًا (غير محدثة من الخادم)."
                            else -> ex?.message ?: "حدث خطأ أثناء تحديث سجل التغييرات من الخادم."
                        }
                        _uiState.update {
                            it.copy(
                                isRefreshing = false,
                                isOfflineCached = isNetwork,
                                isServerVerified = false,
                                errorMessage = msg
                            )
                        }
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isRefreshing = false,
                            isOfflineCached = false,
                            isServerVerified = true
                        )
                    }
                }
            }
        }
        refreshJob = activeJob
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun clearError() {
        if (!isDenied && !_uiState.value.isAccessDenied) {
            _uiState.update { it.copy(errorMessage = null) }
        }
    }
}
