package com.vkpdeveloper.ftw.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.openHomeSettings
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.onboarding.OnboardingActivity
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import com.vkpdeveloper.ftw.ui.compose.screens.SetupScreen
import com.vkpdeveloper.ftw.ui.compose.screens.SpendDetectionSetupScreen
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

/**
 * Hosts the Settings → System → Setup hub. Owns the
 * ActivityResultContract launchers that the Compose UI calls into to
 * enable individual capabilities.
 */
class SetupFragment : Fragment() {

    private lateinit var prefs: Prefs

    private val runtimePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results.values.all { it }
        if (!granted) requireContext().showToast("Permission denied")
    }

    private val systemSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        // Result is irrelevant: status is read by the Compose screen
        // when the fragment resumes. No-op here.
    }

    private val folderLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        // The MoneyLogDirectoryPickerActivity proxy persists the URI
        // itself and finishes; we don't get a typed result. Resume will
        // refresh the row state from prefs.
        if (result.resultCode != Activity.RESULT_OK && result.resultCode != Activity.RESULT_CANCELED) {
            requireContext().showToast("Folder selection failed")
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        prefs = Prefs(requireContext())
        val mode = arguments?.getString(ARG_MODE)
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                FtwTheme {
                    if (mode == MODE_SPEND) {
                        SpendDetectionSetupScreen(
                            prefs = prefs,
                            onEnable = ::enable,
                            onDone = { findNavController().navigateUp() },
                        )
                    } else {
                        SetupScreen(
                            prefs = prefs,
                            onEnable = ::enable,
                            onRerunOnboarding = {
                                prefs.onboardingDone = false
                                prefs.onboardingStep = 0
                                OnboardingActivity.start(requireContext())
                                requireActivity().finish()
                            },
                        )
                    }
                }
            }
        }
    }

    private fun enable(capability: Capability) {
        val ctx = requireContext()
        if (PermissionStatus.isGranted(ctx, prefs, capability)) return

        // Capabilities granted via runtime permission dialog.
        val runtime = PermissionStatus.runtimePermissions(capability)
        if (runtime.isNotEmpty()) {
            runtimePermissionLauncher.launch(runtime)
            return
        }

        // Capabilities granted via system settings page.
        when (capability) {
            Capability.DEFAULT_LAUNCHER -> {
                val intent = PermissionStatus.homeRoleIntent(requireActivity())
                if (intent != null) {
                    runCatching { systemSettingsLauncher.launch(intent) }
                        .onFailure { ctx.openHomeSettings() }
                } else {
                    ctx.openHomeSettings()
                }
            }
            Capability.FINANCE_FOLDER -> {
                val intent = Intent(
                    requireContext(),
                    com.vkpdeveloper.ftw.finance.MoneyLogDirectoryPickerActivity::class.java,
                )
                runCatching { folderLauncher.launch(intent) }
                    .onFailure { startActivity(intent) }
            }
            else -> {
                val intent = PermissionStatus.systemSettingsIntent(ctx, capability)
                if (intent != null) {
                    runCatching { systemSettingsLauncher.launch(intent) }
                        .onFailure { startActivity(intent) }
                } else {
                    ctx.showToast("Not available on this device")
                }
            }
        }
    }

    companion object {
        const val ARG_MODE = "mode"
        const val MODE_SPEND = "spend"
    }
}
