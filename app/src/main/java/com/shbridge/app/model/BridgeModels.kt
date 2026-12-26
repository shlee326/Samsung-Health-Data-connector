package com.shbridge.app.model

import java.time.Instant
import java.time.ZoneOffset

/**
 * All transferable metric categories from Samsung Health Data SDK to Android Health Connect.
 */
enum class MetricCategory(
    val title: String,
    val subtitle: String,
    val nativeSyncOftenMissing: Boolean = false
) {
    STEPS(
        title = "걸음 수 (10분 단위)",
        subtitle = "워치+휴대폰 합산값",
        nativeSyncOftenMissing = true
    ),
    ACTIVITY_SUMMARY(
        title = "일상 활동 칼로리·거리",
        subtitle = "ActivitySummary (하루 단위) → ActiveCalories + TotalCalories + Distance",
        nativeSyncOftenMissing = true
    ),
    HEART_RATE(
        title = "심박수 (연속 측정 포함)",
        subtitle = "HEART_RATE → HeartRateRecord",
        nativeSyncOftenMissing = false
    ),
    ESTIMATED_RHR(
        title = "안정 시 심박수 (수면 심박으로 추정)",
        subtitle = "수면 중 심박 하위 10% 지점으로 추정 → RestingHeartRateRecord",
        nativeSyncOftenMissing = true
    ),
    SLEEP(
        title = "수면·수면 단계",
        subtitle = "SLEEP (깸/얕은 수면/깊은 수면/REM) → SleepSessionRecord",
        nativeSyncOftenMissing = false
    ),
    BLOOD_OXYGEN(
        title = "혈중 산소 SpO2 (수면 측정 포함)",
        subtitle = "BLOOD_OXYGEN + 수면 연계 → OxygenSaturationRecord",
        nativeSyncOftenMissing = true
    ),
    SKIN_TEMPERATURE(
        title = "피부 온도 (수면 측정 포함)",
        subtitle = "SKIN_TEMPERATURE + 수면 연계 → SkinTemperatureRecord",
        nativeSyncOftenMissing = true
    ),
    BODY_TEMPERATURE(
        title = "체온",
        subtitle = "BODY_TEMPERATURE → BodyTemperatureRecord",
        nativeSyncOftenMissing = false
    ),
    BODY_COMPOSITION(
        title = "체성분 (체지방/근육/체수분/BMR)",
        subtitle = "BODY_COMPOSITION → Weight/Height/BodyFat/LeanMass/BodyWater/BMR",
        nativeSyncOftenMissing = true
    ),
    BLOOD_PRESSURE(
        title = "혈압",
        subtitle = "BLOOD_PRESSURE → BloodPressureRecord",
        nativeSyncOftenMissing = false
    ),
    BLOOD_GLUCOSE(
        title = "혈당 (CGM 연속 측정 포함)",
        subtitle = "BLOOD_GLUCOSE → BloodGlucoseRecord",
        nativeSyncOftenMissing = false
    ),
    FLOORS_CLIMBED(
        title = "오른 층수",
        subtitle = "FLOORS_CLIMBED → FloorsClimbedRecord",
        nativeSyncOftenMissing = true
    ),
    EXERCISE(
        title = "운동 기록·운동 중 심박",
        subtitle = "종목·시간·운동 중 심박",
        nativeSyncOftenMissing = true
    ),
    WATER_INTAKE(
        title = "물 섭취량",
        subtitle = "WATER_INTAKE → HydrationRecord",
        nativeSyncOftenMissing = false
    ),
    NUTRITION(
        title = "식사·영양소",
        subtitle = "NUTRITION → NutritionRecord",
        nativeSyncOftenMissing = false
    );

    companion object {
        /** The only metrics this build offers and syncs. */
        val visibleSet: Set<MetricCategory> = linkedSetOf(STEPS, EXERCISE)
        val allSet: Set<MetricCategory> = entries.toSet()
        val gapFillSet: Set<MetricCategory> = entries.filter { it.nativeSyncOftenMissing }.toSet()
    }
}

enum class SyncRangePreset(val label: String, val days: Long) {
    TODAY("오늘", 1),
    LAST_7_DAYS("최근 7일", 7),
    LAST_30_DAYS("최근 30일", 30),
    LAST_90_DAYS("최근 90일", 90),
    LAST_180_DAYS("최근 180일", 180)
}

enum class MetricSyncStatus {
    IDLE,
    SYNCING,
    SUCCESS,
    SKIPPED,
    ERROR
}

data class MetricSyncResult(
    val category: MetricCategory,
    val status: MetricSyncStatus = MetricSyncStatus.IDLE,
    val readCount: Int = 0,
    val writtenCount: Int = 0,
    val message: String = ""
)

data class SyncLogEntry(
    val timestampText: String,
    val level: LogLevel,
    val message: String
)

enum class LogLevel {
    INFO, SUCCESS, WARN, ERROR
}

// =============================================================================
// Intermediate Domain Models (Decoupled from Samsung SDK & Health Connect SDK)
// =============================================================================

