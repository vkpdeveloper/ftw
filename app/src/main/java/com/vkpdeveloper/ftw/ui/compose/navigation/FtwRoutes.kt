package com.vkpdeveloper.ftw.ui.compose.navigation

/**
 * Routes for the Compose NavHost.
 * Mirrors the destinations from the legacy res/navigation/nav_graph.xml.
 */
object FtwRoutes {
    const val HOME = "home"
    const val APP_DRAWER = "app_drawer?flag={flag}&rename={rename}"
    const val APP_DRAWER_BASE = "app_drawer"
    const val SETTINGS = "settings"
    const val WORKFLOW_LIST = "workflow_list"
    const val WORKFLOW_EDITOR = "workflow_editor?workflowId={workflowId}"
    const val WORKFLOW_EDITOR_BASE = "workflow_editor"
    const val HABITS_LIST = "habits_list"
    const val HABIT_EDITOR = "habit_editor?habitId={habitId}"
    const val HABIT_EDITOR_BASE = "habit_editor"

    fun appDrawer(flag: Int, rename: Boolean = false): String =
        "$APP_DRAWER_BASE?flag=$flag&rename=$rename"

    fun workflowEditor(workflowId: String?): String =
        if (workflowId == null) WORKFLOW_EDITOR_BASE
        else "$WORKFLOW_EDITOR_BASE?workflowId=$workflowId"

    fun habitEditor(habitId: String?): String =
        if (habitId == null) HABIT_EDITOR_BASE
        else "$HABIT_EDITOR_BASE?habitId=$habitId"
}

object FtwNavArgs {
    const val FLAG = "flag"
    const val RENAME = "rename"
    const val WORKFLOW_ID = "workflowId"
    const val HABIT_ID = "habitId"
}
