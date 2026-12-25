package com.example.presentation.supervisor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.PlanAssignment
import com.example.domain.model.School
import com.example.domain.model.Visit
import com.example.domain.model.VisitApproval
import com.example.domain.model.VisitApprovalDecision
import com.example.domain.model.VisitSyncStatus
import com.example.security.PlanDateUtils
import java.util.Locale

@Composable
fun SupervisorVisitsTabContent(
    uiState: SupervisorVisitsUiState,
    onRefresh: () -> Unit,
    onSyncNow: () -> Unit,
    onVisitClick: (Visit) -> Unit,
    onDismissVisitDetail: () -> Unit,
    onClearMessages: () -> Unit
) {
    val pendingCount = remember(uiState.visits) {
        uiState.visits.count { it.syncStatus == VisitSyncStatus.PENDING || it.syncStatus == VisitSyncStatus.FAILED }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("supervisor_visits_tab")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "الزيارات الميدانية المسجلة",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "الإجمالي: ${uiState.visits.size} | بانتظار المزامنة: $pendingCount",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    onClick = onSyncNow,
                    enabled = !uiState.isSyncing && !uiState.isAccessDenied,
                    modifier = Modifier.testTag("manual_sync_visits_button")
                ) {
                    if (uiState.isSyncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.visit_manual_sync_button))
                }
                IconButton(
                    onClick = onRefresh,
                    enabled = !uiState.isRefreshing && !uiState.isAccessDenied,
                    modifier = Modifier.testTag("refresh_supervisor_visits_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "تحديث")
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (!uiState.isTrustedServerTimeSupported) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("deferred_sync_notice_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.visit_deferred_sync_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (uiState.isRefreshing || uiState.isSyncing) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Spacer(modifier = Modifier.height(8.dp))
        }

        uiState.syncStatusMessage?.let { msg ->
            StatusMessageCard(
                message = msg,
                isError = false,
                onDismiss = onClearMessages,
                tag = "visit_sync_status_banner"
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        uiState.successMessage?.let { msg ->
            StatusMessageCard(
                message = msg,
                isError = false,
                onDismiss = onClearMessages,
                tag = "visit_success_banner"
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (!(uiState.visits.isEmpty() && uiState.isRefreshError)) {
            uiState.errorMessage?.let { msg ->
                StatusMessageCard(
                    message = msg,
                    isError = true,
                    onDismiss = onClearMessages,
                    onRetry = if (uiState.isRefreshError && !uiState.isAccessDenied) onRefresh else null,
                    isRetrying = uiState.isRefreshing,
                    tag = "visit_error_banner"
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
        }

        if (uiState.visits.isEmpty() && uiState.isRefreshError) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("visits_refresh_error_state"),
                contentAlignment = Alignment.Center
            ) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CloudOff,
                            contentDescription = "تعذر تحميل الزيارات",
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = "تعذر تحميل الزيارات من الخادم",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = uiState.errorMessage
                                ?: "حدث خطأ أثناء جلب الزيارات من الخادم. يرجى إعادة المحاولة.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            textAlign = TextAlign.Center
                        )
                        Button(
                            onClick = onRefresh,
                            enabled = !uiState.isRefreshing && !uiState.isAccessDenied,
                            modifier = Modifier.testTag("retry_refresh_visits_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("إعادة المحاولة")
                        }
                    }
                }
            }
        } else if (uiState.visits.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("visits_empty_state"),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Default.LocationOn,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "لا توجد زيارات مسجلة محليًا بعد.",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "اضغط على زر تسجيل زيارة لالتقاط إحداثيات GPS وحفظ الزيارة محليًا.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 80.dp)
            ) {
                items(uiState.visits, key = { it.visitId }) { visit ->
                    val approval = uiState.visitApprovalsByVisitId[visit.visitId]
                    SupervisorVisitCard(
                        visit = visit,
                        approval = approval,
                        onClick = { onVisitClick(visit) }
                    )
                }
            }
        }
    }

    uiState.selectedVisitForDetail?.let { visit ->
        val approval = uiState.visitApprovalsByVisitId[visit.visitId]
        SupervisorVisitDetailDialog(
            visit = visit,
            approval = approval,
            onDismiss = onDismissVisitDetail
        )
    }
}

