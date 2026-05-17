package com.vkpdeveloper.ftw.ui.compose

import android.os.Bundle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.ui.AppDrawerFragment
import com.vkpdeveloper.ftw.ui.HabitEditorFragment
import com.vkpdeveloper.ftw.ui.HabitsListFragment
import com.vkpdeveloper.ftw.ui.SettingsFragment
import com.vkpdeveloper.ftw.ui.WorkflowEditorFragment
import com.vkpdeveloper.ftw.ui.WorkflowListFragment
import com.vkpdeveloper.ftw.ui.compose.dialogs.MessageDialog
import com.vkpdeveloper.ftw.ui.compose.dialogs.MessageDialogState
import com.vkpdeveloper.ftw.ui.compose.dialogs.MoneyLogDialog
import com.vkpdeveloper.ftw.ui.compose.dialogs.MoneyLogDialogState
import com.vkpdeveloper.ftw.ui.compose.navigation.FtwNavArgs
import com.vkpdeveloper.ftw.ui.compose.navigation.FtwRoutes
import com.vkpdeveloper.ftw.ui.compose.screens.HomeScreen
import com.vkpdeveloper.ftw.ui.compose.screens.LegacyFragmentHost
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

/**
 * Root composable hosting navigation. The first migrated screen is HomeScreen;
 * remaining destinations bridge to legacy fragments via [LegacyFragmentHost]
 * so the app keeps working while screens are migrated one at a time.
 */
@Composable
fun FtwApp(
    viewModel: MainViewModel,
    messageDialogState: MutableState<MessageDialogState?>,
    moneyLogDialogState: MutableState<MoneyLogDialogState?>,
    navController: NavHostController = rememberNavController(),
    onNavControllerReady: (NavHostController) -> Unit = {},
) {
    onNavControllerReady(navController)

    FtwTheme {
        Box(modifier = Modifier.fillMaxSize()) {
            NavHost(
                navController = navController,
                startDestination = FtwRoutes.HOME,
            ) {
                composable(FtwRoutes.HOME) {
                    HomeScreen(
                        viewModel = viewModel,
                        onNavigateToAppDrawer = { flag, rename ->
                            navController.navigate(FtwRoutes.appDrawer(flag, rename))
                        },
                        onNavigateToSettings = {
                            navController.navigate(FtwRoutes.SETTINGS)
                        },
                    )
                }

                composable(
                    route = FtwRoutes.APP_DRAWER,
                    arguments = listOf(
                        navArgument(FtwNavArgs.FLAG) {
                            type = NavType.IntType
                            defaultValue = Constants.FLAG_LAUNCH_APP
                        },
                        navArgument(FtwNavArgs.RENAME) {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                    ),
                ) { backStackEntry ->
                    val flag = backStackEntry.arguments?.getInt(FtwNavArgs.FLAG)
                        ?: Constants.FLAG_LAUNCH_APP
                    val rename = backStackEntry.arguments?.getBoolean(FtwNavArgs.RENAME) ?: false
                    LegacyFragmentHost(
                        fragmentTag = "app_drawer",
                        arguments = Bundle().apply {
                            putInt(Constants.Key.FLAG, flag)
                            putBoolean(Constants.Key.RENAME, rename)
                        },
                        fragmentFactory = { AppDrawerFragment() },
                    )
                }

                composable(FtwRoutes.SETTINGS) {
                    LegacyFragmentHost(
                        fragmentTag = "settings",
                        fragmentFactory = { SettingsFragment() },
                    )
                }

                composable(FtwRoutes.WORKFLOW_LIST) {
                    LegacyFragmentHost(
                        fragmentTag = "workflow_list",
                        fragmentFactory = { WorkflowListFragment() },
                    )
                }

                composable(
                    route = FtwRoutes.WORKFLOW_EDITOR,
                    arguments = listOf(
                        navArgument(FtwNavArgs.WORKFLOW_ID) {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                    ),
                ) { backStackEntry ->
                    val workflowId = backStackEntry.arguments?.getString(FtwNavArgs.WORKFLOW_ID)
                    LegacyFragmentHost(
                        fragmentTag = "workflow_editor_${workflowId.orEmpty()}",
                        arguments = Bundle().apply {
                            workflowId?.let { putString("workflowId", it) }
                        },
                        fragmentFactory = { WorkflowEditorFragment() },
                    )
                }

                composable(FtwRoutes.HABITS_LIST) {
                    LegacyFragmentHost(
                        fragmentTag = "habits_list",
                        fragmentFactory = { HabitsListFragment() },
                    )
                }

                composable(
                    route = FtwRoutes.HABIT_EDITOR,
                    arguments = listOf(
                        navArgument(FtwNavArgs.HABIT_ID) {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                    ),
                ) { backStackEntry ->
                    val habitId = backStackEntry.arguments?.getString(FtwNavArgs.HABIT_ID)
                    LegacyFragmentHost(
                        fragmentTag = "habit_editor_${habitId.orEmpty()}",
                        arguments = Bundle().apply {
                            habitId?.let { putString("habitId", it) }
                        },
                        fragmentFactory = { HabitEditorFragment() },
                    )
                }
            }

            // Dialog overlays
            messageDialogState.value?.let { state -> MessageDialog(state) }
            moneyLogDialogState.value?.let { state -> MoneyLogDialog(state) }
        }
    }
}
