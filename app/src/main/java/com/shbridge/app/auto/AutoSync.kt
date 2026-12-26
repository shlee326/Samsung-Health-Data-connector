package com.shbridge.app.auto

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.shbridge.app.healthconnect.HealthConnectAvailability
import com.shbridge.app.healthconnect.HealthConnectWriter
import com.shbridge.app.model.LogLevel
import com.shbridge.app.model.MetricCategory
import com.shbridge.app.model.MetricSyncResult
import com.shbridge.app.model.MetricSyncStatus
import com.shbridge.app.samsung.SamsungHealthReader
import com.shbridge.app.sync.BridgeSyncManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Remembers when the bridge last ran, so the screen can show whether background sync works. */
object SyncStatusStore {
    private const val PREFS = "bridge_auto_sync"
    private const val KEY_SUCCESS = "last_success_ms"
    private const val KEY_AUTO_TIME = "last_auto_ms"
    private const val KEY_AUTO_TEXT = "last_auto_text"

    private val fmt = DateTimeFormatter.ofPattern("M월 d일 HH:mm")

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun lastSuccess(context: Context): Instant? =
        prefs(context).getLong(KEY_SUCCESS, 0L).takeIf { it > 0L }?.let { Instant.ofEpochMilli(it) }

    fun markSuccess(context: Context, at: Instant) {
        prefs(context).edit().putLong(KEY_SUCCESS, at.toEpochMilli()).apply()
    }

    fun recordAuto(context: Context, text: String) {
        prefs(context).edit()
            .putLong(KEY_AUTO_TIME, System.currentTimeMillis())
            .putString(KEY_AUTO_TEXT, text)
            .apply()
    }

    fun successText(context: Context): String = lastSuccess(context)?.let { format(it) } ?: "아직 없음"

    fun autoText(context: Context): String {
        val time = prefs(context).getLong(KEY_AUTO_TIME, 0L)
        if (time <= 0L) return "아직 실행 전"
        return "${format(Instant.ofEpochMilli(time))} · ${prefs(context).getString(KEY_AUTO_TEXT, "")}"
    }

    private fun format(at: Instant): String = at.atZone(ZoneId.systemDefault()).format(fmt)
}

object AutoSyncScheduler {
    private const val JOB_ID = 7101
    private const val INTERVAL_MS = 30L * 60L * 1000L

    /** Idempotent: an already scheduled job is kept, so its timer is not reset on every launch. */
    fun ensureScheduled(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        val pending = scheduler.getPendingJob(JOB_ID)
        if (pending != null && pending.intervalMillis == INTERVAL_MS) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, AutoSyncJobService::class.java))
            .setPeriodic(INTERVAL_MS)
            .setPersisted(true)
            .build()
        scheduler.schedule(job)
    }
}

class AutoSyncJobService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            try {
                runOnce()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "auto sync failed", t)
                SyncStatusStore.recordAuto(applicationContext, "실패: ${t.message ?: t::class.java.simpleName}")
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        scope.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun runOnce() {
        val context = applicationContext
        val reader = SamsungHealthReader(context)
        val writer = HealthConnectWriter(context)
        if (!reader.isSamsungHealthInstalled() || writer.getAvailability() != HealthConnectAvailability.AVAILABLE) {
            SyncStatusStore.recordAuto(context, "실패: 삼성 헬스 또는 Health Connect를 사용할 수 없음")
            return
        }

        val startedAt = Instant.now()
        val results = mutableMapOf<MetricCategory, MetricSyncResult>()
        BridgeSyncManager(reader, writer).syncSelected(
            selectedCategories = MetricCategory.visibleSet,
            rangeDays = rangeDaysSince(SyncStatusStore.lastSuccess(context), startedAt),
            onMetricUpdate = { results[it.category] = it },
            onLog = { level, msg -> if (level == LogLevel.ERROR) Log.e(TAG, msg) else Log.i(TAG, msg) }
        )

        val failed = MetricCategory.visibleSet.mapNotNull { results[it] }
            .filter { it.status != MetricSyncStatus.SUCCESS }
        if (failed.isEmpty()) {
            SyncStatusStore.markSuccess(context, startedAt)
            SyncStatusStore.recordAuto(context, "성공")
        } else {
            SyncStatusStore.recordAuto(
                context,
                "실패: " + failed.joinToString(", ") { "${it.category.title} ${it.message}" }
            )
        }
    }

    companion object {
        private const val TAG = "SHBridgeAuto"

        /** Yesterday and today normally; reaches further back after days without a successful sync. */
        internal fun rangeDaysSince(last: Instant?, now: Instant): Long {
            if (last == null) return 7L
            return (Duration.between(last, now).toDays() + 2L).coerceIn(2L, 14L)
        }
    }
}
