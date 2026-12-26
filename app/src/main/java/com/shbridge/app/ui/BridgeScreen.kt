package com.shbridge.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shbridge.app.healthconnect.HealthConnectAvailability
import com.shbridge.app.model.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BridgeScreen(
    state: BridgeUiState,
    onRefreshStatus: () -> Unit,
    onRequestSamsungPermissions: () -> Unit,
    onRequestHcPermissions: () -> Unit,
    onOpenHcSettings: () -> Unit,
    onAuditTodaySteps: () -> Unit,
    onToggleCategory: (MetricCategory) -> Unit,
    onSelectPreset: (Set<MetricCategory>) -> Unit,
    onSelectRange: (SyncRangePreset) -> Unit,
    onStartSync: () -> Unit,
    onClearLogs: () -> Unit,
    onDismissCrashTrace: () -> Unit
) {
    val clipboard = LocalClipboardManager.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Samsung Health → Health Connect",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "개인용 로컬 동기화 · Muse에서 바로 읽기",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onRefreshStatus, enabled = !state.isSyncing) {
                        Icon(Icons.Default.Refresh, contentDescription = "상태 새로고침")
                    }
                }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp, shadowElevation = 6.dp) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Button(
                        onClick = onStartSync,
                        enabled = !state.isSyncing && state.selectedCategories.isNotEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        if (state.isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(10.dp))
                            Text("동기화 중입니다. 앱을 켜 두세요...")
                        } else {
                            Icon(BridgeIcons.Sync, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "지금 동기화: ${state.selectedCategories.size}개 항목 (${state.selectedRange.label})",
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 0. Last Crash Trace Diagnostic Card (if any)
            if (state.lastCrashTrace != null) {
                item {
                    CrashTraceCard(
                        trace = state.lastCrashTrace,
                        onCopy = { clipboard.setText(AnnotatedString(state.lastCrashTrace)) },
                        onDismiss = onDismissCrashTrace
                    )
                }
            }

            // 1. Connection & Permissions Card
            item {
                PermissionsStatusCard(
                    state = state,
                    onRequestSamsungPermissions = onRequestSamsungPermissions,
                    onRequestHcPermissions = onRequestHcPermissions,
                    onOpenHcSettings = onOpenHcSettings,
                    onAuditTodaySteps = onAuditTodaySteps
                )
            }

            // 2. Time Range Selector Card
            item {
                TimeRangeCard(
                    selected = state.selectedRange,
                    enabled = !state.isSyncing,
                    onSelect = onSelectRange
                )
            }

            // 3. Metric Selection Header + Preset Buttons
            item {
                MetricPresetHeader(
                    selectedCount = state.selectedCategories.size,
                    totalCount = MetricCategory.entries.size,
                    enabled = !state.isSyncing,
                    onSelectAll = { onSelectPreset(MetricCategory.allSet) },
                    onSelectGapFill = { onSelectPreset(MetricCategory.gapFillSet) },
                    onClearAll = { onSelectPreset(emptySet()) }
                )
            }

            // 4. Metric Category Checklist
            items(MetricCategory.entries, key = { it.name }) { category ->
                MetricRowCard(
                    category = category,
                    checked = category in state.selectedCategories,
                    result = state.results[category],
                    enabled = !state.isSyncing,
                    onToggle = { onToggleCategory(category) }
                )
            }

            // 5. Notes & Caveats Card
            item {
                UsageTipsCard()
            }

            // 6. Sync Logs Card
            item {
                SyncLogsCard(
                    logs = state.logs,
                    onCopy = {
                        val text = state.logs.joinToString("\n") {
                            "[${it.timestampText}][${it.level}] ${it.message}"
                        }
                        clipboard.setText(AnnotatedString(text))
                    },
                    onClear = onClearLogs
                )
            }

            item { Spacer(Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun CrashTraceCard(
    trace: String,
    onCopy: () -> Unit,
    onDismiss: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "지난번 앱 종료 오류 기록이 있음 (오른쪽을 눌러 복사)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                Row {
                    IconButton(onClick = onCopy) {
                        Icon(
                            BridgeIcons.ContentCopy,
                            contentDescription = "오류 기록 복사",
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            BridgeIcons.DeleteSweep,
                            contentDescription = "지우기",
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
            Text(
                text = trace.lines().take(12).joinToString("\n"),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                ),
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}

@Composable
private fun PermissionsStatusCard(
    state: BridgeUiState,
    onRequestSamsungPermissions: () -> Unit,
    onRequestHcPermissions: () -> Unit,
    onOpenHcSettings: () -> Unit,
    onAuditTodaySteps: () -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "1. 연결 및 권한 상태",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )

            // Samsung Health status
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("삼성 헬스 (읽기)", fontWeight = FontWeight.Medium)
                    Text(
                        text = state.samsungStatusNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.samsungInstalled && state.samsungGrantedCount >= state.samsungRequiredCount && state.samsungRequiredCount > 0) {
                            Color(0xFF15803D)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(
                    onClick = onRequestSamsungPermissions,
                    enabled = state.samsungInstalled && !state.isSyncing
                ) {
                    Text("삼성 권한")
                }
            }

            HorizontalDivider()

            // Health Connect status
            val hcStatusText = when (state.hcAvailability) {
                HealthConnectAvailability.AVAILABLE -> {
                    val skinNote = if (state.hcSkinTempSupported) "피부 온도 지원" else "피부 온도 미지원"
                    "쓰기 ${state.hcGrantedCount}/${state.hcRequiredCount}개 허용됨 · $skinNote"
                }
                HealthConnectAvailability.UPDATE_REQUIRED -> "Health Connect 업데이트 필요"
                HealthConnectAvailability.UNAVAILABLE -> "이 기기는 Health Connect를 지원하지 않음"
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text("Health Connect (쓰기)", fontWeight = FontWeight.Medium)
                    Text(
                        text = hcStatusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.hcAvailability == HealthConnectAvailability.AVAILABLE &&
                            state.hcGrantedCount >= state.hcRequiredCount &&
                            state.hcRequiredCount > 0
                        ) {
                            Color(0xFF15803D)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onRequestHcPermissions,
                        enabled = state.hcAvailability == HealthConnectAvailability.AVAILABLE && !state.isSyncing,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("HC 권한", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onAuditTodaySteps,
                        enabled = state.hcAvailability == HealthConnectAvailability.AVAILABLE &&
                            !state.isSyncing &&
                            !state.isAuditingSteps,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (state.isAuditingSteps) "비교 중..." else "걸음 비교", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onOpenHcSettings,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("HC 설정", maxLines = 1)
                    }
                }
            }

            if (state.samsungHcConflictCount > 0) {
                Surface(
                    color = Color(0xFFFEF3C7),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "⚠️ 삼성 헬스의 HC 쓰기 권한 ${state.samsungHcConflictCount}개가 겹쳐서 켜져 있습니다. HC와 Muse에서 걸음 수나 칼로리가 부풀 수 있습니다. 'HC 설정'에서 삼성 헬스의 겹치는 쓰기 권한을 끄고 이전 기록을 정리하세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF92400E),
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun TimeRangeCard(
    selected: SyncRangePreset,
    enabled: Boolean,
    onSelect: (SyncRangePreset) -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "2. 동기화 기간 선택",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SyncRangePreset.entries.forEach { preset ->
                    FilterChip(
                        selected = preset == selected,
                        onClick = { if (enabled) onSelect(preset) },
                        enabled = enabled,
                        label = { Text(preset.label) }
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricPresetHeader(
    selectedCount: Int,
    totalCount: Int,
    enabled: Boolean,
    onSelectAll: () -> Unit,
    onSelectGapFill: () -> Unit,
    onClearAll: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "3. 동기화할 항목 선택 ($selectedCount/$totalCount)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AssistChip(
                onClick = onSelectAll,
                enabled = enabled,
                label = { Text("전체 선택") }
            )
            AssistChip(
                onClick = onSelectGapFill,
                enabled = enabled,
                label = { Text("누락 항목만") }
            )
            AssistChip(
                onClick = onClearAll,
                enabled = enabled,
                label = { Text("모두 해제") }
            )
        }
    }
}

@Composable
private fun MetricRowCard(
    category: MetricCategory,
    checked: Boolean,
    result: MetricSyncResult?,
    enabled: Boolean,
    onToggle: () -> Unit
) {
    OutlinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onToggle),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = { if (enabled) onToggle() },
                enabled = enabled
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = category.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (category.nativeSyncOftenMissing) {
                        Spacer(Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(MaterialTheme.colorScheme.secondaryContainer)
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = "자주 누락",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }
                Text(
                    text = category.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (result != null && result.message.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    val statusColor = when (result.status) {
                        MetricSyncStatus.SUCCESS -> Color(0xFF15803D)
                        MetricSyncStatus.ERROR -> MaterialTheme.colorScheme.error
                        MetricSyncStatus.SKIPPED -> Color(0xFFB45309)
                        MetricSyncStatus.SYNCING -> MaterialTheme.colorScheme.primary
                        MetricSyncStatus.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Text(
                        text = result.message,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (result != null) {
                Spacer(Modifier.width(8.dp))
                when (result.status) {
                    MetricSyncStatus.SYNCING -> CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                    MetricSyncStatus.SUCCESS -> Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = "성공",
                        tint = Color(0xFF15803D),
                        modifier = Modifier.size(20.dp)
                    )
                    MetricSyncStatus.SKIPPED -> Icon(
                        Icons.Default.Warning,
                        contentDescription = "건너뜀",
                        tint = Color(0xFFB45309),
                        modifier = Modifier.size(20.dp)
                    )
                    MetricSyncStatus.ERROR -> Icon(
                        BridgeIcons.Error,
                        contentDescription = "오류",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                    MetricSyncStatus.IDLE -> Unit
                }
            }
        }
    }
}

@Composable
private fun UsageTipsCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
        )
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                Icons.Default.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "중복 방지 및 항목 안내",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "• 중복 방지: 이 앱이 쓰는 모든 기록에는 고정 ID(clientRecordId)가 있어 여러 번 동기화해도 중복되지 않습니다.\n" +
                        "• 삼성 헬스와 중복 방지: '전체 선택'을 쓰면 Health Connect 설정에서 삼성 헬스의 쓰기 권한을 끄세요. 삼성 헬스 자체 동기화를 유지하려면 '누락 항목만'을 쓰세요.\n" +
                        "• 삼성이 제공하지 않는 항목: HRV와 호흡수는 Samsung Health Data SDK에서 제공되지 않습니다. 안정 시 심박수는 수면 중 심박 하위 10% 지점으로 추정합니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SyncLogsCard(
    logs: List<SyncLogEntry>,
    onCopy: () -> Unit,
    onClear: () -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "동기화 로그 (${logs.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Row {
                    IconButton(onClick = onCopy, enabled = logs.isNotEmpty()) {
                        Icon(BridgeIcons.ContentCopy, contentDescription = "로그 복사")
                    }
                    IconButton(onClick = onClear, enabled = logs.isNotEmpty()) {
                        Icon(BridgeIcons.DeleteSweep, contentDescription = "로그 지우기")
                    }
                }
            }
            if (logs.isEmpty()) {
                Text(
                    text = "동기화 기록이 없습니다. 두 권한을 모두 허용한 뒤 아래 버튼을 눌러 동기화하세요.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    logs.asReversed().take(50).forEach { entry ->
                        val color = when (entry.level) {
                            LogLevel.SUCCESS -> Color(0xFF15803D)
                            LogLevel.WARN -> Color(0xFFB45309)
                            LogLevel.ERROR -> MaterialTheme.colorScheme.error
                            LogLevel.INFO -> MaterialTheme.colorScheme.onSurface
                        }
                        Text(
                            text = "[${entry.timestampText}] ${entry.message}",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp
                            ),
                            color = color
                        )
                    }
                }
            }
        }
    }
}