data class BridgeStepBucket(
    val id: String,
    val startTime: Instant,
    val endTime: Instant,
    val zoneOffset: ZoneOffset,
    val count: Long
)

data class BridgeActivitySummary(
    val id: String,
    val startTime: Instant,
    val endTime: Instant,
    val zoneOffset: ZoneOffset,
    val activeCaloriesKcal: Double? = null,
    val totalCaloriesKcal: Double? = null,
    val distanceMeters: Double? = null
)

data class BridgeHeartRateSample(
    val time: Instant,
    val bpm: Long
)

data class BridgeHeartRateRecord(
    val id: String,
    val startTime: Instant,
    val endTime: Instant,
    val zoneOffset: ZoneOffset,
    val samples: List<BridgeHeartRateSample>
)

data class BridgeRestingHeartRate(
    val id: String,
    val time: Instant,
    val zoneOffset: ZoneOffset,
    val bpm: Long
)

data class BridgeSleepStage(
    val startTime: Instant,
    val endTime: Instant,
    val stageName: String
)

data class BridgeSleepSession(
    val id: String,
    val parentUid: String,
    val startTime: Instant,
    val endTime: Instant,
    val zoneOffset: ZoneOffset,
    val stages: List<BridgeSleepStage>
)

data class BridgeBloodOxygen(
    val id: String,
    val time: Instant,
    val zoneOffset: ZoneOffset,
    val percentage: Double
)

data class BridgeSkinTempSample(
    val time: Instant,
    val tempCelsius: Double
)

data class BridgeSkinTempWindow(
    val id: String,
    val startTime: Instant,
    val endTime: Instant,
    val zoneOffset: ZoneOffset,
    val samples: List<BridgeSkinTempSample>
)

data class BridgeBodyTemperature(
    val id: String,
    val time: Instant,
    val zoneOffset: ZoneOffset,
    val tempCelsius: Double
)

data class BridgeBodyComposition(
    val id: String,
    val time: Instant,
    val zoneOffset: ZoneOffset,
    val weightKg: Double? = null,
    val heightCm: Double? = null,
    val bodyFatPercent: Double? = null,
    val fatFreeMassKg: Double? = null,
    val skeletalMuscleMassKg: Double? = null,
    val totalBodyWaterLiters: Double? = null,
    val basalMetabolicRateKcalPerDay: Double? = null
)

data class BridgeBloodPressure(
    val id: String,
    val time: Instant,
    val zoneOffset: ZoneOffset,
    val systolicMmHg: Double,
    val diastolicMmHg: Double,
    val pulseRate: Int? = null
)

data class BridgeBloodGlucose(
    val id: String,
    val time: Instant,
    val zoneOffset: ZoneOffset,
    val levelMmolPerL: Double,
    val mealStatusName: String? = null,
    val measurementTypeName: String? = null,
    val sampleSourceName: String? = null
)

data class BridgeFloorsClimbed(
    val id: String,
    val startTime: Instant,
    val endTime: Instant,
    val zoneOffset: ZoneOffset,
    val floors: Double
)

data class BridgeExerciseLocation(
    val timestamp: Instant,
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double? = null,
    val accuracyMeters: Double? = null
)

data class BridgeSpeedSample(
    val timestamp: Instant,
    val metersPerSecond: Double
)

data class BridgePowerSample(
    val timestamp: Instant,
    val watts: Double
)

data class BridgeExerciseSession(
    val id: String,
    val startTime: Instant,
    val endTime: Instant,
    val zoneOffset: ZoneOffset,
    val exerciseTypeName: String,
    val customTitle: String? = null,
    val caloriesKcal: Double? = null,
    val distanceMeters: Double? = null,
    val vo2Max: Double? = null,
    val altitudeGainMeters: Double? = null,
    val route: List<BridgeExerciseLocation> = emptyList(),
    val speedSamples: List<BridgeSpeedSample> = emptyList(),
    val powerSamples: List<BridgePowerSample> = emptyList(),
    val heartRateSamples: List<BridgeHeartRateSample> = emptyList()
)

data class BridgeWaterIntake(
    val id: String,
    val startTime: Instant,
    val endTime: Instant,
    val zoneOffset: ZoneOffset,
    val amountMl: Double
)

data class BridgeNutrition(
    val id: String,
    val startTime: Instant,
    val endTime: Instant,
    val zoneOffset: ZoneOffset,
    val title: String? = null,
    val mealTypeName: String? = null,
    val caloriesKcal: Double? = null,
    val proteinGrams: Double? = null,
    val carbohydrateGrams: Double? = null,
    val totalFatGrams: Double? = null,
    val saturatedFatGrams: Double? = null,
    val transFatGrams: Double? = null,
    val polyunsaturatedFatGrams: Double? = null,
    val monounsaturatedFatGrams: Double? = null,
    val dietaryFiberGrams: Double? = null,
    val sugarGrams: Double? = null,
    val cholesterolMg: Double? = null,
    val sodiumMg: Double? = null,
    val potassiumMg: Double? = null
)
