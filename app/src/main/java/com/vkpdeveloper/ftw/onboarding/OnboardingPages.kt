package com.vkpdeveloper.ftw.onboarding

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay

/**
 * The seven onboarding pages plus the shared reveal/line helpers. All copy
 * lives here. Pages are pure content — step logic, CTAs, and system
 * intents stay in [OnboardingScreen] / [OnboardingActivity].
 */

/**
 * Fade + 8dp rise for one line of a page, delayed by its index so lines
 * land one after another (70ms apart) once the 200ms page slide is done.
 * Space is always reserved (graphicsLayer, not AnimatedVisibility) so
 * the layout never jumps. CTAs stay active immediately — this is
 * cosmetic only.
 */
@Composable
fun StaggeredReveal(
    index: Int,
    reduceMotion: Boolean,
    content: @Composable () -> Unit,
) {
    if (reduceMotion) {
        content()
        return
    }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(200L + index * 70L)
        shown = true
    }
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(220),
        label = "stagger_alpha",
    )
    val rise by animateFloatAsState(
        targetValue = if (shown) 0f else 1f,
        animationSpec = tween(220, easing = LinearOutSlowInEasing),
        label = "stagger_rise",
    )
    Box(
        Modifier.graphicsLayer {
            this.alpha = alpha
            translationY = 8.dp.toPx() * rise
        },
    ) {
        content()
    }
}

/** "✓ …" confirmation that slides in once a grant lands. */
@Composable
fun GrantedLine(visible: Boolean, text: String) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 4 },
    ) {
        Column {
            Spacer(Modifier.height(24.dp))
            FtwText(
                text = text,
                style = FtwTheme.typography.textSmallBold,
            )
        }
    }
}

@Composable
fun GestureLine(action: String, description: String) {
    Column(Modifier.padding(vertical = 6.dp)) {
        FtwText(
            text = action,
            style = FtwTheme.typography.textSmallBold,
        )
        FtwText(
            text = description,
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans80,
        )
    }
}

// ── Page 0 ──

@Composable
fun HelloPage(reduceMotion: Boolean) {
    Column {
        StaggeredReveal(0, reduceMotion) {
            FtwText(
                text = "Hello.",
                style = FtwTheme.typography.textLarge,
            )
        }
        Spacer(Modifier.height(16.dp))
        StaggeredReveal(1, reduceMotion) {
            FtwText(
                text = "FTW is a quiet launcher.",
                style = FtwTheme.typography.textMedium,
            )
        }
        Spacer(Modifier.height(8.dp))
        StaggeredReveal(2, reduceMotion) {
            FtwText(
                text = "Just text. No icons, no ads, no feed begging for your attention. Your phone is about to say a lot less.",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
            )
        }
        Spacer(Modifier.height(16.dp))
        StaggeredReveal(3, reduceMotion) {
            FtwText(
                text = "Setup takes about forty seconds. We counted.",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans50,
            )
        }
    }
}

// ── Page 1 ──

@Composable
fun SearchDemoPage(reduceMotion: Boolean) {
    Column {
        StaggeredReveal(0, reduceMotion) {
            FtwText(
                text = "Type. It figures it out.",
                style = FtwTheme.typography.textLarge,
            )
        }
        Spacer(Modifier.height(20.dp))
        StaggeredReveal(1, reduceMotion) {
            OnboardingDemoSearch(reduceMotion = reduceMotion)
        }
        Spacer(Modifier.height(20.dp))
        StaggeredReveal(2, reduceMotion) {
            FtwText(
                text = "The app drawer is also a calculator, a currency desk, a world clock, and a command line. It learns which app you mean. All of it happens on the phone — nothing leaves.",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
            )
        }
    }
}

// ── Page 2 ──

@Composable
fun DefaultHomePage(isDefaultLauncher: Boolean, reduceMotion: Boolean) {
    Column {
        StaggeredReveal(0, reduceMotion) {
            FtwText(
                text = "Make it home.",
                style = FtwTheme.typography.textLarge,
            )
        }
        Spacer(Modifier.height(16.dp))
        StaggeredReveal(1, reduceMotion) {
            FtwText(
                text = "Android needs to know who answers the home button. Right now that's someone louder. You can switch back anytime in system Settings — no hard feelings.",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
            )
        }
        GrantedLine(visible = isDefaultLauncher, text = "✓ It's official.")
    }
}

// ── Page 3 ──