@Composable
private fun StatusMessageCard(
    message: String,
    isError: Boolean,
    onDismiss: () -> Unit,
    onRetry: (() -> Unit)? = null,
    isRetrying: Boolean = false,
    tag: String
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isError) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.primaryContainer
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onPrimaryContainer
                },
                modifier = Modifier.weight(1f)
            )
            if (onRetry != null) {
                TextButton(
                    onClick = onRetry,
                    enabled = !isRetrying,
                    modifier = Modifier.testTag("retry_refresh_visits_button")
                ) {
                    Text(
                        text = "إعادة المحاولة",
                        color = if (isError) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        }
                    )
                }
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Close, contentDescription = "إغلاق")
            }
        }
    }
}

@Composable
private fun SupervisorVisitCard(
    visit: Visit,
    approval: VisitApproval?,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("supervisor_visit_card_${visit.visitId}"),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = visit.schoolName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ApprovalBadge(approval = approval)
                    VisitSyncBadge(syncStatus = visit.syncStatus)
                }
            }
            Text(
                text = "التاريخ: ${PlanDateUtils.formatDateArabicDisplay(visit.visitDate)} | الإدارة: ${visit.administrationId} | التكليف: ${visit.assignmentId ?: "-"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = String.format(
                    Locale.US,
                    "GPS: %.5f, %.5f (±%.1f م)",
                    visit.latitude,
                    visit.longitude,
                    visit.gpsAccuracyMeters
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            if (visit.notes.isNotBlank()) {
                Text(
                    text = visit.notes,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2
                )
            }
        }
    }
}

