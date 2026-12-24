package com.example.presentation.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.remote.PlanFirestoreSupport
import com.example.domain.model.Administration
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.SaveAdministrationUseCase
import com.example.security.AdministrationValidationError
import com.example.security.AdministrationValidationResult
import com.example.security.AdministrationValidator
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AdministrationsUiState(
    val administrations: List<Administration> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isOfflineCached: Boolean = false,
    val isServerVerified: Boolean = false,
    val isAccessDenied: Boolean = false,
    val searchQuery: String = "",
    val errorMessage: String? = null,
    val successMessage: String? = null,
    val isDialogVisible: Boolean = false,
    val isEditing: Boolean = false,
    val dialogAdministrationId: String = "",
    val dialogName: String = "",
    val dialogManagerName: String = "",
    val dialogContactInfo: String = "",
    val dialogIsActive: Boolean = true,
    val idError: String? = null,
    val nameError: String? = null,
    val managerNameError: String? = null
)

class GeneralAdminAdministrationsViewModel(
    private val getAdministrationsUseCase: GetAdministrationsUseCase,
    private val refreshAdministrationsUseCase: RefreshAdministrationsUseCase,
    private val saveAdministrationUseCase: SaveAdministrationUseCase
) : ViewModel() {

    private val _uiState = MutableStateFlow(AdministrationsUiState())
    val uiState: StateFlow<AdministrationsUiState> = _uiState.asStateFlow()

    private var observeJob: Job? = null
    private var refreshJob: Job? = null

    init {
        observeAdministrations()
        refresh()
    }

    private fun observeAdministrations() {
        observeJob?.cancel()
        observeJob = viewModelScope.launch {
            getAdministrationsUseCase().collect { list ->
                _uiState.update { current ->
                    current.copy(administrations = if (current.isAccessDenied) emptyList() else list)
                }
            }
        }
    }

    fun refresh() {
        if (_uiState.value.isAccessDenied) return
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
            val result = refreshAdministrationsUseCase()
            if (coroutineContext[Job]?.isActive == true) {
                if (result.isFailure) {
                    val error = result.exceptionOrNull()
                    if (error is SecurityException) {
                        observeJob?.cancel()
                        _uiState.update {
                            it.copy(
                                isRefreshing = false,
                                isOfflineCached = false,
                                isServerVerified = false,
                                isAccessDenied = true,
                                administrations = emptyList(),
                                isDialogVisible = false,
                                errorMessage = error.message ?: "ليس لديك صلاحية للوصول إلى الإدارات التعليمية."
                            )
                        }
                    } else {
                        val isNetwork = PlanFirestoreSupport.isNetworkFailure(error)
                        _uiState.update {
                            it.copy(
                                isRefreshing = false,
                                isOfflineCached = isNetwork,
                                isServerVerified = false,
                                errorMessage = if (isNetwork) {
                                    "تعذر الاتصال بالخادم؛ يتم عرض الإدارات المحفوظة محليًا (غير محدثة من الخادم)."
                                } else {
                                    error?.message ?: "تعذر تحديث قائمة الإدارات من الخادم."
                                }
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

    fun openAddDialog() {
        if (_uiState.value.isAccessDenied) return
        _uiState.update {
            it.copy(
                isDialogVisible = true,
                isEditing = false,
                dialogAdministrationId = "",
                dialogName = "",
                dialogManagerName = "",
                dialogContactInfo = "",
                dialogIsActive = true,
                idError = null,
                nameError = null,
                managerNameError = null,
                errorMessage = null,
                successMessage = null
            )
        }
    }

    fun openEditDialog(admin: Administration) {
        if (_uiState.value.isAccessDenied) return
        _uiState.update {
            it.copy(
                isDialogVisible = true,
                isEditing = true,
                dialogAdministrationId = admin.administrationId,
                dialogName = admin.name,
                dialogManagerName = admin.managerName,
                dialogContactInfo = admin.contactInfo,
                dialogIsActive = admin.isActive,
                idError = null,
                nameError = null,
                managerNameError = null,
                errorMessage = null,
                successMessage = null
            )
        }
    }

    fun closeDialog() {
        _uiState.update { it.copy(isDialogVisible = false) }
    }

    fun onDialogIdChange(value: String) {
        _uiState.update { it.copy(dialogAdministrationId = value, idError = null) }
    }

    fun onDialogNameChange(value: String) {
        _uiState.update { it.copy(dialogName = value, nameError = null) }
    }

    fun onDialogManagerChange(value: String) {
        _uiState.update { it.copy(dialogManagerName = value, managerNameError = null) }
    }

    fun onDialogContactChange(value: String) {
        _uiState.update { it.copy(dialogContactInfo = value) }
    }

    fun onDialogActiveChange(active: Boolean) {
        _uiState.update { it.copy(dialogIsActive = active) }
    }

    fun saveAdministration() {
        val current = _uiState.value
        if (current.isAccessDenied) return
        val validation = AdministrationValidator.validate(
            administrationId = current.dialogAdministrationId,
            name = current.dialogName,
            managerName = current.dialogManagerName,
            contactInfo = current.dialogContactInfo
        )

        if (validation is AdministrationValidationResult.Invalid) {
            val idErr = if (validation.errors.contains(AdministrationValidationError.INVALID_ID)) "معرّف غير صالح" else null
            val nameErr = if (validation.errors.contains(AdministrationValidationError.INVALID_NAME)) "اسم غير صالح" else null
            val mgrErr = if (validation.errors.contains(AdministrationValidationError.INVALID_MANAGER_NAME)) "اسم المدير غير صالح" else null
            _uiState.update {
                it.copy(
                    idError = idErr,
                    nameError = nameErr,
                    managerNameError = mgrErr,
                    errorMessage = validation.message
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, successMessage = null) }
            val admin = Administration(
                administrationId = current.dialogAdministrationId.trim(),
                name = current.dialogName.trim(),
                managerName = current.dialogManagerName.trim(),
                contactInfo = current.dialogContactInfo.trim(),
                isActive = current.dialogIsActive
            )
            val result = saveAdministrationUseCase(admin, isNew = !current.isEditing)
            if (result.isSuccess) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isDialogVisible = false,
                        successMessage = if (current.isEditing) "تم تعديل الإدارة بنجاح." else "تمت إضافة الإدارة بنجاح."
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = result.exceptionOrNull()?.message ?: "حدث خطأ أثناء الحفظ."
                    )
                }
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, successMessage = null) }
    }
}
