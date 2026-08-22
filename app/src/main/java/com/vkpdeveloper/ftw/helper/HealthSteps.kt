package com.vkpdeveloper.ftw.helper

import android.content.Context
import android.os.Build
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.aggregate.AggregationResult
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.LocalDate
import java.time.ZoneId

object HealthSteps {

    val READ_STEPS_PERMISSION: Set<String> = setOf(
        HealthPermission.getReadPermission(StepsRecord::class),
    )

    fun isAvailable(context: Context): Boolean =
        HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE

    fun sdkStatusLabel(context: Context): String = when (HealthConnectClient.getSdkStatus(context)) {
        HealthConnectClient.SDK_AVAILABLE -> "available"
        HealthConnectClient.SDK_UNAVAILABLE -> "unavailable on this device"
        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> "Health Connect needs updating"
        else -> "unknown"
    }

    private fun clientOrNull(context: Context): HealthConnectClient? = runCatching {
        if (!isAvailable(context)) return@runCatching null
        HealthConnectClient.getOrCreate(context)
    }.getOrNull()

    suspend fun hasPermission(context: Context): Boolean {
        val client = clientOrNull(context) ?: return false
        return runCatching {
            client.permissionController.getGrantedPermissions().containsAll(READ_STEPS_PERMISSION)
        }.getOrDefault(false)
    }

    /** Returns today's step count (local midnight → now), or null if unavailable. */
    suspend fun readTodaySteps(context: Context): Long? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val client = clientOrNull(context) ?: return null
        return runCatching {
            val zone = ZoneId.systemDefault()
            val start = LocalDate.now(zone).atStartOfDay(zone).toInstant()
            val now = java.time.Instant.now()
            val result: AggregationResult = client.aggregate(
                AggregateRequest(
                    metrics = setOf(StepsRecord.COUNT_TOTAL),
                    timeRangeFilter = TimeRangeFilter.between(start, now),
                )
            )
            result[StepsRecord.COUNT_TOTAL] ?: 0L
        }.getOrNull()
    }
}
