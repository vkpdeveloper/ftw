package com.vkpdeveloper.ftw.finance

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.config.BudgetStore
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.showToast
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch

/**
 * Standalone (launchMode=standard) activity that launches SAF
 * ACTION_OPEN_DOCUMENT_TREE on behalf of the launcher.
 *
 * Workaround for: MainActivity uses launchMode="singleTask" which on some
 * OEM ROMs (HyperOS / MIUI) drops sub-activity results, so SAF callbacks
 * never fire reliably from there. This activity has no special launchMode,
 * so result delivery works normally.
 */
class MoneyLogDirectoryPickerActivity : ComponentActivity() {

    private val pickFolder = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        Log.i(TAG, "result uri=$uri")
        if (uri == null) {
            showToast("Folder selection canceled")
            finish()
            return@registerForActivityResult
        }
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            contentResolver.takePersistableUriPermission(uri, flags)
        } catch (e: SecurityException) {
            Log.e(TAG, "takePersistableUriPermission failed", e)
            showToast("Permission denied for that folder: ${e.message}")
            finish()
            return@registerForActivityResult
        } catch (e: Exception) {
            Log.e(TAG, "takePersistableUriPermission other ex", e)
            showToast("Could not persist permission: ${e.message}")
            finish()
            return@registerForActivityResult
        }
        MoneyLogRepository(this).ensureFinanceDirectory(uri)
            .onSuccess { onFolderReady(uri) }
            .onFailure {
                Log.e(TAG, "ensureFinanceDirectory failed", it)
                Prefs(this).moneyLogDirectoryUri = ""
                showToast(it.message ?: "Could not set root")
            }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        try {
            // null hint = let user pick any tree. SAF flags are attached
            // automatically by the OpenDocumentTree contract.
            pickFolder.launch(null)
        } catch (e: Exception) {
            Log.e(TAG, "could not launch picker", e)
            showToast("Could not open folder picker: ${e.message}")
            finish()
        }
    }

    private fun onFolderReady(uri: Uri) {
        Prefs(this).moneyLogDirectoryUri = uri.toString()
        showToast("Root set")
        val appCtx = applicationContext
        @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        GlobalScope.launch {
            if (AppConfigStore.configFileExists(appCtx)) {
                AppConfigStore.refresh(appCtx)
            } else {
                AppConfigStore.ensureExists(appCtx)
            }
            val pulled = BudgetStore.refresh(appCtx)
            if (!pulled) BudgetStore.ensureExists(appCtx)
        }
    }

    companion object {
        private const val TAG = "FTW-ROOT"
    }
}
