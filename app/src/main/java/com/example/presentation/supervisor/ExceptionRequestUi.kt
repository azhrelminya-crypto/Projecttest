package com.example.presentation.supervisor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.School
import com.example.domain.model.User
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.ObserveMonthlyPlansUseCase
import com.example.domain.usecase.ObservePlanAssignmentsUseCase
import com.example.domain.usecase.SubmitExceptionRequestUseCase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class EligibleExceptionAssignmentItem(
    val assignment: PlanAssignment,
    val schoolName: String
)

data class ExceptionRequestUiState(
    val isDialogVisible: Boolean = false,
    val eligibleAssignments: List<EligibleExceptionAssignmentItem> = emptyList(),
    val selectedAssignmentId: String? = null,
    val reason: String = "",
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null,
    val successMessage: String? = null
)

class ExceptionRequestViewModel(
    observeMonthlyPlansUseCase: ObserveMonthlyPlansUseCase,
    observePlanAssignmentsUseCase: ObservePlanAssignmentsUseCase,
    getSchoolsUseCase: GetSchoolsUseCase,
    private val submitExceptionRequestUseCase: SubmitExceptionRequestUseCase,
    private val currentUser: User
) : ViewModel() {

    private val _uiState = MutableStateFlow(ExceptionRequestUiState())
    val uiState: StateFlow<ExceptionRequestUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                observeMonthlyPlansUseCase(
                    administrationId = OrgConstants.MINYA_AZHARI_ZONE_ID,
                    supervisorId = currentUser.employeeId
                ),
                observePlanAssignmentsUseCase(
                    planId = null,
                    administrationId = null,
                    supervisorId = currentUser.employeeId
                ),
                getSchoolsUseCase()
            ) { plans, assignments, schools ->
                val openPlanIds = plans
                    .filter {
                        it.status != MonthlyPlanStatus.COMPLETED &&
                            it.status != MonthlyPlanStatus.CANCELLED
                    }
                    .map { it.planId }
                    .toSet()
                val schoolMap = schools.associateBy(School::schoolId)
                assignments
                    .filter { asg ->
                        asg.planId in openPlanIds &&
                            asg.supervisorId == currentUser.employeeId &&
                            asg.status != PlanAssignmentStatus.COMPLETED &&
                            asg.status != PlanAssignmentStatus.EXEMPTED
                    }
                    .mapNotNull { asg ->
                        val school = schoolMap[asg.schoolId]
                        if (school != null && school.isActive && school.type == OrgConstants.INSTITUTE_TYPE &&
                            school.administrationId == asg.administrationId
                        ) {
                            EligibleExceptionAssignmentItem(
                                assignment = asg,
                                schoolName = school.name
                            )
                        } else {
                            null
                        }
                    }
            }.collect { eligible ->
                _uiState.update { state ->
                    val validSelection = eligible.any { it.assignment.assignmentId == state.selectedAssignmentId }
                    state.copy(
                        eligibleAssignments = eligible,
                        selectedAssignmentId = if (validSelection) {
                            state.selectedAssignmentId
                        } else {
                            eligible.firstOrNull()?.assignment?.assignmentId
                        }
                    )
                }
            }
        }
    }

    fun openDialog() {
        _uiState.update {
            it.copy(
                isDialogVisible = true,
                errorMessage = null,
                successMessage = null
            )
        }
    }

    fun dismissDialog() {
        if (_uiState.value.isSubmitting) return
        _uiState.update {
            it.copy(
                isDialogVisible = false,
                errorMessage = null
            )
        }
    }

    fun selectAssignment(assignmentId: String) {
        _uiState.update { it.copy(selectedAssignmentId = assignmentId, errorMessage = null) }
    }

    fun onReasonChange(reason: String) {
        _uiState.update { it.copy(reason = reason, errorMessage = null) }
    }

    fun submit() {
        val state = _uiState.value
        val selected = state.eligibleAssignments.firstOrNull {
            it.assignment.assignmentId == state.selectedAssignmentId
        }
        if (selected == null) {
            _uiState.update { it.copy(errorMessage = "لا يوجد تكليف نشط مؤهل لتقديم طلب استثناء.") }
            return
        }
        val adminId = selected.assignment.administrationId?.trim().orEmpty()
        if (adminId.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "معرف الإدارة التعليمية غير متوفر لهذا التكليف.") }
            return
        }
        val trimmedReason = state.reason.trim()
        if (trimmedReason.length !in 3..500) {
            _uiState.update { it.copy(errorMessage = "سبب طلب الاستثناء يجب أن يكون بين 3 و500 حرف.") }
            return
        }
        if (state.isSubmitting) return

        _uiState.update { it.copy(isSubmitting = true, errorMessage = null, successMessage = null) }
        viewModelScope.launch {
            val result = submitExceptionRequestUseCase(
                administrationId = adminId,
                schoolId = selected.assignment.schoolId,
                reason = trimmedReason,
                planId = selected.assignment.planId,
                assignmentId = selected.assignment.assignmentId
            )
            result.fold(
                onSuccess = {
                    _uiState.update {
                        it.copy(
                            isSubmitting = false,
                            isDialogVisible = false,
                            reason = "",
                            errorMessage = null,
                            successMessage = "تم إرسال طلب الاستثناء بنجاح بانتظار قرار الإدارة المختصة."
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isSubmitting = false,
                            errorMessage = error.message ?: "تعذر إرسال طلب الاستثناء."
                        )
                    }
                }
            )
        }
    }

    fun clearSuccessMessage() {
        _uiState.update { it.copy(successMessage = null) }
    }
}

@Composable
fun ExceptionRequestDialog(
    uiState: ExceptionRequestUiState,
    onDismiss: () -> Unit,
    onSelectAssignment: (String) -> Unit,
    onReasonChange: (String) -> Unit,
    onSubmit: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("تقديم طلب استثناء") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (uiState.eligibleAssignments.isEmpty()) {
                    Text(
                        text = "لا توجد تكليفات نشطة على معاهد مؤهلة ضمن خطط مفتوحة حاليًا.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = "اختر التكليف المرتبط بالمعهد:",
                        style = MaterialTheme.typography.labelLarge
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(
                            items = uiState.eligibleAssignments,
                            key = { it.assignment.assignmentId }
                        ) { item ->
                            val selected = item.assignment.assignmentId == uiState.selectedAssignmentId
                            FilterChip(
                                selected = selected,
                                onClick = { onSelectAssignment(item.assignment.assignmentId) },
                                label = {
                                    Text("${item.schoolName} (${item.assignment.administrationId})")
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("exception_assignment_chip_${item.assignment.assignmentId}")
                            )
                        }
                    }
                    OutlinedTextField(
                        value = uiState.reason,
                        onValueChange = onReasonChange,
                        label = { Text("سبب طلب الاستثناء") },
                        placeholder = { Text("أدخل السبب الرسمي (3 إلى 500 حرف)") },
                        minLines = 2,
                        maxLines = 4,
                        enabled = !uiState.isSubmitting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("exception_reason_input")
                    )
                }
                if (uiState.errorMessage != null) {
                    Text(
                        text = uiState.errorMessage,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("exception_error_text")
                    )
                }
                if (uiState.isSubmitting) {
                    CircularProgressIndicator()
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSubmit,
                enabled = !uiState.isSubmitting && uiState.eligibleAssignments.isNotEmpty(),
                modifier = Modifier.testTag("submit_exception_request_button")
            ) {
                Text("إرسال الطلب")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !uiState.isSubmitting,
                modifier = Modifier.testTag("cancel_exception_request_button")
            ) {
                Text("إلغاء")
            }
        }
    )
}
