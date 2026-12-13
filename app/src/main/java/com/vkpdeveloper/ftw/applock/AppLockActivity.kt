package com.vkpdeveloper.ftw.applock

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.UserHandle
import android.view.WindowManager
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.goHome
import com.vkpdeveloper.ftw.helper.openAppMain
import com.vkpdeveloper.ftw.helper.userForSerial
import com.vkpdeveloper.ftw.helper.userSerial
import com.vkpdeveloper.ftw.pausedapps.PausedAppActivity
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.theme.FtwStyleController
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import com.vkpdeveloper.ftw.ui.compose.glass.GlassScaffold
import com.vkpdeveloper.ftw.ui.compose.glass.glassDark
import com.vkpdeveloper.ftw.onboarding.GlassCapsuleButton
import com.vkpdeveloper.ftw.link.ScreenMirror
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.graphicsLayer

/**
 * The lock screen for a locked app. Raised from the drawer before the app
 * opens, and by the accessibility service over a locked app that surfaced
 * any other way (recents, a notification, a share sheet, another app).
 *
 * The prompt opens on its own. Unlocking either reveals the app underneath
 * (service) or opens it (drawer), passing through the paused-app gate on the
 * way. Backing out goes home, so the app is never left showing.
 */
class AppLockActivity : AppCompatActivity() {

    private var targetPackage = ""
    private var label by mutableStateOf("")
    private var userSerial = -1L
    private var className: String? = null
    private var openAfter = false

    private lateinit var prompt: BiometricPrompt
    private var promptShowing = false
    private var unlocked = false

    override fun attachBaseContext(context: Context) {
        val newConfig = Configuration(context.resources.configuration)
        newConfig.fontScale *= Prefs(context).textSizeScale
        applyOverrideConfiguration(newConfig)
        super.attachBaseContext(context)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keeps the lock screen out of screenshots and recents thumbnails.
        if (!AppLock.recordable(this)) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(false)
        if (!readIntent(intent)) {
            finish()
            return
        }
        // The launcher may not have run yet when the service raises this.
        val prefs = Prefs(this)
        FtwFontController.init(prefs)
        FtwInkController.init(prefs)
        FtwStyleController.init(prefs)

        prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), callback)
        onBackPressedDispatcher.addCallback(this) { leave() }
        val hint = if (AppLock.hasFingerprint(this)) "Touch the sensor" else "Tap to unlock"

        setContent {
            if (isGlass) {
                FtwTheme(darkTheme = isSystemInDarkTheme()) {
                    GlassAppLockScreen(label = label, hint = hint, onUnlock = ::showPrompt)
                }
            } else {
                FtwTheme(darkTheme = true) {
                    AppLockScreen(label = label, hint = hint, onUnlock = ::showPrompt)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val previous = targetPackage
        if (!readIntent(intent)) return
        // Another locked app took over this screen; its own prompt opens on resume.
        if (targetPackage != previous && promptShowing) {
            prompt.cancelAuthentication()
            promptShowing = false
        }
    }

    override fun onResume() {
        super.onResume()
        // Posted so the window is up before the prompt asks for it. Behind the
        // keyguard (raised at screen off) this waits until the phone is unlocked.
        window.decorView.post {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) showPrompt()
        }
    }

    // This window is secure, so a screen share shows it black; the computer says why.
    override fun onStart() {
        super.onStart()
        if (!AppLock.recordable(this)) ScreenMirror.appLockShowing(true)
    }

    override fun onStop() {
        ScreenMirror.appLockShowing(false)
        super.onStop()
    }

    private fun readIntent(intent: Intent): Boolean {
        val pkg = intent.getStringExtra(EXTRA_PACKAGE)
        if (pkg.isNullOrBlank()) return false
        targetPackage = pkg
        label = intent.getStringExtra(EXTRA_LABEL)?.takeIf { it.isNotBlank() } ?: pkg
        userSerial = intent.getLongExtra(EXTRA_USER_SERIAL, -1L)
        className = intent.getStringExtra(EXTRA_CLASS_NAME)
        openAfter = intent.getBooleanExtra(EXTRA_OPEN_AFTER, false)
        return true
    }

    private fun showPrompt() {
        if (promptShowing || unlocked) return
        promptShowing = true
        prompt.authenticate(AppLock.promptInfo("Unlock $label"))
    }

    private val callback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
            promptShowing = false
            onUnlocked()
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
            promptShowing = false
            when (errorCode) {
                BiometricPrompt.ERROR_USER_CANCELED, BiometricPrompt.ERROR_NEGATIVE_BUTTON -> leave()
                // Opens only if the screen lock itself was removed since this
                // was raised: then there is nothing left to check against.
                BiometricPrompt.ERROR_NO_BIOMETRICS,
                BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
                BiometricPrompt.ERROR_HW_NOT_PRESENT,
                -> if (!AppLock.hasScreenLock(this@AppLockActivity)) onUnlocked()
                // Cancelled by the system (screen off, another app in front),
                // lockout or timeout: stay locked; the button asks again.
                else -> Unit
            }
        }
    }

    private fun onUnlocked() {
        unlocked = true
        AppLock.sessions.unlocked(targetPackage)
        // Lock first, then the pause: an unlocked app that is paused still waits.
        val paused = PausedAppsStore(this)
        when {
            !paused.isAllowed(targetPackage) -> startActivity(
                PausedAppActivity.intent(this, targetPackage, label, userForSerial(userSerial), fromService = !openAfter),
            )
            openAfter -> openAppMain(targetPackage, userSerial, className)
        }
        finish()
    }

    private fun leave() {
        goHome()
        finish()
    }

    companion object {
        private const val EXTRA_PACKAGE = "package"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_USER_SERIAL = "user_serial"
        private const val EXTRA_CLASS_NAME = "class_name"
        private const val EXTRA_OPEN_AFTER = "open_after"

        /**
         * [openAfter] is for the drawer, where the app isn't open yet. The
         * service raises this over an app already in front, so it leaves it false.
         */
        fun intent(
            context: Context,
            packageName: String,
            label: String?,
            user: UserHandle?,
            className: String? = null,
            openAfter: Boolean,
        ): Intent = Intent(context, AppLockActivity::class.java)
            .putExtra(EXTRA_PACKAGE, packageName)
            .putExtra(EXTRA_LABEL, label)
            .putExtra(EXTRA_USER_SERIAL, context.userSerial(user))
            .putExtra(EXTRA_CLASS_NAME, className)
            .putExtra(EXTRA_OPEN_AFTER, openAfter)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION,
            )

        /**
         * Windows of this screen and of the prompt it opens. They sit on top
         * of a locked app without the user leaving it, so the service doesn't
         * count them as a new app in front.
         */
        fun covers(className: CharSequence?): Boolean {
            val name = className?.toString() ?: return false
            return name == AppLockActivity::class.java.name || name.startsWith("androidx.biometric.")
        }
    }
}

