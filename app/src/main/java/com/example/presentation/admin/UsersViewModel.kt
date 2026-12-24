package com.example.presentation.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.remote.PlanFirestoreSupport
import com.example.data.remote.UserDirectoryNetworkException
import com.example.data.remote.UserDirectoryPermissionException
import com.example.domain.model.Administration
import com.example.domain.model.OrgConstants
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.isAnySupervisor
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshUsersUseCase
import com.example.domain.usecase.CreateSupervisorUseCase
import com.example.security.ProvisionSupervisorParams
import com.example.security.ProvisionSupervisorResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UsersUiState(
    val users: List<User> = emptyList(),
    val administrations: List<Administration> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isAccessDenied: Boolean = false,
    val isServerVerified: Boolean = false,
    val searchQuery: String = "",
    val selectedRoleFilter: UserRole? = null,
    val selectedAdministrationFilter: String? = null,
    val selectedUserForDetail: User? = null,
    val errorMessage: String? = null,
    val isOfflineCachedNotice: Boolean = false,
    val currentUser: User? = null,
    val isAddSupervisorDialogOpen: Boolean = false,
    val isCreatingSupervisor: Boolean = false,
    val createSupervisorError: String? = null,
    val successMessage: String? = null
)

class UsersViewModel(
    private val getUsersUseCase: GetUsersUseCase,
    private val refreshUsersUseCase: RefreshUsersUseCase,
    private val getAdministrationsUseCase: GetAdministrationsUseCase,
    private val refreshAdministrationsUseCase: RefreshAdministrationsUseCase,
    private val currentUser: User,
    private val initialAdministrationFilter: String? = null,
    private val createSupervisorUseCase: CreateSupervisorUseCase? = null
) : ViewModel() {

    private val lockedAdminFilter: String? =
        if (currentUser.role == UserRole.ADMINISTRATION_MANAGER) {
            currentUser.administrationId
        } else {
            initialAdministrationFilter
        }

    private val lockedRoleFilter: UserRole? =
        if (currentUser.role == UserRole.ADMINISTRATION_MANAGER) {
            UserRole.SUPERVISOR
        } else {
            null
        }

    private val _uiState = MutableStateFlow(
        UsersUiState(
            currentUser = currentUser,
            selectedRoleFilter = lockedRoleFilter,
            selectedAdministrationFilter = lockedAdminFilter,
            isAccessDenied = !isCallerEligible(currentUser),
            errorMessage = if (!isCallerEligible(currentUser)) {
                "ليس لديك صلاحية للوصول إلى دليل المستخدمين."
            } else {
                null
            }
        )
    )
    val uiState: StateFlow<UsersUiState> = _uiState.asStateFlow()

    private var observeUsersJob: Job? = null
    private var observeAdministrationsJob: Job? = null
    private var refreshJob: Job? = null

    init {
        if (isCallerEligible(currentUser)) {
            observeAdministrations()
            observeUsers()
            refresh()
        }
    }

    private fun isCallerEligible(user: User): Boolean {
        return user.isActive &&
            user.isApproved &&
            !user.role.isAnySupervisor
    }

    private fun observeAdministrations() {
        observeAdministrationsJob?.cancel()
        observeAdministrationsJob = viewModelScope.launch {
            getAdministrationsUseCase().collect { list ->
                _uiState.update { it.copy(administrations = list) }
            }
        }
    }

    private fun observeUsers() {
        if (!isCallerEligible(currentUser)) {
            _uiState.update {
                it.copy(
                    users = emptyList(),
                    isAccessDenied = true,
                    selectedUserForDetail = null
                )
            }
            return
        }

        observeUsersJob?.cancel()
        val state = _uiState.value
        val roleFilter = if (currentUser.role == UserRole.ADMINISTRATION_MANAGER) {
            UserRole.SUPERVISOR
        } else {
            state.selectedRoleFilter
        }
        val adminFilter = if (currentUser.role == UserRole.ADMINISTRATION_MANAGER) {
            currentUser.administrationId
        } else {
            state.selectedAdministrationFilter
        }

        observeUsersJob = viewModelScope.launch {
            getUsersUseCase(roleFilter, adminFilter).collect { list ->
                _uiState.update { current ->
                    current.copy(
                        users = if (current.isAccessDenied) emptyList() else list
                    )
                }
            }
        }
    }

    fun setRoleFilter(role: UserRole?) {
        if (currentUser.role != UserRole.GENERAL_ADMIN || _uiState.value.isAccessDenied) return
        _uiState.update { it.copy(selectedRoleFilter = role, isServerVerified = false) }
        observeUsers()
        refresh()
    }

    fun setAdministrationFilter(adminId: String?) {
        if (currentUser.role != UserRole.GENERAL_ADMIN || _uiState.value.isAccessDenied) return
        _uiState.update { it.copy(selectedAdministrationFilter = adminId, isServerVerified = false) }
        observeUsers()
        refresh()
    }

    fun onSearchQueryChange(query: String) {
        if (_uiState.value.isAccessDenied) return
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun selectUserForDetail(user: User?) {
        if (_uiState.value.isAccessDenied && user != null) return
        if (user != null && currentUser.role == UserRole.ADMINISTRATION_MANAGER) {
            if (user.role != UserRole.SUPERVISOR || user.administrationId != currentUser.administrationId) {
                return
            }
        }
        _uiState.update { it.copy(selectedUserForDetail = user) }
    }

    fun refresh() {
        if (!isCallerEligible(currentUser) || _uiState.value.isAccessDenied) {
            observeUsersJob?.cancel()
            observeAdministrationsJob?.cancel()
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isRefreshing = false,
                    isAccessDenied = true,
                    isServerVerified = false,
                    users = emptyList(),
                    administrations = emptyList(),
                    selectedUserForDetail = null,
                    isOfflineCachedNotice = false,
                    errorMessage = "ليس لديك صلاحية للوصول إلى دليل المستخدمين."
                )
            }
            return
        }

        refreshJob?.cancel()
        val activeJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRefreshing = true,
                    isLoading = it.users.isEmpty(),
                    errorMessage = null,
                    isOfflineCachedNotice = false,
                    isServerVerified = false
                )
            }

            val usersResult = refreshUsersUseCase()
            if (coroutineContext[Job]?.isActive != true) return@launch

            if (usersResult.isFailure) {
                val error = usersResult.exceptionOrNull()
                when {
                    error is UserDirectoryPermissionException || error is SecurityException -> {
                        observeUsersJob?.cancel()
                        observeAdministrationsJob?.cancel()
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                isAccessDenied = true,
                                isServerVerified = false,
                                users = emptyList(),
                                administrations = emptyList(),
                                selectedUserForDetail = null,
                                isOfflineCachedNotice = false,
                                errorMessage = error.message ?: "ليس لديك صلاحية للوصول إلى دليل المستخدمين."
                            )
                        }
                    }
                    error is UserDirectoryNetworkException || PlanFirestoreSupport.isNetworkFailure(error) -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                isAccessDenied = false,
                                isServerVerified = false,
                                isOfflineCachedNotice = true,
                                errorMessage = error?.message
                            )
                        }
                    }
                    else -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                isAccessDenied = false,
                                isServerVerified = false,
                                isOfflineCachedNotice = false,
                                errorMessage = error?.message ?: "تعذر تحديث دليل المستخدمين من الخادم حاليًا."
                            )
                        }
                    }
                }
                return@launch
            }

            val adminsResult = refreshAdministrationsUseCase()
            if (coroutineContext[Job]?.isActive != true) return@launch

            if (adminsResult.isFailure) {
                val adminError = adminsResult.exceptionOrNull()
                when {
                    adminError is SecurityException -> {
                        observeUsersJob?.cancel()
                        observeAdministrationsJob?.cancel()
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                isAccessDenied = true,
                                isServerVerified = false,
                                users = emptyList(),
                                administrations = emptyList(),
                                selectedUserForDetail = null,
                                isOfflineCachedNotice = false,
                                errorMessage = adminError.message ?: "ليس لديك صلاحية للوصول إلى الإدارات التعليمية."
                            )
                        }
                    }
                    PlanFirestoreSupport.isNetworkFailure(adminError) -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                isAccessDenied = false,
                                isServerVerified = false,
                                isOfflineCachedNotice = true,
                                errorMessage = "تم تحديث المستخدمين لكن تعذر الاتصال بالخادم لتحديث قائمة الإدارات؛ قد تكون البيانات غير محدثة."
                            )
                        }
                    }
                    else -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                isAccessDenied = false,
                                isServerVerified = false,
                                isOfflineCachedNotice = false,
                                errorMessage = adminError?.message ?: "تعذر تحديث قائمة الإدارات من الخادم."
                            )
                        }
                    }
                }
            } else {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        isAccessDenied = false,
                        isServerVerified = true,
                        isOfflineCachedNotice = false,
                        errorMessage = null
                    )
                }
            }
        }
        refreshJob = activeJob
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun openAddSupervisorDialog() {
        if (currentUser.role != UserRole.GENERAL_ADMIN || _uiState.value.isAccessDenied) return
        _uiState.update {
            it.copy(
                isAddSupervisorDialogOpen = true,
                createSupervisorError = null
            )
        }
    }

    fun closeAddSupervisorDialog() {
        _uiState.update {
            it.copy(
                isAddSupervisorDialogOpen = false,
                isCreatingSupervisor = false,
                createSupervisorError = null
            )
        }
    }

    fun clearSuccessMessage() {
        _uiState.update { it.copy(successMessage = null) }
    }

    fun createSupervisor(
        employeeId: String,
        fullName: String,
        administrationId: String,
        password: String,
        specialization: String? = null,
        phone: String? = null,
        role: UserRole = UserRole.SUPERVISOR
    ) {
        if (currentUser.role != UserRole.GENERAL_ADMIN || _uiState.value.isAccessDenied) {
            _uiState.update { it.copy(createSupervisorError = "ليس لديك صلاحية لإضافة موجه جديد.") }
            return
        }

        val useCase = createSupervisorUseCase
        if (useCase == null) {
            _uiState.update { it.copy(createSupervisorError = "خدمة إنشاء الموجهين غير مهيأة.") }
            return
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isCreatingSupervisor = true,
                    createSupervisorError = null
                )
            }

            val resolvedAdminId = if (role == UserRole.GENERAL_SUPERVISOR) {
                val trimmed = administrationId.trim()
                if (trimmed.isNotEmpty() && trimmed != OrgConstants.MINYA_AZHARI_ZONE_ID) {
                    _uiState.update {
                        it.copy(
                            isCreatingSupervisor = false,
                            createSupervisorError = "الموجه العام يجب أن يتبع تنظيمًا ${OrgConstants.MINYA_AZHARI_ZONE_NAME} (${OrgConstants.MINYA_AZHARI_ZONE_ID}) فقط."
                        )
                    }
                    return@launch
                }
                OrgConstants.MINYA_AZHARI_ZONE_ID
            } else {
                administrationId
            }

            val result = useCase(
                ProvisionSupervisorParams(
                    employeeId = employeeId,
                    fullName = fullName,
                    administrationId = resolvedAdminId,
                    initialPassword = password,
                    specialization = specialization,
                    phone = phone,
                    role = role
                )
            )

            when (result) {
                is ProvisionSupervisorResult.Success -> {
                    val roleLabel = OrgConstants.roleDisplayName(result.user.role)
                    _uiState.update {
                        it.copy(
                            isCreatingSupervisor = false,
                            isAddSupervisorDialogOpen = false,
                            createSupervisorError = null,
                            successMessage = "تم إضافة $roleLabel (${result.user.fullName}) بنجاح بحالة نشط وقيد الاعتماد."
                        )
                    }
                    refresh()
                }
                is ProvisionSupervisorResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isCreatingSupervisor = false,
                            createSupervisorError = result.message
                        )
                    }
                }
            }
        }
    }
}

