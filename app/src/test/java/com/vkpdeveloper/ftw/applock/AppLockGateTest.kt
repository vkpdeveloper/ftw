package com.vkpdeveloper.ftw.applock

import com.vkpdeveloper.ftw.config.AppLockConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockGateTest {
    private val grace = AppLockGate.GRACE_MILLIS
    private val gallery = "com.google.android.apps.photos"
    private val locked = setOf(gallery, "com.whatsapp")

    private fun needsUnlock(
        sessions: AppLockSessions,
        pkg: String = gallery,
        now: Long,
        enabled: Boolean = true,
        alwaysOpen: Set<String> = AppLockGate.ALWAYS_OPEN,
    ) = AppLockGate.needsUnlock(pkg, enabled, locked, alwaysOpen, sessions.isOpen(pkg, now, grace))

    @Test
    fun `a locked app asks until it is unlocked, other apps never do`() {
        val sessions = AppLockSessions()
        assertTrue(needsUnlock(sessions, now = 0L))
        assertFalse(needsUnlock(sessions, pkg = "com.android.chrome", now = 0L))
        assertFalse(needsUnlock(sessions, now = 0L, enabled = false))

        sessions.unlocked(gallery)
        assertFalse(needsUnlock(sessions, now = 0L))
    }

    @Test
    fun `an app in front stays unlocked however long it is used`() {
        val sessions = AppLockSessions()
        sessions.unlocked(gallery)
        sessions.foreground(gallery, now = 0L, graceMillis = grace)
        assertFalse(needsUnlock(sessions, now = 10 * grace))
    }

    @Test
    fun `grace starts when the app is left and ends after five minutes`() {
        val sessions = AppLockSessions()
        sessions.unlocked(gallery)
        val leftAt = 1_000L
        sessions.foreground("com.vkpdeveloper.ftw", now = leftAt, graceMillis = grace)

        assertFalse(needsUnlock(sessions, now = leftAt + grace - 1))
        assertTrue(needsUnlock(sessions, now = leftAt + grace))
    }

    @Test
    fun `coming back within the grace restarts it from the next leave`() {
        val sessions = AppLockSessions()
        sessions.unlocked(gallery)
        sessions.foreground("com.android.chrome", now = 0L, graceMillis = grace)
        sessions.foreground(gallery, now = grace - 1, graceMillis = grace)
        // Used for a long time, then left again: a fresh five minutes.
        val leftAgain = 3 * grace
        sessions.foreground("com.android.chrome", now = leftAgain, graceMillis = grace)
        assertFalse(needsUnlock(sessions, now = leftAgain + grace - 1))
        assertTrue(needsUnlock(sessions, now = leftAgain + grace))
    }

    @Test
    fun `coming back after the grace drops the unlock for good`() {
        val sessions = AppLockSessions()
        sessions.unlocked(gallery)
        sessions.foreground("com.android.chrome", now = 0L, graceMillis = grace)
        sessions.foreground(gallery, now = grace, graceMillis = grace)
        assertTrue(needsUnlock(sessions, now = grace))
    }

    @Test
    fun `each app keeps its own grace`() {
        val sessions = AppLockSessions()
        sessions.unlocked(gallery)
        sessions.foreground("com.whatsapp", now = 0L, graceMillis = grace)
        sessions.unlocked("com.whatsapp")
        sessions.foreground("com.vkpdeveloper.ftw", now = grace - 10, graceMillis = grace)

        assertTrue(needsUnlock(sessions, now = grace))
        assertFalse(needsUnlock(sessions, pkg = "com.whatsapp", now = grace))
    }

    @Test
    fun `screen off forgets every unlock, even the app in front`() {
        val sessions = AppLockSessions()
        sessions.unlocked(gallery)
        sessions.unlocked("com.whatsapp")
        sessions.foreground(gallery, now = 0L, graceMillis = grace)
        sessions.screenOff()

        assertTrue(needsUnlock(sessions, now = 1L))
        assertTrue(needsUnlock(sessions, pkg = "com.whatsapp", now = 1L))
    }

    @Test
    fun `settings, system ui, the dialer and ftw never lock even when listed`() {
        val sessions = AppLockSessions()
        val ftw = "com.vkpdeveloper.ftw"
        val alwaysOpen = AppLockGate.ALWAYS_OPEN + ftw
        val listed = AppLockGate.ALWAYS_OPEN + ftw
        for (pkg in listOf("com.android.settings", "com.android.systemui", "com.google.android.dialer", ftw)) {
            assertFalse(pkg, AppLockGate.needsUnlock(pkg, enabled = true, listed, alwaysOpen, isOpen = sessions.isOpen(pkg, 0L, grace)))
        }
    }

    private val on = AppLockConfig(enabled = true, packages = listOf(gallery))

    @Test
    fun `a load that changes App lock in any direction is held for a prompt`() {
        val cases = listOf(
            on.copy(enabled = false),
            on.copy(packages = emptyList()),
            on.copy(packages = listOf("com.whatsapp")),
            // Locking more is a change too.
            on.copy(packages = listOf(gallery, "com.whatsapp")),
        )
        for (incoming in cases) assertEquals(incoming, AppLockGate.changedBy(on, incoming))
        val off = on.copy(enabled = false)
        assertEquals(on, AppLockGate.changedBy(off, on))
    }

    @Test
    fun `a load with the same App lock or none changes nothing`() {
        assertNull(AppLockGate.changedBy(on, on))
        assertNull(AppLockGate.changedBy(on, null))
        val two = on.copy(packages = listOf(gallery, "com.whatsapp"))
        assertNull(AppLockGate.changedBy(two, two.copy(packages = two.packages.reversed())))
    }
}
