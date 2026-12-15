package com.vkpdeveloper.ftw.link

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.vkpdeveloper.ftw.assistant.AssistantHandoff
import kotlinx.coroutines.launch

/**
 * [LinkRelayAuth.REDIRECT]: the browser back from signing in to the relay.
 * Finishes the sign-in off the main thread and goes back to Settings >
 * Computers, which shows the account once it is in.
 */
class RelayAuthActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        val app = applicationContext
        if (uri != null) {
            Link.scope.launch {
                if (runCatching { LinkRelayAuth.finish(app, uri) }.getOrDefault(false)) {
                    LinkRelay.sync(app)
                    Link.featuresChanged()
                } else {
                    Handler(Looper.getMainLooper()).post { Toast.makeText(app, "Could not sign in to the relay", Toast.LENGTH_SHORT).show() }
                }
            }
        }
        runCatching { startActivity(AssistantHandoff.intent(this, AssistantHandoff.COMPUTERS_SETTINGS)) }
        finish()
    }
}
