package com.vkpdeveloper.ftw.helper

import android.content.Context
import android.os.Build
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.vkpdeveloper.ftw.briefs.BriefLines
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/**
 * N95: last night's sleep from Health Connect, said in the morning brief only
 * when it's unusual for this person. Read on the phone, never stored.
 */
object HealthSleep {
    val READ_SLEEP_PERMISSION: Set<String> = setOf(HealthPermission.getReadPermission(SleepSessionRecord::class))

    private const val NIGHTS = 15

    suspend fun hasPermission(context: Context): Boolean {
        if (!HealthSteps.isAvailable(context)) return false
        return runCatching {
            HealthConnectClient.getOrCreate(context).permissionController.getGrantedPermissions()
                .containsAll(READ_SLEEP_PERMISSION)
        }.getOrDefault(false)
    }

    /** Minutes asleep per wake-up day, oldest first, over the last [NIGHTS] days. */
    suspend fun nights(context: Context): Map<LocalDate, Int>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !hasPermission(context)) return null
        return runCatching {
            val zone = ZoneId.systemDefault()
            val now = Instant.now()
            val records = HealthConnectClient.getOrCreate(context).readRecords(
                ReadRecordsRequest(
                    SleepSessionRecord::class,
                    TimeRangeFilter.between(now.minus(Duration.ofDays(NIGHTS.toLong())), now),
                ),
            ).records
            records.groupBy { it.endTime.atZone(zone).toLocalDate() }
                .mapValues { (_, sessions) -> sessions.sumOf { Duration.between(it.startTime, it.endTime).toMinutes() }.toInt() }
                .toSortedMap()
        }.getOrNull()
    }

    suspend fun briefLine(context: Context): String? {
        val nights = nights(context) ?: return null
        val today = LocalDate.now()
        return SleepRules.line(nights[today], nights.filterKeys { it < today }.values.toList())
    }
}

object SleepRules {
    private const val SHORT = 5 * 60
    private const val OFF_BY = 75

    /** A line only when last night is far from the usual (median) or short; needs 5 earlier nights. */
    fun line(lastNight: Int?, earlier: List<Int>): String? {
        if (lastNight == null || lastNight < 60) return null
        if (earlier.size < 5) return if (lastNight < SHORT) "Slept ${BriefLines.minutes(lastNight)} last night" else null
        val usual = earlier.sorted()[earlier.size / 2]
        val diff = lastNight - usual
        if (abs(diff) < OFF_BY && lastNight >= SHORT) return null
        val rounded = abs(diff) / 15 * 15
        return when {
            diff < 0 -> "Slept ${BriefLines.minutes(lastNight)}, ${BriefLines.minutes(rounded)} less than usual"
            diff > 0 -> "Slept ${BriefLines.minutes(lastNight)}, ${BriefLines.minutes(rounded)} more than usual"
            else -> "Slept ${BriefLines.minutes(lastNight)} last night"
        }
    }
}