@Composable
private fun ApprovalBadge(approval: VisitApproval?) {
    val (label, containerColor, contentColor) = when (approval?.decision) {
        VisitApprovalDecision.APPROVED -> Triple(
            "معتمدة",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer
        )
        VisitApprovalDecision.REJECTED -> Triple(
            "مرفوضة",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer
        )
        else -> Triple(
            "بانتظار المراجعة",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = containerColor
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun VisitSyncBadge(syncStatus: String) {
    val (label, containerColor, contentColor) = when (syncStatus) {
        VisitSyncStatus.SYNCED -> Triple(
            "مرفوعة",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer
        )
        VisitSyncStatus.FAILED -> Triple(
            "تعذر الرفع مؤقتًا (سيُعاد)",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer
        )
        VisitSyncStatus.PERMANENT_FAILURE -> Triple(
            "فشل دائم (تعارض/بيانات غير صالحة)",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer
        )
        VisitSyncStatus.DUPLICATE_CONFLICT -> Triple(
            "تعارض: زيارة مكررة للتكليف",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer
        )
        VisitSyncStatus.LOCAL_ONLY -> Triple(
            "محلية فقط",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer
        )
        else -> Triple(
            "محفوظة محليًا (بانتظار المزامنة)",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer
        )
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = containerColor
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun SupervisorVisitDetailDialog(
    visit: Visit,
    approval: VisitApproval?,
    onDismiss: () -> Unit
) {
    val approvalStatusText = when (approval?.decision) {
        VisitApprovalDecision.APPROVED -> "معتمدة (أُغلق التكليف نهائيًا)"
        VisitApprovalDecision.REJECTED -> "مرفوضة (أُعيد فتح التكليف لزيارة بديلة)"
        else -> "بانتظار المراجعة الإدارية"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("تفاصيل الزيارة الميدانية") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("المدرسة / المعهد: ${visit.schoolName}", fontWeight = FontWeight.Bold)
                Text("الإدارة التعليمية: ${visit.administrationId}")
                Text("معرّف الزيارة: ${visit.visitId}")
                Text("التكليف: ${visit.assignmentId ?: "-"}")
                Text("الخطة: ${visit.planId}")
                Text("التاريخ: ${PlanDateUtils.formatDateArabicDisplay(visit.visitDate)}")
                Text("حالة الاعتماد: $approvalStatusText", fontWeight = FontWeight.SemiBold)
                Text(
                    String.format(
                        Locale.US,
                        "الإحداثيات: %.6f, %.6f (دقة ±%.1f م)",
                        visit.latitude,
                        visit.longitude,
                        visit.gpsAccuracyMeters
                    )
                )
                Text("رابط الخريطة: ${visit.googleMapsUrl}", style = MaterialTheme.typography.bodySmall)
                Text("الحالة المحلية: ${visit.syncStatus}")
                if (visit.notes.isNotBlank()) {
                    Text("الملاحظات: ${visit.notes}")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("إغلاق")
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordVisitDialog(
    uiState: SupervisorVisitsUiState,
    onDismiss: () -> Unit,
    onSelectAssignment: (String) -> Unit,
    onCaptureGpsClick: () -> Unit,
    onRequestPermissionFromRationale: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onNotesChange: (String) -> Unit,
    onExemptedChange: (Boolean) -> Unit,
    onSubmit: () -> Unit
) {
    var assignmentDropdownExpanded by remember { mutableStateOf(false) }
    val selectedAssignment: PlanAssignment? = uiState.eligibleAssignments.firstOrNull {
        it.assignmentId == uiState.selectedAssignmentId
    }
    val hasCapturedCoordinates = uiState.capturedLatitude != null &&
        uiState.capturedLongitude != null &&
        uiState.capturedAccuracyMeters != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.visit_record_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (uiState.eligibleAssignments.isEmpty()) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.visit_no_eligible_assignments),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                } else {
                    ExposedDropdownMenuBox(
                        expanded = assignmentDropdownExpanded,
                        onExpandedChange = { assignmentDropdownExpanded = !assignmentDropdownExpanded }
                    ) {
                        val selectedSchool: School? = selectedAssignment?.let { uiState.schoolsById[it.schoolId] }
                        val assignmentLabel = selectedAssignment?.let { asg ->
                            val name = selectedSchool?.name ?: asg.schoolId
                            "$name - ${asg.administrationId} (${asg.assignmentId})"
                        }.orEmpty()
                        OutlinedTextField(
                            value = assignmentLabel,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(stringResource(R.string.visit_select_assignment)) },
                            trailingIcon = {
                                ExposedDropdownMenuDefaults.TrailingIcon(expanded = assignmentDropdownExpanded)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                .testTag("visit_assignment_dropdown")
                        )
                        ExposedDropdownMenu(
                            expanded = assignmentDropdownExpanded,
                            onDismissRequest = { assignmentDropdownExpanded = false }
                        ) {
                            uiState.eligibleAssignments.forEach { asg ->
                                val schoolName = uiState.schoolsById[asg.schoolId]?.name ?: asg.schoolId
                                DropdownMenuItem(
                                    text = { Text("$schoolName - ${asg.administrationId} (${asg.assignmentId})") },
                                    onClick = {
                                        onSelectAssignment(asg.assignmentId)
                                        assignmentDropdownExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                // GPS Permission Rationale
                if (uiState.showPermissionRationale) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("gps_rationale_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.gps_permission_rationale_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.gps_permission_rationale_body),
                                style = MaterialTheme.typography.bodySmall
                            )
                            Button(
                                onClick = onRequestPermissionFromRationale,
                                modifier = Modifier.testTag("grant_location_permission_button")
                            ) {
                                Text(stringResource(R.string.gps_grant_permission))
                            }
                        }
                    }
                }

                // GPS Capture Button
                Button(
                    onClick = onCaptureGpsClick,
                    enabled = !uiState.isCapturingLocation && !uiState.isSubmitting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("capture_gps_button")
                ) {
                    if (uiState.isCapturingLocation) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.gps_capturing))
                    } else {
                        Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.gps_capture_button))
                    }
                }

                // Acquired Coordinates & Accuracy Display
                val capLat = uiState.capturedLatitude
                val capLng = uiState.capturedLongitude
                val capAcc = uiState.capturedAccuracyMeters
                if (capLat != null && capLng != null && capAcc != null) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("captured_coordinates_card")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "خط العرض: %.6f | خط الطول: %.6f | الدقة: ±%.1f م",
                                    capLat,
                                    capLng,
                                    capAcc
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }

                // Location Error + Settings action if permanently denied
                uiState.locationErrorMessage?.let { locError ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("location_error_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = locError,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            if (uiState.isPermissionPermanentlyDenied) {
                                OutlinedButton(
                                    onClick = onOpenAppSettings,
                                    modifier = Modifier.testTag("open_location_settings_button")
                                ) {
                                    Text(stringResource(R.string.gps_open_settings))
                                }
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = uiState.notesInput,
                    onValueChange = onNotesChange,
                    label = { Text(stringResource(R.string.visit_notes_label)) },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("visit_notes_input")
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { onExemptedChange(!uiState.isExempted) },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = uiState.isExempted,
                        onCheckedChange = onExemptedChange,
                        modifier = Modifier.testTag("visit_exempted_checkbox")
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.visit_exempted_label),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }

                uiState.formErrorMessage?.let { formErr ->
                    Text(
                        text = formErr,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("visit_form_error")
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSubmit,
                enabled = selectedAssignment != null && hasCapturedCoordinates && !uiState.isSubmitting,
                modifier = Modifier.testTag("submit_visit_button")
            ) {
                if (uiState.isSubmitting) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.visit_save_button))
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !uiState.isSubmitting,
                modifier = Modifier.testTag("cancel_visit_button")
            ) {
                Text("إلغاء")
            }
        }
    )
}
