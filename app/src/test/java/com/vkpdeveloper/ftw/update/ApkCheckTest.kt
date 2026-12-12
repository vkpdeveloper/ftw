package com.vkpdeveloper.ftw.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkCheckTest {
    private val sha = "cd".repeat(32)
    private val key = "11".repeat(32)
    private val otherKey = "22".repeat(32)
    private val installed = InstalledApp("com.vkpdeveloper.ftw", "0.0.85", setOf(key))
    private val good = ApkFacts(sha, "com.vkpdeveloper.ftw", "0.0.86", setOf(key))

    @Test
    fun `a matching newer APK may install`() {
        assertNull(ApkCheck.problem(sha, good, installed))
        assertNull(ApkCheck.problem(sha.uppercase(), good, installed))
    }

    @Test
    fun `an unreadable file is refused`() {
        assertEquals(UpdateProblem.UNREADABLE, ApkCheck.problem(sha, null, installed))
        assertEquals(UpdateProblem.UNREADABLE, ApkCheck.problem(sha, good.copy(packageName = null), installed))
    }

    @Test
    fun `a damaged download is refused first`() {
        assertEquals(UpdateProblem.CHECKSUM, ApkCheck.problem("ef".repeat(32), good.copy(packageName = "x"), installed))
    }

    @Test
    fun `another app is refused`() {
        assertEquals(UpdateProblem.PACKAGE, ApkCheck.problem(sha, good.copy(packageName = "com.vkpdeveloper.ftw.debug"), installed))
    }

    @Test
    fun `another signer is refused`() {
        assertEquals(UpdateProblem.SIGNATURE, ApkCheck.problem(sha, good.copy(signers = setOf(otherKey)), installed))
        assertEquals(UpdateProblem.SIGNATURE, ApkCheck.problem(sha, good.copy(signers = emptySet()), installed))
        assertEquals(UpdateProblem.SIGNATURE, ApkCheck.problem(sha, good, installed.copy(signers = emptySet())))
    }

    @Test
    fun `an older or the same version is refused`() {
        assertEquals(UpdateProblem.NOT_NEWER, ApkCheck.problem(sha, good.copy(versionName = "0.0.85"), installed))
        assertEquals(UpdateProblem.NOT_NEWER, ApkCheck.problem(sha, good.copy(versionName = "0.0.9"), installed.copy(versionName = "0.0.10")))
        assertEquals(UpdateProblem.NOT_NEWER, ApkCheck.problem(sha, good.copy(versionName = "development"), installed))
    }

    @Test
    fun `signers match exactly or through a rotation from the installed key`() {
        assertTrue(ApkCheck.signersMatch(setOf(key), setOf(key.uppercase()), emptySet()))
        assertTrue(ApkCheck.signersMatch(setOf(key), setOf(otherKey), setOf(key, otherKey)))
        assertFalse(ApkCheck.signersMatch(setOf(key), setOf(otherKey), emptySet()))
        assertFalse(ApkCheck.signersMatch(setOf(key, otherKey), setOf(key), emptySet()))
        assertFalse(ApkCheck.signersMatch(emptySet(), emptySet(), emptySet()))
    }
}
