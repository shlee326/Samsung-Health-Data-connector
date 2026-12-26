package com.shbridge.app.ui

import android.app.Activity
import android.app.Application
import android.util.Log
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.StepsRecord
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.samsung.android.sdk.health.data.error.HealthDataException
import com.samsung.android.sdk.health.data.error.ResolvablePlatformException
import com.shbridge.app.BridgeApplication
import com.shbridge.app.auto.SyncStatusStore
import com.shbridge.app.healthconnect.HealthConnectAvailability
import com.shbridge.app.healthconnect.HealthConnectWriter
import com.shbridge.app.model.*
import com.shbridge.app.samsung.SamsungHealthReader
import com.shbridge.app.sync.BridgeSyncManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

data class BridgeUiState(
    val samsungInstalled: Boolean = false,
    val samsungGrantedCount: Int = 0,
    val samsungRequiredCount: Int = 0,
    val samsungStatusNote: String = "확인 전",
    val samsungHcConflictCount: Int = 0,
    val hcAvailability: HealthConnectAvailability = HealthConnectAvailability.UNAVAILABLE,
    val hcSkinTempSupported: Boolean = false,
    val hcGrantedCount: Int = 0,
    val hcRequiredCount: Int = 0,
    val selectedCategories: Set<MetricCategory> = MetricCategory.visibleSet,
    val selectedRange: SyncRangePreset = SyncRangePreset.LAST_7_DAYS,
    val results: Map<MetricCategory, MetricSyncResult> = emptyMap(),
    val isSyncing: Boolean = false,
    val isAuditingSteps: Boolean = false,
    val logs: List<SyncLogEntry> = emptyList(),
    val lastCrashTrace: String? = null,
    val lastSuccessText: String = "아직 없음",
    val lastAutoText: String = "아직 실행 전"
)

class BridgeViewModel(application: Application) : AndroidViewModel(application) {

    private val samsungReader = SamsungHealthReader(application)
    private val hcWriter = HealthConnectWriter(application)
    private val syncManager = BridgeSyncManager(samsungReader, hcWriter)
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm:ss")
    private var refreshJob: Job? = null
    private var lastOpenSyncAttempt: Instant = Instant.EPOCH

    private val _uiState = MutableStateFlow(BridgeUiState())
    val uiState: StateFlow<BridgeUiState> = _uiState.asStateFlow()

    init {
        val lastCrash = BridgeApplication.getLastCrashTrace(application)
        if (lastCrash != null) {
            _uiState.update { it.copy(lastCrashTrace = lastCrash) }
        }
        refreshStatus()
    }

    fun dismissCrashTrace() {
        BridgeApplication.clearLastCrashTrace(getApplication())
        _uiState.update { it.copy(lastCrashTrace = null) }
    }

    fun refreshStatus() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val selected = _uiState.value.selectedCategories
            val samsungInstalled = samsungReader.isSamsungHealthInstalled()
            val hcAvail = hcWriter.getAvailability()

            val samsungRequired = samsungReader.permissionsFor(selected)
            var samsungGrantedCount = 0
            var samsungNote = if (!samsungInstalled) "삼성 헬스를 찾을 수 없음" else "설치됨"

            if (samsungInstalled && samsungRequired.isNotEmpty()) {
                val res = withContext(Dispatchers.IO) {
                    try {
                        Result.success(samsungReader.getGrantedPermissions(selected))
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        Result.failure(t)
                    }
                }
                res.onSuccess { granted ->
                    samsungGrantedCount = granted.size
                    samsungNote = if (granted.containsAll(samsungRequired)) {
                        "모두 허용됨 (${granted.size}/${samsungRequired.size})"
                    } else {
                        "허용됨 ${granted.size}/${samsungRequired.size}"
                    }
                }.onFailure { err ->
                    samsungNote = "권한 상태 읽기 실패: ${err.message ?: err::class.java.simpleName}"
                }
            }

            var hcSkinTempSupported = false
            var hcRequiredCount = 0
            var hcGrantedCount = 0
            var samsungHcConflictCount = 0
            if (hcAvail == HealthConnectAvailability.AVAILABLE) {
                hcSkinTempSupported = hcWriter.isSkinTemperatureSupported()
                val hcRequired = hcWriter.writePermissionsFor(selected)
                hcRequiredCount = hcRequired.size
                samsungHcConflictCount = samsungReader
                    .getSamsungHealthGrantedHcWritePermissions(
                        setOf(HealthPermission.getWritePermission(StepsRecord::class))
                    )
                    .size
                val hcGranted = withContext(Dispatchers.IO) {
                    try {
                        hcWriter.getGrantedPermissions()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        emptySet()
                    }
                }
                hcGrantedCount = hcRequired.count { it in hcGranted }
            }