@Composable
private fun AppLockScreen(label: String, hint: String, onUnlock: () -> Unit) {
    val ink = FtwTheme.colors.primary
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FtwText(
                text = "$label is locked",
                style = FtwTheme.typography.textLarge.copy(fontWeight = FtwTheme.typography.appName.fontWeight),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(56.dp))
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, ink.copy(alpha = 0.4f), CircleShape)
                    .clickable(onClickLabel = "Unlock", role = Role.Button, onClick = onUnlock),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_fingerprint),
                    contentDescription = "Unlock",
                    tint = ink,
                    modifier = Modifier.size(38.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            FtwText(text = hint, style = FtwTheme.typography.textSmall, color = ink.copy(alpha = 0.45f))
        }
    }
}

/**
 * Glass take on the lock screen: the name on the backdrop, and the unlock
 * button as a glass capsule that swells on press. Follows the system's
 * light or dark, since glass is drawn for it. No wallpaper here: the window
 * stays opaque so the locked app is covered from the first frame.
 */
@Composable
private fun GlassAppLockScreen(label: String, hint: String, onUnlock: () -> Unit) {
    val ink = FtwTheme.colors.primary
    // Springs up into place once, when the screen opens.
    var risen by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { risen = true }
    val rise by animateFloatAsState(
        targetValue = if (risen) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMediumLow),
        label = "lockRise",
    )
    val base = if (glassDark()) Color(0xFF07080C) else Color(0xFFEDEFF4)
    GlassScaffold(Modifier.fillMaxSize().background(base), blur = false) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 24.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    translationY = (1f - rise) * 48.dp.toPx()
                    val scale = 0.94f + 0.06f * rise
                    scaleX = scale
                    scaleY = scale
                    alpha = rise.coerceIn(0f, 1f)
                }
                // No card: the words sit on the backdrop and the Unlock capsule is the glass.
                .padding(horizontal = 24.dp, vertical = 36.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FtwText(
                text = "$label is locked",
                style = FtwTheme.typography.textLarge.copy(fontWeight = FtwTheme.typography.appName.fontWeight),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(36.dp))
            GlassCapsuleButton(
                label = "Unlock",
                onClick = onUnlock,
                modifier = Modifier.fillMaxWidth(),
                height = 60.dp,
                prominent = true,
                leading = {
                    Icon(
                        painter = painterResource(R.drawable.ic_fingerprint),
                        contentDescription = null,
                        tint = ink,
                        modifier = Modifier.size(24.dp),
                    )
                },
            )
            Spacer(Modifier.height(14.dp))
            FtwText(text = hint, style = FtwTheme.typography.textSmall, color = ink.copy(alpha = 0.55f))
        }
    }
}
