package com.vkpdeveloper.ftw.backup

import com.vkpdeveloper.ftw.backup.archive.BackupArchiver
import com.vkpdeveloper.ftw.backup.drive.DriveApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** New backups carry the CalmOS name; ones written as FTW must still be found and restored. */
class BackupNamesTest {

    @Test
    fun `new backups are named calmos-backup with a UTC stamp`() {
        // 2026-07-30 10:30:00 UTC
        assertEquals("calmos-backup-2026-07-30T10-30-00Z.zip", BackupArchiver.fileNameFor(1_785_407_400_000L))
    }

    @Test
    fun `old and new backup names both match`() {
        assertTrue(BackupArchiver.isBackupName("calmos-backup-2026-07-30T10-30-00Z.zip"))
        assertTrue(BackupArchiver.isBackupName("ftw-backup-2025-01-02T03-04-05Z.zip"))
        assertTrue(BackupArchiver.isBackupName(BackupArchiver.fileNameFor()))
    }

    @Test
    fun `other files do not match`() {
        assertFalse(BackupArchiver.isBackupName("calmos-backup-2026-07-30T10-30-00Z.json"))
        assertFalse(BackupArchiver.isBackupName("my-ftw-backup-2026.zip"))
        assertFalse(BackupArchiver.isBackupName("calmos-backups.zip"))
        assertFalse(BackupArchiver.isBackupName("ftw-restore-123.zip"))
        assertFalse(BackupArchiver.isBackupName(""))
    }

    @Test
    fun `the Drive query asks for both names`() {
        assertEquals(
            "(name contains 'calmos-backup' or name contains 'ftw-backup') and trashed = false",
            DriveApi.listQuery(),
        )
    }
}