@Composable
fun FolderPage(isFolderSet: Boolean, reduceMotion: Boolean) {
    Column {
        StaggeredReveal(0, reduceMotion) {
            FtwText(
                text = "One folder. Yours.",
                style = FtwTheme.typography.textLarge,
            )
        }
        Spacer(Modifier.height(16.dp))
        StaggeredReveal(1, reduceMotion) {
            FtwText(
                text = "Your settings live in a plain config.json inside a folder you pick. Sync it with Syncthing, Dropbox, git — or nothing at all. We couldn't read it from a server even if we wanted to. There isn't one.",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
            )
        }
        GrantedLine(visible = isFolderSet, text = "✓ Folder set.")
    }
}

// ── Page 4 ──

/**
 * Offer to pull an earlier install back from Google Drive.
 *
 * Sits immediately after the folder page on purpose: a restore writes
 * `config.json`, finance files and logs into the FTW Root, so the root has to
 * exist and be writable before it can run.
 */
@Composable
fun RestorePage(state: RestoreUiState, reduceMotion: Boolean) {
    Column {
        StaggeredReveal(0, reduceMotion) {
            FtwText(
                text = "Been here before?",
                style = FtwTheme.typography.textLarge,
            )
        }
        Spacer(Modifier.height(16.dp))
        StaggeredReveal(1, reduceMotion) {
            FtwText(
                text = "If you've used FTW on another phone, your habits, tasks, spends and " +
                    "settings are probably still sitting in your Google Drive. Pull them " +
                    "back and carry on where you left off.",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
            )
        }
        if (state.message.isNotBlank()) {
            Spacer(Modifier.height(20.dp))
            StaggeredReveal(2, reduceMotion) {
                FtwText(
                    text = state.message,
                    style = FtwTheme.typography.textSmall,
                    color = FtwTheme.colors.primaryTrans80,
                )
            }
        }
        GrantedLine(visible = state.isDone, text = "✓ ${state.doneSummary}")
    }
}

/** What the restore page is currently showing. Owned by [OnboardingActivity]. */
data class RestoreUiState(
    val isDone: Boolean = false,
    val busy: Boolean = false,
    val message: String = "",
    val doneSummary: String = "Restored.",
)

// ── Page 5 ──

@Composable
fun FinanceTeasePage(reduceMotion: Boolean) {
    Column {
        StaggeredReveal(0, reduceMotion) {
            FtwText(
                text = "It counts your money.",
                style = FtwTheme.typography.textLarge,
            )
        }
        Spacer(Modifier.height(20.dp))
        StaggeredReveal(1, reduceMotion) {
            OnboardingDemoFinance(reduceMotion = reduceMotion)
        }
        Spacer(Modifier.height(20.dp))
        StaggeredReveal(2, reduceMotion) {
            FtwText(
                text = "Bank SMS and notifications become logged spends — amount, merchant, one tap to file it. Weekly files land in your folder. Budgets sulk quietly when you overshoot.",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
            )
        }
        Spacer(Modifier.height(12.dp))
        StaggeredReveal(3, reduceMotion) {
            FtwText(
                text = "This needs a few extra permissions, so we won't ask now.",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans50,
            )
        }
    }
}

// ── Page 6 ──

@Composable
fun GesturesPage(wantsSpendSetup: Boolean, reduceMotion: Boolean) {
    Column {
        StaggeredReveal(0, reduceMotion) {
            FtwText(
                text = "Drive it.",
                style = FtwTheme.typography.textLarge,
            )
        }
        Spacer(Modifier.height(20.dp))
        StaggeredReveal(1, reduceMotion) { GestureLine("Swipe up", "App drawer + universal search") }
        StaggeredReveal(2, reduceMotion) { GestureLine("Swipe down", "Notifications") }
        StaggeredReveal(3, reduceMotion) { GestureLine("Long-press home", "Settings") }
        StaggeredReveal(4, reduceMotion) { GestureLine("Long-press a slot", "Put an app there") }
        StaggeredReveal(5, reduceMotion) { GestureLine("Type anything", "Apps, contacts, math, money, commands") }
        Spacer(Modifier.height(20.dp))
        StaggeredReveal(6, reduceMotion) {
            FtwText(
                text = "Six fonts, fifteen inks, zero wallpaper drama — Settings → Appearance, whenever you're ready.",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
            )
        }
        Spacer(Modifier.height(12.dp))
        StaggeredReveal(7, reduceMotion) {
            FtwText(
                text = if (wantsSpendSetup) {
                    "Money setup opens right after this. That's it — enjoy the quiet."
                } else {
                    "That's it. Enjoy the quiet."
                },
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans50,
            )
        }
    }
}