            _uiState.update {
                it.copy(
                    samsungInstalled = samsungInstalled,
                    samsungGrantedCount = samsungGrantedCount,
                    samsungRequiredCount = samsungRequired.size,
                    samsungStatusNote = samsungNote,
                    samsungHcConflictCount = samsungHcConflictCount,
                    hcAvailability = hcAvail,
                    hcSkinTempSupported = hcSkinTempSupported,
                    hcGrantedCount = hcGrantedCount,
                    hcRequiredCount = hcRequiredCount,
                    lastSuccessText = SyncStatusStore.successText(getApplication()),
                    lastAutoText = SyncStatusStore.autoText(getApplication())
                )
            }
            syncOnOpenIfStale()
        }
    }

    /** Opening the app also syncs, in case the system held back the background job. */
    private fun syncOnOpenIfStale() {
        val state = _uiState.value
        val ready = !state.isSyncing && state.selectedCategories.isNotEmpty() &&
            state.samsungRequiredCount > 0 && state.samsungGrantedCount == state.samsungRequiredCount &&
            state.hcRequiredCount > 0 && state.hcGrantedCount == state.hcRequiredCount
        if (!ready) return
        val limit = Instant.now().minusSeconds(OPEN_SYNC_INTERVAL_SECONDS)
        val lastSuccess = SyncStatusStore.lastSuccess(getApplication())
        if (lastSuccess != null && lastSuccess.isAfter(limit)) return
        if (lastOpenSyncAttempt.isAfter(limit)) return
        lastOpenSyncAttempt = Instant.now()
        startManualSync()
    }

    fun requestSamsungPermissions(activity: Activity) {
        viewModelScope.launch {
            val selected = _uiState.value.selectedCategories
            if (selected.isEmpty()) {
                appendLog(LogLevel.WARN, "먼저 항목을 하나 이상 선택한 뒤 삼성 헬스 권한을 요청하세요.")
                return@launch
            }
            appendLog(LogLevel.INFO, "삼성 헬스에 ${selected.size}개 항목의 읽기 권한을 요청하는 중...")
            val result = withContext(Dispatchers.IO) {
                try {
                    Result.success(samsungReader.requestPermissions(activity, selected))
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }
            var launchedResolution = false
            result.onSuccess { granted ->
                appendLog(LogLevel.SUCCESS, "삼성 헬스 권한 결과: ${granted.size}개 허용됨.")
            }.onFailure { err ->
                if (err is ResolvablePlatformException && err.hasResolution) {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        appendLog(LogLevel.WARN, "삼성 헬스에서 처리가 필요합니다(code=${err.errorCode}). 해결 화면을 여는 중...")
                        runCatching {
                            err.resolve(activity)
                            launchedResolution = true
                        }.onFailure { resolveErr ->
                            appendLog(LogLevel.ERROR, "삼성 헬스 해결 화면을 열 수 없음: ${resolveErr.message ?: resolveErr::class.java.simpleName}")
                        }
                    } else {
                        appendLog(LogLevel.WARN, "화면이 다시 만들어졌습니다. '삼성 권한'을 다시 눌러 주세요.")
                    }
                } else {
                    val detail = if (err is HealthDataException) {
                        "code=${err.errorCode}, ${err.errorMessage ?: err.message}"
                    } else {
                        "${err::class.java.simpleName}: ${err.message}"
                    }
                    appendLog(
                        LogLevel.ERROR,
                        "삼성 헬스 권한 실패: $detail (Developer mode for Data Read가 켜져 있는지 확인하세요)"
                    )
                }
            }
            if (!launchedResolution) {
                refreshStatus()
            }
        }
    }

    fun getRequiredHealthConnectPermissions(): Set<String> {
        return hcWriter.writePermissionsFor(_uiState.value.selectedCategories)
    }

    fun onEmptyHealthConnectPermissionRequest() {
        if (_uiState.value.selectedCategories.isEmpty()) {
            appendLog(LogLevel.WARN, "먼저 항목을 하나 이상 선택한 뒤 Health Connect 쓰기 권한을 요청하세요.")
        } else {
            appendLog(LogLevel.WARN, "선택한 항목은 이 기기의 Health Connect 버전에서 요청할 수 있는 쓰기 권한이 없습니다(예: 피부 온도 미지원).")
        }
    }

    fun onHealthConnectPermissionsResult(granted: Set<String>) {
        val req = getRequiredHealthConnectPermissions()
        val matched = req.count { it in granted }
        appendLog(
            if (matched == req.size) LogLevel.SUCCESS else LogLevel.WARN,
            "Health Connect 권한 결과: 쓰기 권한 $matched/${req.size}개 허용됨."
        )
        refreshStatus()
    }

    fun requestOrRunTodayStepsAudit(onNeedPermission: (Set<String>) -> Unit) {
        val snapshot = _uiState.value
        if (snapshot.isSyncing || snapshot.isAuditingSteps) return
        if (!snapshot.samsungInstalled) {
            appendLog(LogLevel.ERROR, "[걸음 비교] 삼성 헬스가 설치되어 있지 않아 기준 걸음 수를 읽을 수 없습니다.")
            return
        }
        if (snapshot.hcAvailability != HealthConnectAvailability.AVAILABLE) {
            appendLog(LogLevel.ERROR, "[걸음 비교] Health Connect를 사용할 수 없거나 업데이트가 필요합니다.")
            return
        }
        val readStepsPerm = HealthPermission.getReadPermission(StepsRecord::class)
        viewModelScope.launch {
            val granted = withContext(Dispatchers.IO) {
                try {
                    hcWriter.getGrantedPermissions()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    appendLog(LogLevel.ERROR, "[걸음 비교] HC 권한 상태 읽기 실패: ${t.message ?: t::class.java.simpleName}")
                    return@withContext null
                }
            } ?: return@launch

            if (readStepsPerm !in granted) {
                appendLog(LogLevel.INFO, "오늘 걸음 비교를 위해 Health Connect 걸음 읽기 권한을 요청하는 중...")
                onNeedPermission(setOf(readStepsPerm))
            } else {
                runTodayStepsAuditInternal()
            }
        }
    }

    fun onAuditPermissionResult(granted: Set<String>) {
        val readStepsPerm = HealthPermission.getReadPermission(StepsRecord::class)
        if (readStepsPerm in granted) {
            viewModelScope.launch { runTodayStepsAuditInternal() }
        } else {
            appendLog(LogLevel.WARN, "[걸음 비교] Health Connect 걸음 읽기 권한이 없어 비교를 취소했습니다.")
        }
    }

    private suspend fun runTodayStepsAuditInternal() {
        _uiState.update { it.copy(isAuditingSteps = true) }
        try {
            val nowZoned = ZonedDateTime.now()
            val nowLocal = nowZoned.toLocalDateTime()
            val nowInstant = nowZoned.toInstant()
            val todayStartLocal = nowZoned.toLocalDate().atStartOfDay()
            val todayStartInstant = todayStartLocal.atZone(nowZoned.zone).toInstant()

            val (shBuckets, report) = withContext(Dispatchers.IO) {
                val buckets = samsungReader.readSteps(
                    start = todayStartLocal,
                    end = nowLocal,
                    rangeDays = 1L,
                    maxInstant = nowInstant
                )
                val hcReport = hcWriter.auditStepsInRange(todayStartInstant, nowInstant)
                buckets to hcReport
            }

            val shTotal = shBuckets.sumOf { it.count }
            appendLog(
                LogLevel.INFO,
                "[걸음 비교] 삼성 헬스 오늘 걸음 수: ${shTotal}보 (10분 구간 ${shBuckets.size}개)"
            )
            appendLog(
                if (report.aggregatedTotal == shTotal) LogLevel.SUCCESS else LogLevel.WARN,
                "[걸음 비교] Health Connect 합계 (COUNT_TOTAL): ${report.aggregatedTotal}보"
            )
            val ownPkg = getApplication<Application>().packageName
            fun formatOriginLabel(pkg: String): String = when {
                pkg == ownPkg -> "이 앱 ($pkg)"
                pkg == SamsungHealthReader.SAMSUNG_HEALTH_PACKAGE -> "삼성 헬스 ($pkg)"
                pkg.startsWith("com.android.healthconnect.phone") -> "휴대폰 자체 걸음 측정 ($pkg)"
                pkg == "nl.appyhapps.healthsync" -> "Health Sync 잔여 기록 ($pkg)"
                else -> pkg
            }

            val detail = if (report.byOrigin.isEmpty()) {
                "기록 없음"
            } else {
                report.byOrigin.entries.joinToString("; ") { (pkg, pair) ->
                    "${formatOriginLabel(pkg)} = ${pair.second}보 (${pair.first}건)"
                }
            }
            appendLog(LogLevel.INFO, "[걸음 비교] HC 오늘 출처별 내역: $detail")

            val extraOrigins = report.byOrigin.keys.filter { it != ownPkg }
            if (extraOrigins.isNotEmpty()) {
                appendLog(
                    LogLevel.WARN,
                    "[걸음 비교] 다른 출처의 기록이 남아 있음: ${extraOrigins.joinToString(", ") { formatOriginLabel(it) }}. 합계가 삼성 헬스와 다르면 Health Connect 설정에서 우선순위를 바꾸거나 해당 출처의 이전 데이터를 삭제하세요."
                )
            }
            if (extraOrigins.any { it.startsWith("com.android.healthconnect.phone") }) {
                appendLog(
                    LogLevel.WARN,
                    "[걸음 비교] 안내: Android 17 Health Connect는 휴대폰 자체 걸음 측정이 기본으로 켜져 있습니다(휴대폰 걸음만 포함하며, 이 앱이 넣는 휴대폰+워치 합산 걸음과 겹칩니다). 위의 'HC 설정'에서 '활동 → 걸음 수 → 데이터 소스 및 우선순위'로 들어가 'SH → Health Connect'를 1순위로 옮기세요(또는 휴대폰 자체 측정을 끄고 이전 기록을 삭제하세요)."
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val detail = if (t is HealthDataException) {
                "SamsungSDK(code=${t.errorCode}): ${t.errorMessage ?: t.message}"
            } else {
                "${t::class.java.simpleName}: ${t.message ?: "unknown"}"
            }
            appendLog(LogLevel.ERROR, "[걸음 비교] 실행 실패: $detail")
        } finally {
            _uiState.update { it.copy(isAuditingSteps = false) }
        }
    }

    fun toggleCategory(category: MetricCategory) {
        _uiState.update { state ->
            val updated = state.selectedCategories.toMutableSet()
            if (category in updated) updated.remove(category) else updated.add(category)
            state.copy(selectedCategories = updated)
        }
        refreshStatus()
    }

    fun selectRange(preset: SyncRangePreset) {
        _uiState.update { it.copy(selectedRange = preset) }
    }

    fun clearLogs() {
        _uiState.update { it.copy(logs = emptyList()) }
    }

    fun startManualSync() {
        val snapshot = _uiState.value
        if (snapshot.isSyncing) return
        if (snapshot.selectedCategories.isEmpty()) {
            appendLog(LogLevel.WARN, "동기화할 항목을 하나 이상 선택하세요.")
            return
        }
        if (!snapshot.samsungInstalled) {
            appendLog(LogLevel.ERROR, "삼성 헬스가 설치되어 있지 않아 데이터를 읽을 수 없습니다.")
            return
        }
        if (snapshot.hcAvailability != HealthConnectAvailability.AVAILABLE) {
            appendLog(LogLevel.ERROR, "Health Connect를 사용할 수 없거나 업데이트가 필요해 데이터를 쓸 수 없습니다.")
            return
        }
        if (snapshot.samsungHcConflictCount > 0) {
            appendLog(
                LogLevel.WARN,
                "삼성 헬스의 걸음 수 쓰기 권한이 켜져 있어 걸음이 중복될 수 있습니다. HC 설정에서 삼성 헬스의 걸음 수 쓰기만 끄세요."
            )
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSyncing = true,
                    results = snapshot.selectedCategories.associateWith { cat ->
                        MetricSyncResult(cat, MetricSyncStatus.IDLE)
                    }
                )
            }

            val startedAt = Instant.now()
            try {
                syncManager.syncSelected(
                    selectedCategories = snapshot.selectedCategories,
                    rangeDays = snapshot.selectedRange.days,
                    onMetricUpdate = { metricResult ->
                        _uiState.update { state ->
                            state.copy(results = state.results + (metricResult.category to metricResult))
                        }
                    },
                    onLog = { level, msg ->
                        appendLog(level, msg)
                    }
                )
                val allSucceeded = MetricCategory.visibleSet.all {
                    _uiState.value.results[it]?.status == MetricSyncStatus.SUCCESS
                }
                if (allSucceeded) SyncStatusStore.markSuccess(getApplication(), startedAt)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val detail = if (t is HealthDataException) {
                    "SamsungSDK(code=${t.errorCode}): ${t.errorMessage ?: t.message}"
                } else {
                    "${t::class.java.simpleName}: ${t.message}"
                }
                appendLog(LogLevel.ERROR, "동기화가 비정상 중단됨: $detail")
            } finally {
                _uiState.update { it.copy(isSyncing = false) }
                refreshStatus()
            }
        }
    }

    private fun appendLog(level: LogLevel, message: String) {
        runCatching {
            when (level) {
                LogLevel.INFO -> Log.i("SHBridge", message)
                LogLevel.SUCCESS -> Log.i("SHBridge", "[OK] $message")
                LogLevel.WARN -> Log.w("SHBridge", message)
                LogLevel.ERROR -> Log.e("SHBridge", message)
            }
        }
        val entry = SyncLogEntry(
            timestampText = LocalTime.now().format(timeFmt),
            level = level,
            message = message
        )
        _uiState.update { state ->
            state.copy(logs = (state.logs + entry).takeLast(300))
        }
    }

    private companion object {
        const val OPEN_SYNC_INTERVAL_SECONDS = 600L
    }
}
