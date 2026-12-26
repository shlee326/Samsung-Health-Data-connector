package com.shbridge.app.sync

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import com.samsung.android.sdk.health.data.error.HealthDataException
import com.shbridge.app.healthconnect.HealthConnectMapper
import com.shbridge.app.healthconnect.HealthConnectWriter
import com.shbridge.app.model.*
import com.shbridge.app.samsung.SamsungHealthReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.roundToLong

/**
 * Coordinates end-to-end manual sync from Samsung Health Data SDK to Android Health Connect.
 * Isolates errors per metric category so a single missing permission or unsupported type
 * never blocks the remaining metrics.
 */
class BridgeSyncManager(
    private val samsungReader: SamsungHealthReader,
    private val hcWriter: HealthConnectWriter
) {

    suspend fun syncSelected(
        selectedCategories: Set<MetricCategory>,
        rangeDays: Long,
        onMetricUpdate: (MetricSyncResult) -> Unit,
        onLog: (LogLevel, String) -> Unit
    ) = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            syncLocked(selectedCategories, rangeDays, onMetricUpdate, onLog)
        }
    }

    private suspend fun syncLocked(
        selectedCategories: Set<MetricCategory>,
        rangeDays: Long,
        onMetricUpdate: (MetricSyncResult) -> Unit,
        onLog: (LogLevel, String) -> Unit
    ) {
        // Atomic wall-clock & UTC snapshot prevents midnight rollover mismatches.
        val nowZoned = ZonedDateTime.now()
        val nowLocal = nowZoned.toLocalDateTime()
        val todayLocal = nowZoned.toLocalDate()
        val nowInstant = nowZoned.toInstant()
        val syncVersion = nowInstant.toEpochMilli().coerceAtLeast(2L)
        val start = if (rangeDays <= 1L) {
            todayLocal.atStartOfDay()
        } else {
            todayLocal.minusDays(rangeDays - 1L).atStartOfDay()
        }
        val startInstant = start.atZone(nowZoned.zone).toInstant()

        onLog(LogLevel.INFO, "동기화 시작: 기간 $start → $nowLocal, 선택 항목 ${selectedCategories.size}개")

        val grantedHc = try {
            hcWriter.getGrantedPermissions()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            onLog(LogLevel.ERROR, "Health Connect 권한 상태를 가져올 수 없음: ${t.message ?: t::class.java.simpleName}")
            emptySet()
        }

        // Shared intermediate caches to avoid reading Sleep or Heart Rate twice
        var cachedSleepSessions: List<BridgeSleepSession>? = null
        var cachedHeartRates: List<BridgeHeartRateRecord>? = null
        var cachedHeartRateStart: LocalDateTime? = null

        // Track whether ACTIVITY_SUMMARY already synced daily calories/distance to prevent double-counting in EXERCISE
        var activitySummarySyncedCal = false
        var activitySummarySyncedDist = false

        suspend fun loadSleepOnce(): List<BridgeSleepSession> {
            cachedSleepSessions?.let { return it }
            // Look back 14 hours before start so overnight sleep starting yesterday evening is included on "今天".
            return samsungReader.readSleep(start.minusHours(14L), nowLocal)
                .filter { !it.endTime.isBefore(startInstant) }
                .also { cachedSleepSessions = it }
        }

        suspend fun loadHeartRateOnce(forSleeps: List<BridgeSleepSession>? = null): List<BridgeHeartRateRecord> {
            val earliestSleepLocal = forSleeps?.minOfOrNull {
                LocalDateTime.ofInstant(it.startTime, nowZoned.zone)
            }
            val neededStart = if (earliestSleepLocal != null && earliestSleepLocal.isBefore(start)) {
                earliestSleepLocal
            } else {
                start
            }
            val existing = cachedHeartRates
            val existingStart = cachedHeartRateStart
            if (existing != null && existingStart != null && !neededStart.isBefore(existingStart)) {
                return existing
            }
            return samsungReader.readHeartRate(neededStart, nowLocal).also {
                cachedHeartRates = it
                cachedHeartRateStart = neededStart
            }
        }

        suspend fun tryLoadSleepUids(label: String): Set<String> {
            return try {
                loadSleepOnce().map { it.parentUid }.toSet()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                onLog(LogLevel.WARN, "[$label] 연계된 수면 기록을 읽지 못해 개별 기록만 동기화함: ${formatError(t)}")
                emptySet()
            }
        }

        // Process in deterministic display order, ensuring ACTIVITY_SUMMARY, SLEEP & HEART_RATE run before dependents
        val ordered = MetricCategory.entries.filter { it in selectedCategories }

        for (category in ordered) {
            onMetricUpdate(
                MetricSyncResult(
                    category = category,
                    status = MetricSyncStatus.SYNCING,
                    message = "동기화 중..."
                )
            )

            try {
                val result = syncSingleCategory(
                    category = category,
                    start = start,
                    end = nowLocal,
                    rangeDays = rangeDays,
                    startInstant = startInstant,
                    nowInstant = nowInstant,
                    syncVersion = syncVersion,
                    zone = nowZoned.zone,
                    grantedHc = grantedHc,
                    activitySummarySyncedCal = activitySummarySyncedCal,
                    activitySummarySyncedDist = activitySummarySyncedDist,
                    onActivitySummaryCoverage = { coversCal, coversDist ->
                        activitySummarySyncedCal = coversCal
                        activitySummarySyncedDist = coversDist
                    },
                    loadSleepOnce = ::loadSleepOnce,
                    loadHeartRateOnce = ::loadHeartRateOnce,
                    tryLoadSleepUids = ::tryLoadSleepUids,
                    onLog = onLog
                )
                onMetricUpdate(result)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val msg = formatError(t)
                onLog(LogLevel.ERROR, "[${category.title}] 실패: $msg")
                onMetricUpdate(
                    MetricSyncResult(
                        category = category,
                        status = MetricSyncStatus.ERROR,
                        message = msg
                    )
                )
            }
        }

        onLog(LogLevel.SUCCESS, "동기화를 마쳤습니다.")
    }

    private suspend fun syncSingleCategory(
        category: MetricCategory,
        start: LocalDateTime,
        end: LocalDateTime,
        rangeDays: Long,
        startInstant: Instant,
        nowInstant: Instant,
        syncVersion: Long,
        zone: ZoneId,
        grantedHc: Set<String>,
        activitySummarySyncedCal: Boolean,
        activitySummarySyncedDist: Boolean,
        onActivitySummaryCoverage: (Boolean, Boolean) -> Unit,
        loadSleepOnce: suspend () -> List<BridgeSleepSession>,
        loadHeartRateOnce: suspend (List<BridgeSleepSession>?) -> List<BridgeHeartRateRecord>,
        tryLoadSleepUids: suspend (String) -> Set<String>,
        onLog: (LogLevel, String) -> Unit
    ): MetricSyncResult {
        fun hasHcPerm(recordClass: kotlin.reflect.KClass<out Record>): Boolean {
            return HealthPermission.getWritePermission(recordClass) in grantedHc
        }

        val warnLog: (String) -> Unit = { onLog(LogLevel.WARN, it) }

        when (category) {
            MetricCategory.STEPS -> {
                if (!hasHcPerm(StepsRecord::class)) {
                    return skipped(category, "Health Connect 걸음 수 쓰기 권한 없음")
                }
                val raw = samsungReader.readSteps(
                    start = start,
                    end = end,
                    rangeDays = rangeDays,
                    maxInstant = nowInstant
                )
                if (raw.isEmpty()) {
                    // Never clear existing records on an empty read.
                    onLog(LogLevel.WARN, "[걸음 수] 읽은 걸음이 없어 기존 기록을 그대로 둠")
                    return success(category, 0, 0)
                }
                val mapped = HealthConnectMapper.mapSteps(
                    items = raw,
                    now = nowInstant,
                    clientRecordVersion = syncVersion,
                    onWarning = warnLog
                )
                hcWriter.deleteOwnRecordsInRange(
                    recordClass = StepsRecord::class,
                    startInstant = startInstant,
                    endInstant = nowInstant,
                    onWarning = warnLog
                )
                val written = hcWriter.insertRecordsChunked(mapped, warnLog)
                val totalSteps = raw.sumOf { it.count }
                val histMin = SamsungHealthReader.stepGroupMinutesForRange(rangeDays)
                val bucketDesc = if (histMin == 10) {
                    "10분 구간 ${raw.size}개"
                } else {
                    "최근 7일 10분 단위 + 이전 ${histMin}분 단위, 총 ${raw.size}건"
                }
                onLog(LogLevel.SUCCESS, "[걸음 수] ${totalSteps}보 읽음 ($bucketDesc), ${written}건 씀")
                return success(category, raw.size, written)
            }

            MetricCategory.ACTIVITY_SUMMARY -> {
                val canActiveCal = hasHcPerm(ActiveCaloriesBurnedRecord::class)
                val canTotalCal = hasHcPerm(TotalCaloriesBurnedRecord::class)
                val canDist = hasHcPerm(DistanceRecord::class)
                if (!canActiveCal && !canTotalCal && !canDist) {
                    return skipped(category, "활동 칼로리/총 칼로리/거리 쓰기 권한 없음")
                }
                val raw = samsungReader.readDailyActivitySummary(start, end, maxInstant = nowInstant)
                val mapped = HealthConnectMapper.mapActivitySummary(
                    items = raw,
                    now = nowInstant,
                    clientRecordVersion = syncVersion,
                    onWarning = warnLog
                ).filter { rec ->
                    (rec is ActiveCaloriesBurnedRecord && canActiveCal) ||
                        (rec is TotalCaloriesBurnedRecord && canTotalCal) ||
                        (rec is DistanceRecord && canDist)
                }
                if (canActiveCal) {
                    hcWriter.deleteOwnRecordsInRange(
                        recordClass = ActiveCaloriesBurnedRecord::class,
                        startInstant = startInstant,
                        endInstant = nowInstant,
                        onWarning = warnLog
                    )
                }
                if (canTotalCal) {
                    hcWriter.deleteOwnRecordsInRange(
                        recordClass = TotalCaloriesBurnedRecord::class,
                        startInstant = startInstant,
                        endInstant = nowInstant,
                        onWarning = warnLog
                    )
                }
                if (canDist) {
                    hcWriter.deleteOwnRecordsInRange(
                        recordClass = DistanceRecord::class,
                        startInstant = startInstant,
                        endInstant = nowInstant,
                        onWarning = warnLog
                    )
                }
                val written = hcWriter.insertRecordsChunked(mapped, warnLog)
                val hasCal = raw.any { (it.activeCaloriesKcal ?: 0.0) > 0.0 || (it.totalCaloriesKcal ?: 0.0) > 0.0 }
                val hasDist = raw.any { (it.distanceMeters ?: 0.0) > 0.0 }
                onActivitySummaryCoverage(
                    (canActiveCal || canTotalCal) && hasCal && written > 0,
                    canDist && hasDist && written > 0
                )
                onLog(LogLevel.SUCCESS, "[활동 요약] ${raw.size}일 읽음, ${written}건 씀")
                return success(category, raw.size, written)
            }

            MetricCategory.HEART_RATE -> {
                if (!hasHcPerm(HeartRateRecord::class)) {
                    return skipped(category, "Health Connect 심박수 쓰기 권한 없음")
                }
                val raw = loadHeartRateOnce(null).filter { !it.endTime.isBefore(startInstant) }
                val mapped = HealthConnectMapper.mapHeartRate(
                    items = raw,
                    now = nowInstant,
                    clientRecordVersion = syncVersion,
                    onWarning = warnLog
                )
                val totalSamples = raw.sumOf { it.samples.size }
                val written = hcWriter.insertRecordsChunked(mapped, warnLog)
                onLog(LogLevel.SUCCESS, "[심박수] ${raw.size}구간 읽음 (측정값 ${totalSamples}개), ${written}건 씀")
                return success(category, totalSamples, written)
            }

            MetricCategory.ESTIMATED_RHR -> {
                if (!hasHcPerm(RestingHeartRateRecord::class)) {
                    return skipped(category, "Health Connect 안정 시 심박수 쓰기 권한 없음")
                }
                val sleeps = try {
                    loadSleepOnce()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    onLog(LogLevel.WARN, "[안정 시 심박수 추정] 수면 기록을 읽지 못해 00:00–06:00 심박으로 추정함: ${formatError(t)}")
                    emptyList()
                }
                val hrs = loadHeartRateOnce(sleeps)
                val estimated = estimateDailyRestingHeartRate(sleeps, hrs, zone = zone, nowInstant = nowInstant)
                val mapped = HealthConnectMapper.mapRestingHeartRate(
                    items = estimated,
                    now = nowInstant,
                    clientRecordVersion = syncVersion,
                    onWarning = warnLog
                )
                val written = hcWriter.insertRecordsChunked(mapped, warnLog)
                onLog(LogLevel.SUCCESS, "[안정 시 심박수 추정] ${estimated.size}일 추정, ${written}건 씀")
                return success(category, estimated.size, written)
            }

            MetricCategory.SLEEP -> {
                if (!hasHcPerm(SleepSessionRecord::class)) {
                    return skipped(category, "Health Connect 수면 쓰기 권한 없음")
                }
                val raw = loadSleepOnce()
                val mapped = HealthConnectMapper.mapSleep(
                    items = raw,
                    now = nowInstant,
                    clientRecordVersion = syncVersion,
                    onWarning = warnLog
                )
                val written = hcWriter.insertRecordsChunked(mapped, warnLog)
                onLog(LogLevel.SUCCESS, "[수면] 수면 ${raw.size}회 읽음, ${written}건 씀")
                return success(category, raw.size, written)
            }

            MetricCategory.BLOOD_OXYGEN -> {
                if (!hasHcPerm(OxygenSaturationRecord::class)) {
                    return skipped(category, "Health Connect 혈중 산소 쓰기 권한 없음")
                }
                val sleepUids = tryLoadSleepUids("혈중 산소")
                val raw = samsungReader.readBloodOxygen(start, end, sleepUids, onWarning = warnLog)
                val mapped = HealthConnectMapper.mapBloodOxygen(
                    items = raw,
                    now = nowInstant,
                    clientRecordVersion = syncVersion,
                    onWarning = warnLog
                )
                val written = hcWriter.insertRecordsChunked(mapped, warnLog)
                onLog(LogLevel.SUCCESS, "[혈중 산소] ${raw.size}건 읽음 (수면 연계 분 단위 포함), ${written}건 씀")
                return success(category, raw.size, written)
            }

            MetricCategory.SKIN_TEMPERATURE -> {
                if (!hcWriter.isSkinTemperatureSupported()) {
                    return skipped(category, "이 기기의 Health Connect 버전은 피부 온도를 지원하지 않음")
                }
                if (!hasHcPerm(SkinTemperatureRecord::class)) {
                    return skipped(category, "Health Connect 피부 온도 쓰기 권한 없음")
                }
                val sleepUids = tryLoadSleepUids("피부 온도")
                val raw = samsungReader.readSkinTemperature(start, end, sleepUids, onWarning = warnLog)
                val mapped = HealthConnectMapper.mapSkinTemperature(
                    items = raw,
                    now = nowInstant,
                    clientRecordVersion = syncVersion,
                    onWarning = warnLog
                )
                val written = hcWriter.insertRecordsChunked(mapped, warnLog)
                onLog(LogLevel.SUCCESS, "[피부 온도] ${raw.size}구간 읽음 (수면 연계 포함), ${written}건 씀")
                return success(category, raw.size, written)
            }

            MetricCategory.BODY_TEMPERATURE -> {
                if (!hasHcPerm(BodyTemperatureRecord::class)) {
                    return skipped(category, "Health Connect 체온 쓰기 권한 없음")
                }
                val raw = samsungReader.readBodyTemperature(start, end)
                val mapped = HealthConnectMapper.mapBodyTemperature(
                    items = raw,
                    now = nowInstant,
                    clientRecordVersion = syncVersion,
                    onWarning = warnLog
                )
                val written = hcWriter.insertRecordsChunked(mapped, warnLog)
                onLog(LogLevel.SUCCESS, "[체온] ${raw.size}건 읽음, ${written}건 씀")
                return success(category, raw.size, written)
            }

            MetricCategory.BODY_COMPOSITION -> {
                val canWeight = hasHcPerm(WeightRecord::class)
                val canHeight = hasHcPerm(HeightRecord::class)
                val canBodyFat = hasHcPerm(BodyFatRecord::class)
                val canLean = hasHcPerm(LeanBodyMassRecord::class)
                val canWater = hasHcPerm(BodyWaterMassRecord::class)
                val canBmr = hasHcPerm(BasalMetabolicRateRecord::class)
                if (!canWeight && !canHeight && !canBodyFat && !canLean && !canWater && !canBmr) {
                    return skipped(category, "Health Connect 체성분 쓰기 권한 없음")
                }
                val raw = samsungReader.readBodyComposition(start, end)
                val mapped = HealthConnectMapper.mapBodyComposition(
                    items = raw,
                    now = nowInstant,
                    clientRecordVersion = syncVersion,
                    onWarning = warnLog
                ).filter { rec ->
                    when (rec) {
                        is WeightRecord -> canWeight
                        is HeightRecord -> canHeight
                        is BodyFatRecord -> canBodyFat
                        is LeanBodyMassRecord -> canLean
                        is BodyWaterMassRecord -> canWater
                        is BasalMetabolicRateRecord -> canBmr
                        else -> false
                    }
                }
                val written = hcWriter.insertRecordsChunked(mapped, warnLog)
                onLog(LogLevel.SUCCESS, "[체성분] 측정 ${raw.size}회 읽음, 지표 ${written}건으로 나눠 씀")
                return success(category, raw.size, written)
            }

            MetricCategory.BLOOD_PRESSURE -> {
                if (!hasHcPerm(BloodPressureRecord::class)) {
                    return skipped(category, "Health Connect 혈압 쓰기 권한 없음")
                }
                val raw = samsungReader.readBloodPressure(start, end)
                val mapped = HealthConnectMapper.mapBloodPressure(
                    items = raw,
                    now = nowInstant,
                    clientRecordVersion = syncVersion,
                    onWarning = warnLog
                )
                val written = hcWriter.insertRecordsChunked(mapped, warnLog)
                onLog(LogLevel.SUCCESS, "[혈압] ${raw.size}건 읽음, ${written}건 씀")
                return success(category, raw.size, written)
            }

            MetricCategory.BLOOD_GLUCOSE -> {
                if (!hasHcPerm(BloodGlucoseRecord::class)) {
                    return skipped(category, "Health Connect 혈당 쓰기 권한 없음")
                }
                val raw = samsungReader.readBloodGlucose(start, end)
                val mapped = HealthConnectMapper.mapBloodGlucose(
                    items = raw,
                    now = nowInstant,
                    clientRecordVersion = syncVersion,
                    onWarning = warnLog
                )
                val written = hcWriter.insertRecordsChunked(mapped, warnLog)
                onLog(LogLevel.SUCCESS, "[혈당] ${raw.size}건 읽음, ${written}건 씀")
                return success(category, raw.size, written)
            }

            MetricCategory.FLOORS_CLIMBED -> {
                if (!hasHcPerm(FloorsClimbedRecord::class)) {
                    return skipped(category, "Health Connect 오른 층수 쓰기 권한 없음")
                }
                val raw = samsungReader.readFloorsClimbed(start, end)
                val mapped = HealthConnectMapper.mapFloorsClimbed(
                    items = raw,
                    now = nowInstant,
                    clientRecordVersion = syncVersion,
                    onWarning = warnLog
                )
                val written = hcWriter.insertRecordsChunked(mapped, warnLog)
                onLog(LogLevel.SUCCESS, "[오른 층수] ${raw.size}건 읽음, ${written}건 씀")
                return success(category, raw.size, written)
            }

            MetricCategory.EXERCISE -> {
                if (!hasHcPerm(ExerciseSessionRecord::class)) {
                    return skipped(category, "Health Connect 운동 쓰기 권한 없음")
                }
                val raw = samsungReader.readExercises(start, end)
                val canRoute = HealthPermission.PERMISSION_WRITE_EXERCISE_ROUTE in grantedHc
                val canCal = hasHcPerm(TotalCaloriesBurnedRecord::class)
                val canDist = hasHcPerm(DistanceRecord::class)
                val includeCal = canCal && !activitySummarySyncedCal
                val includeDist = canDist && !activitySummarySyncedDist
                val canVo2 = hasHcPerm(Vo2MaxRecord::class)
                val canElev = hasHcPerm(ElevationGainedRecord::class)
                val canSpeed = hasHcPerm(SpeedRecord::class)
                val canPower = hasHcPerm(PowerRecord::class)
                val canHeartRate = hasHcPerm(HeartRateRecord::class)
                val mapped = HealthConnectMapper.mapExercises(
                    items = raw,
                    includeRoute = canRoute,
                    includeCalories = includeCal,
                    includeDistance = includeDist,
                    includeVo2Max = canVo2,
                    includeElevation = canElev,
                    includeSpeed = canSpeed,
                    includePower = canPower,
                    includeHeartRate = canHeartRate,
                    now = nowInstant,
                    clientRecordVersion = syncVersion,
                    onWarning = warnLog
                )
                val routeCount = raw.count { it.route.isNotEmpty() }
                val hrSampleCount = if (canHeartRate) raw.sumOf { it.heartRateSamples.size } else 0
                val written = hcWriter.insertRecordsChunked(mapped, warnLog)
                val dedupNote = if ((canCal && activitySummarySyncedCal) || (canDist && activitySummarySyncedDist)) {
                    " (칼로리/거리는 일상 활동 항목에 포함되어 중복 방지를 위해 건너뜀)"
                } else {
                    ""
                }
                onLog(
                    LogLevel.SUCCESS,
                    "[운동] ${raw.size}회 읽음 (운동 중 심박 ${hrSampleCount}개, GPS 경로 ${routeCount}회 포함), ${written}건 씀$dedupNote"
                )
                return success(category, raw.size, written)
            }

            MetricCategory.WATER_INTAKE -> {
                if (!hasHcPerm(HydrationRecord::class)) {
                    return skipped(category, "Health Connect 물 섭취 쓰기 권한 없음")
                }
                val raw = samsungReader.readWaterIntake(start, end)
                val mapped = HealthConnectMapper.mapWaterIntake(
                    items = raw,
                    now = nowInstant,
                    clientRecordVersion = syncVersion,
                    onWarning = warnLog
                )
                val written = hcWriter.insertRecordsChunked(mapped, warnLog)
                onLog(LogLevel.SUCCESS, "[물 섭취] ${raw.size}건 읽음, ${written}건 씀")
                return success(category, raw.size, written)
            }

            MetricCategory.NUTRITION -> {
                if (!hasHcPerm(NutritionRecord::class)) {
                    return skipped(category, "Health Connect 식사·영양 쓰기 권한 없음")
                }
                val raw = samsungReader.readNutrition(start, end)
                val mapped = HealthConnectMapper.mapNutrition(
                    items = raw,
                    now = nowInstant,
                    clientRecordVersion = syncVersion,
                    onWarning = warnLog
                )
                val written = hcWriter.insertRecordsChunked(mapped, warnLog)
                onLog(LogLevel.SUCCESS, "[식사·영양] ${raw.size}건 읽음, ${written}건 씀")
                return success(category, raw.size, written)
            }
        }
    }

    private fun formatError(t: Throwable): String {
        if (t is HealthDataException) {
            return "SamsungSDK(code=${t.errorCode}): ${t.errorMessage ?: t.message}"
        }
        return "${t::class.java.simpleName}: ${t.message ?: "unknown"}"
    }

    private fun success(cat: MetricCategory, read: Int, written: Int) = MetricSyncResult(
        category = cat,
        status = MetricSyncStatus.SUCCESS,
        readCount = read,
        writtenCount = written,
        message = "읽음 $read → 씀 $written"
    )

    private fun skipped(cat: MetricCategory, reason: String) = MetricSyncResult(
        category = cat,
        status = MetricSyncStatus.SKIPPED,
        message = reason
    )

    companion object {
        /** Manual and background runs must not delete and rewrite steps at the same time. */
        private val syncMutex = Mutex()

        /**
         * Samsung Health Data SDK does not expose Resting Heart Rate directly.
         * Estimates daily RHR as the 10th percentile of heart rate samples recorded during each
         * day's main sleep session (>= 3h when available), falling back per day to overnight
         * 00:00–06:00 samples when a given day has insufficient sleep HR readings.
         */
        internal fun estimateDailyRestingHeartRate(
            sleeps: List<BridgeSleepSession>,
            heartRates: List<BridgeHeartRateRecord>,
            zone: ZoneId = ZoneId.systemDefault(),
            nowInstant: Instant = Instant.now()
        ): List<BridgeRestingHeartRate> {
            val allSamples = heartRates.flatMap { it.samples }
            if (allSamples.isEmpty()) return emptyList()

            val sleepsByDay = sleeps.groupBy { it.endTime.atZone(zone).toLocalDate() }
            val overnightByDay = allSamples
                .filter { it.time.atZone(zone).hour in 0..5 }
                .groupBy { it.time.atZone(zone).toLocalDate() }

            val allDates = (sleepsByDay.keys + overnightByDay.keys).sorted()
            val results = mutableListOf<BridgeRestingHeartRate>()

            for (date in allDates) {
                val daySleeps = sleepsByDay[date].orEmpty()
                val mainSleeps = daySleeps.filter {
                    Duration.between(it.startTime, it.endTime).toMinutes() >= 180L
                }
                val chosenSleeps = if (mainSleeps.isNotEmpty()) mainSleeps else daySleeps

                val sleepBpms = if (chosenSleeps.isNotEmpty()) {
                    allSamples.filter { sample ->
                        chosenSleeps.any { s ->
                            !sample.time.isBefore(s.startTime) && !sample.time.isAfter(s.endTime)
                        }
                    }.map { it.bpm }.filter { it in 30L..120L }.sorted()
                } else {
                    emptyList()
                }

                if (sleepBpms.size >= 3) {
                    val p10Idx = ((sleepBpms.size - 1) * 0.10).roundToLong().toInt()
                        .coerceIn(0, sleepBpms.lastIndex)
                    val wakeInstant = minOf(chosenSleeps.maxOf { it.endTime }, nowInstant)
                    results.add(
                        BridgeRestingHeartRate(
                            id = "est_rhr_$date",
                            time = wakeInstant,
                            zoneOffset = zone.rules.getOffset(wakeInstant),
                            bpm = sleepBpms[p10Idx]
                        )
                    )
                    continue
                }

                val dayOvernightSamples = overnightByDay[date].orEmpty()
                val overnightBpms = dayOvernightSamples.map { it.bpm }.filter { it in 30L..120L }.sorted()
                if (overnightBpms.size >= 3) {
                    val p10Idx = ((overnightBpms.size - 1) * 0.10).roundToLong().toInt()
                        .coerceIn(0, overnightBpms.lastIndex)
                    val ts = minOf(dayOvernightSamples.maxOf { it.time }, nowInstant)
                    results.add(
                        BridgeRestingHeartRate(
                            id = "est_rhr_$date",
                            time = ts,
                            zoneOffset = zone.rules.getOffset(ts),
                            bpm = overnightBpms[p10Idx]
                        )
                    )
                }
            }

            return results.sortedBy { it.time }
        }
    }
}
