package com.vkpdeveloper.ftw.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.openHomeSettings
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.onboarding.OnboardingActivity
import com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import com.vkpdeveloper.ftw.ui.compose.dialogs.MessageDialog
import com.vkpdeveloper.ftw.ui.compose.dialogs.MessageDialogState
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

    /**
     * Ends the grant guard a beat after we're back on screen — late
     * enough to swallow the HOME redelivery that follows a default-
     * launcher grant, early enough that the home button behaves
     * normally again right after.
     */
    private val guardEndRunnable = Runnable { PermissionFlowGuard.end() }

    /** Set from enable(); rendered as a MessageDialog overlay in setContent. */
    private val showAccessibilityDisclosure = mutableStateOf(false)

    override fun onResume() {
        super.onResume()
        view?.removeCallbacks(guardEndRunnable)
        view?.postDelayed(guardEndRunnable, 3_000)
    }

    override fun onDestroyView() {
        view?.removeCallbacks(guardEndRunnable)
        PermissionFlowGuard.end()
        super.onDestroyView()
    }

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
                    // The hub can open the guided spend wizard in place —
                    // no nav round trip, back returns to the hub. When the
                    // fragment was opened directly in spend mode (Finance
                    // section / onboarding handoff), done/back leaves the
                    // fragment as before.
                    var showSpendWizard by remember { mutableStateOf(mode == MODE_SPEND) }
                    val closeWizard: () -> Unit = {
                        if (mode == MODE_SPEND) findNavController().navigateUp()
                        else showSpendWizard = false
                    }
                    if (showSpendWizard && mode != MODE_SPEND) {
                        BackHandler { showSpendWizard = false }
                    }
                    Box {
                        AnimatedContent(
                            targetState = showSpendWizard,
                            label = "setup_content",
                            transitionSpec = {
                                // Same directional slide+fade as settings sub-nav.
                                val dir = if (targetState) 1 else -1
                                val spec = tween<IntOffset>(durationMillis = 200)
                                val fade = tween<Float>(durationMillis = 200)
                                (slideInHorizontally(spec) { w -> dir * w / 6 } + fadeIn(fade)) togetherWith
                                    (slideOutHorizontally(spec) { w -> -dir * w / 6 } + fadeOut(fade))
                            },
                        ) { wizard ->
                            if (wizard) {
                                SpendDetectionSetupScreen(
                                    prefs = prefs,
                                    onEnable = ::enable,
                                    onDone = closeWizard,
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
                                    onOpenSpendWizard = { showSpendWizard = true },
                                )
                            }
                        }

                        if (showAccessibilityDisclosure.value) {
                            MessageDialog(
                                MessageDialogState(
                                    title = "Accessibility access",
                                    message = "FTW uses Android's Accessibility API only for features you turn on: double-tap to lock, lock and screenshot commands from search, and workflows that trigger when an app opens.\n\nIt only notices which app comes to the foreground. It never reads your screen content, collects nothing, and nothing leaves your device.\n\nOn the next screen, choose ftw and turn it on.",
                                    actionLabel = "CONTINUE",
                                    onAction = { enableConfirmed(Capability.ACCESSIBILITY) },
                                    onDismiss = { showAccessibilityDisclosure.value = false },
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    private fun enable(capability: Capability) {
        val ctx = requireContext()
        if (PermissionStatus.isGranted(ctx, prefs, capability)) return

        // Play policy: accessibility needs a prominent disclosure and
        // explicit consent BEFORE we send the user to the system page.
        if (capability == Capability.ACCESSIBILITY) {
            showAccessibilityDisclosure.value = true
            return
        }
        enableConfirmed(capability)
    }

    private fun enableConfirmed(capability: Capability) {
        val ctx = requireContext()

        // Whatever launches next, MainActivity must not pop the nav stack
        // while the user is off granting — see PermissionFlowGuard.
        view?.removeCallbacks(guardEndRunnable)
        PermissionFlowGuard.begin()

        // Capabilities granted via runtime permission dialog.
        val runtime = PermissionStatus.runtimePermissions(capability)
        if (runtime.isNotEmpty()) {
            runtimePermissionLauncher.launch(runtime)
            return
        }

        // Capabilities granted via system settings page. NO_USER_ACTION
        // keeps onUserLeaveHint (and its home-stack pop) from firing.
        when (capability) {
            Capability.DEFAULT_LAUNCHER -> {
                val intent = PermissionStatus.homeRoleIntent(requireActivity())
                    ?.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)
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
                ).addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)
                runCatching { folderLauncher.launch(intent) }
                    .onFailure { startActivity(intent) }
            }
            else -> {
                val intent = PermissionStatus.systemSettingsIntent(ctx, capability)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)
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
