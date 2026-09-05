package com.vkpdeveloper.ftw.chatgpt.tools

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.os.Process
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.AppAliasController
import com.vkpdeveloper.ftw.helper.AppIndex
import com.vkpdeveloper.ftw.helper.DeepModeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object AppLaunchTools {
    suspend fun execute(context: Context, args: JSONObject, canLaunch: () -> Boolean): JSONObject {
        ToolInput.requireOnlyKeys(args, "query", "profile")
        val query = args.requiredString("query", maxLength = 80)
        val profile = args.optionalString("profile", maxLength = 8)
        if (profile != null && profile !in listOf("personal", "work")) {
            throw ToolInputException("invalid_arguments", "Choose the personal or work profile.")
        }
        val prefs = Prefs(context)
        AppAliasController.ensureLoaded(context)
        AppIndex.apps(context, prefs, includeRegularApps = true, includeHiddenApps = false)
        val matches =
            AppIndex.snapshot().filter { indexed ->
                val app = indexed.model
                val personal = app.user == Process.myUserHandle()
                (profile == null || (profile == "personal") == personal) &&
                    AppIndex.matchScore(indexed, query) > 0
            }
        val exact = matches.filter { AppIndex.matchScore(it, query) == 100 }
        val candidates = exact.ifEmpty { matches }
        if (candidates.isEmpty())
            throw ToolInputException(
                "app_not_found",
                "Couldn't find an available app named $query.",
            )
        if (candidates.any { "${it.model.appPackage}|${it.model.user}" in prefs.hiddenApps }) {
            throw ToolInputException(
                "app_unavailable",
                "Open hidden apps through FTW's hidden-app flow.",
            )
        }
        if (candidates.size > 1) {
            val choices =
                candidates.take(4).joinToString(" or ") {
                    "${it.model.appLabel.take(40)} (${if (it.model.user == Process.myUserHandle()) "personal" else "work"})"
                }
            throw ToolInputException("app_ambiguous", "Which app: $choices?")
        }
        val app = candidates.single().model
        return launch(context, app, canLaunch)
    }

    suspend fun launch(context: Context, app: AppModel, canLaunch: () -> Boolean): JSONObject {
        val prefs = Prefs(context)
        return withContext(Dispatchers.Main.immediate) {
            // Recheck after indexing so dismissal or a mode change cannot race the launch.
            if (!canLaunch())
                throw ToolInputException("assistant_closed", "Assistant closed. No app was opened.")
            if ("${app.appPackage}|${app.user}" in prefs.hiddenApps) {
                throw ToolInputException(
                    "app_unavailable",
                    "Open hidden apps through FTW's hidden-app flow.",
                )
            }
            if (DeepModeManager.isActive(context) && DeepModeManager.isBlockedApp(app.appPackage)) {
                throw ToolInputException(
                    "app_blocked",
                    "That app is blocked while deep mode is on.",
                )
            }
            val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
            val component =
                app.activityClassName?.let { ComponentName(app.appPackage, it) }
                    ?: throw ToolInputException(
                        "app_unavailable",
                        "That app is not available to open.",
                    )
            try {
                launcher.startMainActivity(component, app.user, null, null)
            } catch (_: RuntimeException) {
                throw ToolInputException(
                    "app_unavailable",
                    "Couldn't open ${app.appLabel.take(80)}. Check that the app and profile are available.",
                )
            }
            JSONObject()
                .put("message", "Opening ${app.appLabel.take(80)}.")
                .put("package", app.appPackage)
        }
    }
}
