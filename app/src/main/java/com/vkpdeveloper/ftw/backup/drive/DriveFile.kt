package com.vkpdeveloper.ftw.backup.drive

/** One backup archive as Drive reports it. */
data class DriveFile(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val createdTimeMs: Long,
    val appVersionName: String?,
    val applicationId: String?,
)

/** Signed-in account, from `GET /about`. */
data class DriveAccount(
    val emailAddress: String,
    val displayName: String?,
)
