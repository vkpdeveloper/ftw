package com.vkpdeveloper.ftw.ui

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
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.ui.compose.screens.HomeScreen
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

/**
 * Compose-based home fragment. Hosts the [HomeScreen] composable inside
 * a [ComposeView] and forwards navigation actions to the existing fragment
 * navigation graph.
 */
class HomeFragment : Fragment() {

    private val viewModel: MainViewModel by activityViewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            FtwTheme {
                HomeScreen(
                    viewModel = viewModel,
                    onNavigateToAppDrawer = { flag, rename ->
                        showAppList(flag, rename)
                    },
                    onNavigateToSettings = {
                        runCatching {
                            findNavController().navigate(R.id.action_mainFragment_to_settingsFragment)
                        }
                    },
                )
            }
        }
    }

    private fun showAppList(flag: Int, rename: Boolean) {
        viewModel.getAppList(includeHiddenApps = rename)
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
