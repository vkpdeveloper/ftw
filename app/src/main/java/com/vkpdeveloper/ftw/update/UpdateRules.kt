package com.vkpdeveloper.ftw.update

/*
 * The updater's decisions, in plain Kotlin so they are tested off-device.
 * Only the full build (what GitHub releases ship) updates itself; see
 * src/full/.../update/AppUpdater.kt.
 */

/** Release versions are the tag without its v: X.Y.Z. */
object UpdateVersion {
    /** The numeric parts of [name], or null when it isn't a release version ("development"). */
    fun parse(name: String?): List<Int>? {
        val core = name?.trim()?.removePrefix("v")?.substringBefore('-')?.substringBefore('+') ?: return null
        if (core.isEmpty()) return null
        val parts = core.split('.')
        if (parts.any { it.isEmpty() || it.length > 9 || !it.all(Char::isDigit) }) return null
        return parts.map { it.toInt() }
    }

    /** Negative, zero or positive as [a] is older, the same as or newer than [b]; null if either isn't a version. */
    fun compare(a: String?, b: String?): Int? {
        val x = parse(a) ?: return null
        val y = parse(b) ?: return null
        for (i in 0 until maxOf(x.size, y.size)) {
            val diff = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (diff != 0) return diff
        }
        return 0
    }

    fun isNewer(candidate: String?, current: String?): Boolean = (compare(candidate, current) ?: 0) > 0
}

/** When the updater runs. */
object UpdatePolicy {
    /**
     * Coming back to home checks at most this often; WorkManager also checks
     * every [PERIODIC_HOURS]. Releases go out several times a day, and an
     * unchanged release costs GitHub a 304.
     */
    const val START_CHECK_INTERVAL_MS = 1L * 60 * 60 * 1000
    const val PERIODIC_HOURS = 4L

    /** Only release builds update themselves; debug and branch builds ("development") never do. */
    fun selfUpdating(versionName: String, debug: Boolean): Boolean = !debug && UpdateVersion.parse(versionName) != null

    fun startCheckDue(lastCheckAt: Long, now: Long): Boolean =
        lastCheckAt <= 0L || now < lastCheckAt || now - lastCheckAt >= START_CHECK_INTERVAL_MS

    /** A check the person started downloads on any network; an automatic one waits for Wi-Fi. */
    fun mayDownload(manual: Boolean, metered: Boolean): Boolean = manual || !metered
}

/** Which "new version" notification to post, if any. */
enum class UpdateNotice {
    /** Downloaded and checked: tap to install. */
    READY,
    /** Out, but not downloaded (an automatic download waits for Wi-Fi): tap to download and install. */
    AVAILABLE,
}

object UpdateNotices {
    /**
     * At most one notification per version and kind. A version told as
     * [UpdateNotice.AVAILABLE] is told again once it is [UpdateNotice.READY];
     * one already told as ready is never told as merely available.
     */
    fun next(
        readyVersion: String?,
        availableVersion: String?,
        notifiedReady: String,
        notifiedAvailable: String,
    ): UpdateNotice? = when {
        readyVersion != null -> UpdateNotice.READY.takeIf { readyVersion != notifiedReady }
        availableVersion != null ->
            UpdateNotice.AVAILABLE.takeIf { availableVersion != notifiedAvailable && availableVersion != notifiedReady }
        else -> null
    }
}

/** Why an update did not go ahead. Each has a plain line in strings.xml. */
enum class UpdateProblem {
    NETWORK,
    SERVER,
    STORAGE,
    CHECKSUM,
    UNREADABLE,
    PACKAGE,
    SIGNATURE,
    NOT_NEWER,
    INSTALL,
    BUSY,
}

/** What the downloaded file is, read by Android, with its SHA-256 in lowercase hex. */
data class ApkFacts(
    val sha256: String,
    val packageName: String?,
    val versionName: String?,
    /** SHA-256 of each certificate that signs it now. */
    val signers: Set<String>,
    /** Earlier certificates it proves it rotated from (APK Signature Scheme v3). */
    val signerHistory: Set<String> = emptySet(),
)

/** What is installed now. */
data class InstalledApp(
    val packageName: String,
    val versionName: String,
    val signers: Set<String>,
)

/** Whether a downloaded APK may go to Android's installer. Null means it may. */
object ApkCheck {
    fun problem(expectedSha256: String, apk: ApkFacts?, installed: InstalledApp): UpdateProblem? = when {
        apk == null -> UpdateProblem.UNREADABLE
        !apk.sha256.equals(expectedSha256, ignoreCase = true) -> UpdateProblem.CHECKSUM
        apk.packageName == null -> UpdateProblem.UNREADABLE
        apk.packageName != installed.packageName -> UpdateProblem.PACKAGE
        !signersMatch(installed.signers, apk.signers, apk.signerHistory) -> UpdateProblem.SIGNATURE
        !UpdateVersion.isNewer(apk.versionName, installed.versionName) -> UpdateProblem.NOT_NEWER
        else -> null
    }

    /**
     * The same certificates, or a single installed certificate the new APK
     * proves it rotated from. Nothing matches an empty set.
     */
    fun signersMatch(installed: Set<String>, apk: Set<String>, apkHistory: Set<String>): Boolean {
        if (installed.isEmpty() || apk.isEmpty()) return false
        val a = installed.map { it.lowercase() }.toSet()
        val b = apk.map { it.lowercase() }.toSet()
        if (a == b) return true
        return a.size == 1 && b.size == 1 && a.single() in apkHistory.map { it.lowercase() }
    }
}

/**
 * A release body as a short plain list: the build lines the release job adds
 * (channel, versions, commit) and GitHub's headings and links are dropped,
 * and "* Title by @who in https://…" becomes "• Title".
 */
object ReleaseNotes {
    private val BUILD_LINES = listOf("channel:", "apk build type:", "app version:", "desktop version:", "source commit:")
    private val BULLET = Regex("^[*-]\\s+")
    private val CREDIT = Regex("\\s+by @[\\w-]+(\\s+in\\s+\\S+)?\\s*$")
    private val LINK = Regex("\\[([^]]+)]\\([^)]*\\)")

    fun plain(body: String, maxLines: Int = 12): String {
        val lines = body.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { line -> BUILD_LINES.any { line.lowercase().startsWith(it) } }
            .filterNot { it.startsWith("#") || it.startsWith("**Full Changelog**") || it.startsWith("<!--") }
            .filterNot { it.startsWith("**New Contributors**") || it.contains("made their first contribution") }
            .map { line ->
                val bullet = BULLET.containsMatchIn(line)
                val text = line.replace(BULLET, "").replace(CREDIT, "").replace(LINK, "$1").replace("**", "").replace("`", "").trim()
                if (bullet) "• $text" else text
            }
            .filter { it.isNotEmpty() && it != "•" }
            .toList()
        return lines.take(maxLines).joinToString("\n")
    }
}
