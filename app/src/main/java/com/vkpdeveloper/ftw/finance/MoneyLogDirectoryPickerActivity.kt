package com.vkpdeveloper.ftw.finance

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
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
 * never fire. This activity has no special launchMode, so result delivery
 * works normally.
 */
class MoneyLogDirectoryPickerActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            try {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                }
                startActivityForResult(intent, REQ_PICK)
            } catch (e: Exception) {
                Log.e(TAG, "could not launch picker", e)
                showToast("Could not open folder picker: ${e.message}")
                finish()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        Log.i(TAG, "result code=$resultCode uri=${data?.data}")
        if (requestCode != REQ_PICK) { finish(); return }
        val uri: Uri? = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            showToast("Folder selection canceled")
            finish()
            return
        }
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            contentResolver.takePersistableUriPermission(uri, flags)
        } catch (e: SecurityException) {
            Log.e(TAG, "takePersistableUriPermission failed", e)
            showToast("Permission denied for that folder: ${e.message}")
            finish()
            return
        } catch (e: Exception) {
            Log.e(TAG, "takePersistableUriPermission other ex", e)
            showToast("Could not persist permission: ${e.message}")
            finish()
            return
        }
        MoneyLogRepository(this).ensureFinanceDirectory(uri)
            .onSuccess {
                Prefs(this).moneyLogDirectoryUri = uri.toString()
                showToast("Root set")
                val appCtx = applicationContext
                @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
                GlobalScope.launch {
                    AppConfigStore.ensureExists(appCtx)
                    val pulled = BudgetStore.refresh(appCtx)
                    if (!pulled) BudgetStore.ensureExists(appCtx)
                }
            }
            .onFailure {
                Log.e(TAG, "ensureFinanceDirectory failed", it)
                Prefs(this).moneyLogDirectoryUri = ""
                showToast(it.message ?: "Could not set root")
            }
        finish()
    }

    companion object {
        private const val TAG = "FTW-ROOT"
        private const val REQ_PICK = 4242
    }
}
