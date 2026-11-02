package com.vkpdeveloper.ftw.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.CapabilityEnabler
import com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SpendTrackerSetupPage
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwPage

/**
 * The guided spend-detection setup, opened straight from onboarding's
 * finance page. Setup itself lives in the Settings view inside home.
 */
class SetupFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val prefs = Prefs(requireContext())
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                FtwPage {
                    CapabilityEnabler(prefs) { enable ->
                        SpendTrackerSetupPage(
                            prefs = prefs,
                            onEnable = enable,
                            onDone = { findNavController().navigateUp() },
                        )
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        PermissionFlowGuard.end()
        super.onDestroyView()
    }

    companion object {
        const val ARG_MODE = "mode"
        const val MODE_SPEND = "spend"
    }
}
