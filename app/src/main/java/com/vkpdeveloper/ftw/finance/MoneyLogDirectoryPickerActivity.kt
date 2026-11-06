package com.vkpdeveloper.ftw.finance

import android.os.Bundle
import android.util.Log
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.storage.CustomRootAdopter

/**
 * Standalone (launchMode=standard) activity that launches SAF
 * ACTION_OPEN_DOCUMENT_TREE on behalf of the launcher.
 *
 * Workaround for: MainActivity uses launchMode="singleTask" which on some
 * OEM ROMs (HyperOS / MIUI) drops sub-activity results, so SAF callbacks
 * never fire reliably from there. This activity has no special launchMode,
 * so result delivery works normally.
 */
class MoneyLogDirectoryPickerActivity : FragmentActivity() {

    private val pickFolder = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        Log.i(TAG, "result uri=$uri")
        if (uri == null) {
            showToast("Folder selection canceled")
            finish()
            return@registerForActivityResult
        }
        when (val outcome = CustomRootAdopter.adopt(this, uri)) {
            is CustomRootAdopter.Outcome.Adopted -> {
                showToast(CustomRootAdopter.summary(outcome))
                // Stays open until the sync is done: it may ask for the fingerprint.
                CustomRootAdopter.syncStores(this, done = ::finish)
            }
            is CustomRootAdopter.Outcome.Failed -> {
                Log.e(TAG, "adopt failed: ${outcome.message}")
                showToast(outcome.message)
                finish()
            }
        }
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


    companion object {
        private const val TAG = "FTW-ROOT"
    }
}
