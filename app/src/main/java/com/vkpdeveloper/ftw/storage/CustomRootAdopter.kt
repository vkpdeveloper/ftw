package com.vkpdeveloper.ftw.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.vkpdeveloper.ftw.applock.AppLock
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.config.BudgetStore
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.MoneyLogRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/**
 * Switches the FTW Root from the internal default to a folder the user picked.
 *
 * Every SAF picker in the app (settings, the money-log prompt, the picker proxy
 * activity) funnels through [adopt] so the same three things always happen in
 * the same order: persist the grant, carry the existing files across, then
 * re-point the config stores.
 */
object CustomRootAdopter {

    private const val TAG = "FtwRootAdopt"

    sealed interface Outcome {
        /**
         * The folder is now the root. [copied] and [failed] describe the move
         * out of internal storage; both are 0 for a user who picks a folder on
         * day one, which is the common case.
         */
        data class Adopted(val copied: Int, val failed: Int) : Outcome

        data class Failed(val message: String) : Outcome
    }

    /**
     * Take persistable permission on [uri] and make it the root.
     *
     * Migration runs *before* [Prefs.moneyLogDirectoryUri] is set, so a failure
     * anywhere leaves the app pointed at the internal root with its files
     * intact rather than at a half-populated folder.
     */
    fun adopt(context: Context, uri: Uri): Outcome {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            context.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (e: SecurityException) {
            Log.e(TAG, "takePersistableUriPermission failed", e)
            return Outcome.Failed("Permission denied for that folder")
        } catch (e: Exception) {
            Log.e(TAG, "takePersistableUriPermission failed", e)
            return Outcome.Failed(e.message ?: "Could not persist permission for that folder")
        }

        val target = DocumentFile.fromTreeUri(context, uri)?.takeIf { it.canWrite() }
            ?: return Outcome.Failed("That folder is not writable")

        val moved = runCatching { FtwRoot.migrateInternalTo(context, target) }
            .getOrElse {
                Log.e(TAG, "Could not migrate the internal root", it)
                return Outcome.Failed(it.message ?: "Could not move your files into that folder")
            }

        Prefs(context).moneyLogDirectoryUri = uri.toString()

        val financeReady = MoneyLogRepository(context).ensureFinanceDirectory()
        if (financeReady.isFailure) {
            // Roll back rather than leave the app writing into a folder it
            // cannot lay out. The migrated copies stay where they are; the
            // internal originals were only deleted on a clean migration, and a
            // repeat adopt will skip files that already made it across.
            Prefs(context).moneyLogDirectoryUri = ""
            val error = financeReady.exceptionOrNull()
            Log.e(TAG, "ensureFinanceDirectory failed", error)
            return Outcome.Failed(error?.message ?: "Could not create the finance folder")
        }

        return Outcome.Adopted(moved.copied, moved.failed)
    }

    /**
     * Re-read `config.json` and `budget.json` from the new root, or seed them
     * if the folder has none, then run [done].
     *
     * If the folder's config.json changes App lock in any way, the rest loads
     * and [activity] asks for the fingerprint before the App lock part applies.
     *
     * The sync runs on its own scope rather than the activity's, so leaving
     * early can't cancel it mid-write; only the question is dropped, which
     * keeps the current App lock settings.
     */
    fun syncStores(activity: FragmentActivity, done: () -> Unit = {}) {
        val appContext = activity.applicationContext
        val sync = scope.async {
            runCatching {
                val loaded = if (AppConfigStore.configFileExists(appContext)) {
                    AppConfigStore.refresh(appContext)
                } else {
                    AppConfigStore.ensureExists(appContext)
                    null
                }
                val pulled = BudgetStore.refresh(appContext)
                if (!pulled) BudgetStore.ensureExists(appContext)
                loaded
            }.onFailure { Log.w(TAG, "Could not sync stores into the new root", it) }.getOrNull()
        }
        activity.lifecycleScope.launch {
            val held = sync.await()?.let { AppConfigStore.heldBackLock(Prefs(appContext), it) }
            if (held == null) return@launch done()
            AppLock.changes(activity).ask(AppLock.APPLY_LOADED, onDenied = done) {
                AppLock.apply(appContext, held)
                done()
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Toast-ready summary of what the adopt did. */
    fun summary(outcome: Outcome.Adopted): String = when {
        outcome.failed > 0 -> "Root set, ${outcome.failed} file(s) couldn't be moved"
        outcome.copied > 0 -> "Root set, ${outcome.copied} file(s) moved"
        else -> "Root set"
    }
}
