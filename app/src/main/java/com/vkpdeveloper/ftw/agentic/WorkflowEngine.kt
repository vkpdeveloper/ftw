package com.vkpdeveloper.ftw.agentic

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.vkpdeveloper.ftw.helper.SystemCommandHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Executes a [Workflow]'s action list sequentially on a coroutine. UI bits
 * (Toast, startActivity) bounce to the main thread. Action launches use
 * [Intent.FLAG_ACTIVITY_NEW_TASK] because the engine has no Activity stack.
 *
 * Depth-limits nested RunWorkflow chains to prevent cycles.
 */
object WorkflowEngine {

    private const val TAG = "WorkflowEngine"
    private const val MAX_DEPTH = 4

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())

    fun run(context: Context, workflow: Workflow) {
        if (!workflow.enabled) {
            Log.d(TAG, "Skip disabled workflow ${workflow.name}")
            return
        }
        Log.i(TAG, "Run workflow ${workflow.name} (${workflow.id})")
        val appContext = context.applicationContext
        scope.launch { execute(appContext, workflow, depth = 0) }
    }

    private suspend fun execute(context: Context, workflow: Workflow, depth: Int) {
        if (depth > MAX_DEPTH) {
            Log.w(TAG, "Max workflow depth exceeded at ${workflow.name}")
            return
        }
        for (action in workflow.actions) {
            try {
                perform(context, action, depth)
            } catch (t: Throwable) {
                Log.w(TAG, "Action $action failed in ${workflow.name}", t)
            }
        }
    }

    private suspend fun perform(context: Context, action: WorkflowAction, depth: Int) {
        when (action) {
            is WorkflowAction.LaunchApp -> launchApp(context, action.packageName, action.activityClassName)
            is WorkflowAction.OpenUrl -> openUri(context, action.uri)
            is WorkflowAction.SystemCommand -> withContext(Dispatchers.Main) {
                SystemCommandHelper.perform(context, action.id)
            }
            is WorkflowAction.Delay -> if (action.millis > 0) delay(action.millis)
            is WorkflowAction.RunWorkflow -> {
                val target = WorkflowRegistry.byId(context, action.workflowId) ?: return
                execute(context, target, depth + 1)
            }
            is WorkflowAction.Dial -> openIntent(context, Intent(Intent.ACTION_DIAL, Uri.parse("tel:${action.phone}")))
            is WorkflowAction.Sms -> {
                val uri = Uri.parse("sms:${action.phone}")
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    if (action.body.isNotBlank()) putExtra("sms_body", action.body)
                }
                openIntent(context, intent)
            }
            is WorkflowAction.Toast -> main.post {
                Toast.makeText(context, action.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun launchApp(context: Context, pkg: String, className: String) {
        val intent: Intent? = if (className.isNotBlank()) {
            Intent(Intent.ACTION_MAIN).apply {
                setClassName(pkg, className)
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
        } else {
            context.packageManager.getLaunchIntentForPackage(pkg)
        }
        if (intent == null) {
            Log.w(TAG, "No launch intent for $pkg")
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        openIntent(context, intent)
    }

    private fun openUri(context: Context, uriString: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uriString))
        openIntent(context, intent)
    }

    private fun openIntent(context: Context, intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start $intent", e)
        }
    }
}
