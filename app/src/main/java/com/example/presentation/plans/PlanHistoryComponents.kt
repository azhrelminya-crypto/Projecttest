package com.example.presentation.plans

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.PlanHistory
import com.example.presentation.common.CollapsibleSearchFilterPanel
import com.example.security.PlanDateUtils

@Composable
fun PlanHistoryView(
    uiState: PlanHistoryUiState,
    onBackClick: () -> Unit,
    onRefresh: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onClearError: () -> Unit
) {
    BackHandler(onBack = onBackClick)

    val filteredHistory = remember(uiState.historyEntries, uiState.searchQuery) {
        if (uiState.searchQuery.isBlank()) {
            uiState.historyEntries
        } else {
            uiState.historyEntries.filter { h ->
                h.action.contains(uiState.searchQuery, ignoreCase = true) ||
                    h.performedBy.contains(uiState.searchQuery, ignoreCase = true) ||
                    h.details.contains(uiState.searchQuery, ignoreCase = true) ||
                    h.historyId.contains(uiState.searchQuery, ignoreCase = true)
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBackClick,
                modifier = Modifier.testTag("history_back_btn")
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "العودة إلى الخطط")
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "سجل تغييرات الخطة (${uiState.planId})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "الإدارة: ${uiState.planAdministrationId} | سجل تدقيق غير قابل للتعديل",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!uiState.isAccessDenied) {
                IconButton(onClick = onRefresh, modifier = Modifier.testTag("history_refresh_btn")) {
                    Icon(Icons.Default.Refresh, contentDescription = "تحديث سجل التغييرات")
                }
            }
        }

        if (uiState.isAccessDenied) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("history_access_denied_card")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = uiState.errorMessage ?: "ليس لديك صلاحية للاطلاع على سجل تغييرات الخطط.",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            return
        }

        var isFilterPanelExpanded by rememberSaveable { mutableStateOf(false) }
        val activeFilterCount = if (uiState.searchQuery.isNotBlank()) 1 else 0

        CollapsibleSearchFilterPanel(
            expanded = isFilterPanelExpanded,
            onExpandedChange = { isFilterPanelExpanded = it },
            activeFilterCount = activeFilterCount,
            testTagPrefix = "history_filter"
        ) {
            // Search Bar
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchQueryChange,
                label = { Text("بحث في سجل التغييرات (بالإجراء أو المنفذ أو التفاصيل)") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("history_search_input"),
                singleLine = true
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (uiState.isRefreshing) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Spacer(modifier = Modifier.height(8.dp))
        }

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
                        text = uiState.errorMessage ?: "تعذر الاتصال بالخادم؛ يتم عرض السجلات المحفوظة محليًا (غير محدثة من الخادم).",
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
        }

        if (uiState.errorMessage != null && !uiState.isOfflineCached) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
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
                    IconButton(onClick = onClearError) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (filteredHistory.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (uiState.historyEntries.isEmpty()) "لا توجد حركات مسجلة لهذه الخطة حتى الآن." else "لا توجد سجلات تطابق البحث.",
                    style = MaterialTheme.typography.bodyMedium,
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
                items(filteredHistory, key = { it.historyId }) { history ->
                    PlanHistoryCard(history = history)
                }
            }
        }
    }
}

@Composable
fun PlanHistoryCard(
    history: PlanHistory
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("history_card_${history.historyId}"),
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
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
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = getActionBadgeColor(history.action)
                ) {
                    Text(
                        text = formatActionArabic(history.action),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }

                Text(
                    text = if (history.createdAt > 0L) PlanDateUtils.formatDateTimeSecondsArabicDisplay(history.createdAt) else "-",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "المنفذ: ${history.performedBy}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )

            if (history.details.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = history.details,
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "معرّف السجل: ${history.historyId}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

fun formatActionArabic(action: String): String = when (action) {
    "PLAN_CREATED" -> "إنشاء الخطة"
    "PLAN_STATUS_CHANGED" -> "تغيير حالة الخطة"
    "PLAN_UPDATED" -> "تعديل الخطة"
    "ASSIGNMENT_CREATED" -> "إضافة تكليف"
    "ASSIGNMENT_UPDATED" -> "تعديل تكليف"
    else -> action
}

fun getActionBadgeColor(action: String): Color = when (action) {
    "PLAN_CREATED" -> Color(0xFF2E7D32)
    "PLAN_STATUS_CHANGED" -> Color(0xFFE65100)
    "PLAN_UPDATED" -> Color(0xFF1565C0)
    "ASSIGNMENT_CREATED" -> Color(0xFF00897B)
    "ASSIGNMENT_UPDATED" -> Color(0xFF8E24AA)
    else -> Color(0xFF546E7A)
}
