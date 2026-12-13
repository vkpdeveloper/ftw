package com.vkpdeveloper.ftw.ui

import androidx.compose.runtime.remember
import androidx.compose.runtime.movableContentOf
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import com.vkpdeveloper.ftw.ui.compose.glass.GlassScaffold
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.assistant.DockHandoff
import com.vkpdeveloper.ftw.chatgpt.ChatGptFragment
import com.vkpdeveloper.ftw.chatgpt.ChatGptViewModel
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsScreen
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.SystemCommandHelper
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.ui.compose.screens.HomeScreen
import com.vkpdeveloper.ftw.ui.compose.screens.home.DoubleTapLockHint
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

/**
 * Compose-based home fragment. Hosts the [HomeScreen] composable inside
 * a [ComposeView] and forwards navigation actions to the existing fragment
 * navigation graph.
 */
class HomeFragment : Fragment() {

    private val viewModel: MainViewModel by activityViewModels()
    private val chatGptViewModel: ChatGptViewModel by activityViewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            // Movable, so switching Paper and Glass keeps home where it was (Settings stays open).
            val home = remember {
                movableContentOf {
                HomeScreen(
                    viewModel = viewModel,
                    onNavigateToAppDrawer = { flag, rename ->
                        showAppList(flag, rename)
                    },
                    onDoubleTapToLock = ::lockOnDoubleTapIfEnabled,
                    settings = { insets, showTour ->
                        SettingsScreen(
                            viewModel = viewModel,
                            chatGptViewModel = chatGptViewModel,
                            insets = insets,
                            onShowTour = showTour,
                            onOpenChat = { ChatGptFragment.open(findNavController()) },
                            onMeetYourBot = { ChatGptFragment.open(findNavController(), meetYourBot = true) },
                        )
                    },
                )
                }
            }
            FtwTheme(darkTheme = true) {
                // Glass: every home view sits on one scrim over the wallpaper, which stays sharp
                // on home; HomeScreen blurs it while a page or sheet is open. Paper: as before.
                if (isGlass) GlassScaffold(Modifier.fillMaxSize(), blur = false) { home() } else home()
                DoubleTapLockHint.Host()
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        DockHandoff.homePage = true
    }

    override fun onDestroyView() {
        DockHandoff.homePage = false
        super.onDestroyView()
    }

    override fun onStart() {
        super.onStart()
        DockHandoff.homeStarted = true
    }

    override fun onStop() {
        DockHandoff.homeStarted = false
        DockHandoff.homeStoppedAt = android.os.SystemClock.elapsedRealtime()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // No refreshHome here: leaving Settings, a config pull and every home
        // edit already bump it, and a bump re-reads every pref on home.
        viewModel.isFtwDefault()
    }

    private fun lockOnDoubleTapIfEnabled() {
        val context = context ?: return
        if (!isResumed || !requireActivity().hasWindowFocus()) return
        if (findNavController().currentDestination?.id != R.id.mainFragment) return

        val enabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            isAccessServiceEnabled(context)
        } else {
            Prefs(context).lockModeOn
        }
        if (enabled) {
            com.vkpdeveloper.ftw.analytics.Analytics.use(context, com.vkpdeveloper.ftw.analytics.Analytics.Feature.DOUBLE_TAP_LOCK, com.vkpdeveloper.ftw.analytics.Analytics.Source.HOME)
            SystemCommandHelper.lockScreen(context)
        } else {
            DoubleTapLockHint.onDoubleTapWhileOff(context)
        }
    }

    private fun showAppList(flag: Int, rename: Boolean) {
        viewModel.getAppList()
        try {
            findNavController().navigate(
                R.id.action_mainFragment_to_appListFragment,
                bundleOf(
                    Constants.Key.FLAG to flag,
                    Constants.Key.RENAME to rename,
                ),
            )
        } catch (e: Exception) {
            findNavController().navigate(
                R.id.appListFragment,
                bundleOf(
                    Constants.Key.FLAG to flag,
                    Constants.Key.RENAME to rename,
                ),
            )
            e.printStackTrace()
        }
    }
}
