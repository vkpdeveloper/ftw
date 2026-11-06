package com.vkpdeveloper.ftw.applock

/**
 * The one way into App lock settings and the one way to change them: opening
 * its page, turning it on or off, locking or unlocking an app, and applying
 * App lock from a config.json load or a restore.
 *
 * Every call asks for the fingerprint or screen lock, every time. Nothing is
 * remembered between calls, so a success never covers the next change. Only
 * a successful prompt runs [ask]'s change. Cancelling, failing, a request
 * made while another prompt is up, or a phone with no screen lock runs
 * `onDenied` instead and leaves everything as it was.
 *
 * [authenticate] shows the prompt and reports once whether it succeeded.
 */
class AppLockChanges(
    private val hasScreenLock: () -> Boolean,
    private val authenticate: (title: String, onResult: (succeeded: Boolean) -> Unit) -> Unit,
    private val onNoScreenLock: () -> Unit,
) {
    private var asking = false

    fun ask(title: String, onDenied: () -> Unit = {}, onAllowed: () -> Unit) {
        // A second tap while the first prompt is up. Its answer belongs to the first change only.
        if (asking) return onDenied()
        // Nothing to check against. App lock can't be turned on, and nothing changes.
        if (!hasScreenLock()) {
            onNoScreenLock()
            return onDenied()
        }
        asking = true
        var settled = false
        authenticate(title) { succeeded ->
            if (settled) return@authenticate
            settled = true
            asking = false
            if (succeeded) onAllowed() else onDenied()
        }
    }

    companion object {
        const val NEEDS_SCREEN_LOCK = "Set a screen lock on your phone first"
    }
}
