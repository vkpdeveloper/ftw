package com.vkpdeveloper.ftw.agentic.triggers

import android.content.Context
import com.vkpdeveloper.ftw.agentic.WorkflowEngine
import com.vkpdeveloper.ftw.agentic.WorkflowRegistry
import com.vkpdeveloper.ftw.agentic.WorkflowTrigger

/**
 * Observes foreground-app changes (fed by the accessibility service) and
 * fires AppLaunched / AppClosed workflows. Tracks the previous foreground
 * package so we can synthesise an AppClosed event when the foreground
 * shifts.
 */
object AppLaunchObserver {

    @Volatile private var lastForegroundPackage: String? = null

    /** Called by [com.vkpdeveloper.ftw.helper.MyAccessibilityService] for every window-state change. */
    fun onForegroundChanged(context: Context, packageName: String) {
        if (packageName.isBlank()) return
        if (packageName == lastForegroundPackage) return

        val prev = lastForegroundPackage
        lastForegroundPackage = packageName

        if (prev != null && prev != context.packageName) {
            WorkflowRegistry.workflowsFor {
                val t = it.trigger
                t is WorkflowTrigger.AppClosed && t.packageName == prev
            }.forEach { WorkflowEngine.run(context, it) }
        }
        // Don't fire AppLaunched for FTW itself.
        if (packageName == context.packageName) return
        WorkflowRegistry.workflowsFor {
            val t = it.trigger
            t is WorkflowTrigger.AppLaunched && t.packageName == packageName
        }.forEach { WorkflowEngine.run(context, it) }
    }
}
