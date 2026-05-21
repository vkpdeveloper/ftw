# Settings Redesign — Feature Development Doc

## Goal

Transition the FTW settings screen from a single long list of collapsible accordion sections to a multi-screen, hierarchical dashboard. This redesign enhances readability, scales gracefully as settings grow, and implements a premium, minimalist text-based aesthetic.

---

## 1. What Changes (and What Doesn't)

| Area | Current Behavior | After Redesign |
| :--- | :--- | :--- |
| **Layout Structure** | 9 collapsible accordions stacked in a single scrollable view. | A high-level menu page routing to dedicated sub-screens. |
| **Navigation** | Local state toggle (`expanded` boolean) per accordion. | Compose-based state-driven routing with built-in Android `BackHandler` support. |
| **Visual Previews** | None. Users must expand sections to see values. | Subtitle summaries under each menu row showing current config (e.g., "Dark Theme · Inter"). |
| **Functional Depth** | Finance, Habits, and Workflows are crammed inside small accordion cards. | Dedicated full-screen surfaces for managing budgets, logs, and automations. |
| **Backing Config** | Persistent mirroring to `config.json` via `AppConfigStore`. | **Unchanged**. Pure app states stay in `Prefs`. |

---

## 2. High-Level Categorization & Hierarchy

The settings menu will be split into 5 core sub-screens:

```
Settings Menu (Main)
 ├── 1. Personalization (Appearance & Layout)
 ├── 2. Gestures & Shortcuts
 ├── 3. Life OS (Spents, Budget, Habits, Subscriptions)
 ├── 4. Automations (Workflows Engine)
 └── 5. System & Sync (config.json, Language, About FTW)
```

### Sub-screen Details

#### 1. Personalization
* **Appearance:** Theme modes (Dark / Light / System / E-ink Mode), font size scaling (7 levels), and wallpaper sync/updates.
* **Home Setup:** App slots count (0–8), app text alignment, and vertical positioning.
* **Glance Bar:** Battery display toggle, Health Connect steps sync, spents preview, and alarm alerts.

#### 2. Gestures & Shortcuts
* **Gestures mapping:** Actions for Swipes (Up, Down, Left, Right) and Double-Tap actions.
* **Device Control:** Accessibility services setup and Device Admin access status.

#### 3. Life OS
* **Budget Tracking:** Income, investments target, rent, fixed monthly payments, and notification controls.
* **Spents Config:** SMS parsing activation, money log overlays, data directory validation, and database re-indexing.
* **Subscriptions:** Managing active recurring bills and alert cadences.

#### 4. Automations
* Navigates directly to the workflows list fragment / composer.

#### 5. System & Sync
* **Sync Status:** Direct file refresh (`config.json`), setting export/import.
* **Preferences:** Application language selector, default launcher fallback configuration.
* **About:** Version info, onboarding tips reset, and license notes.

---

## 3. UI/UX & Premium Aesthetics

To make the settings interface look and feel more premium:
1. **Dynamic Menu Subtitles (Previews):** Every menu entry point will show a small status text below the title.
   * *Example:* "Personalization" -> `Dark Theme · Default Text Size · E-ink Off`
   * *Example:* "Sync & Storage" -> `Synced · /storage/emulated/0/FTW`
2. **Typography-Driven Layouts:** No heavy multi-colored icons. Visual structure is built using typography scale, varying weights, and spacious padding (Inter/Outfit-style fonts).
3. **Smooth Slide Transitions:** Swapping screens utilizes slide-in/slide-out animations.
4. **Soft Contrast Separation:** Settings groups are enclosed in low-contrast, rounded containers (`FtwTheme.colors.primaryShade` with a subtle gradient/border overlay) to stay elegant on high-density displays.
5. **Back Navigation Integration:** Every sub-screen registers a `BackHandler` callback. Pressing the system back button smoothly returns the user to the main settings page instead of closing the settings screen.

---

## 4. Navigation Architecture

To keep implementation simple and prevent changes to the Jetpack Navigation XML (`nav_graph.xml`), routing will be handled inside `SettingsScreen` using a Compose-level state transition:

```kotlin
sealed class SettingsSubScreen {
    object Main : SettingsSubScreen()
    object Personalization : SettingsSubScreen()
    object Gestures : SettingsSubScreen()
    object LifeOS : SettingsSubScreen()
    object System : SettingsSubScreen()
}
```

### Back Action Handler

Using Android's back press APIs inside Compose:
```kotlin
@Composable
fun SettingsScreen( ... ) {
    var currentScreen by remember { mutableStateOf<SettingsSubScreen>(SettingsSubScreen.Main) }

    // Intercept back presses if the user is inside a sub-screen
    if (currentScreen != SettingsSubScreen.Main) {
        BackHandler {
            currentScreen = SettingsSubScreen.Main
        }
    }

    Crossfade(targetState = currentScreen) { screen ->
        when (screen) {
            SettingsSubScreen.Main -> MainMenu(onNavigate = { currentScreen = it })
            SettingsSubScreen.Personalization -> PersonalizationScreen()
            SettingsSubScreen.Gestures -> GesturesScreen()
            SettingsSubScreen.LifeOS -> LifeOSScreen()
            SettingsSubScreen.System -> SystemScreen()
        }
    }
}
```

---

## 5. Files to Modify / Create

| File | Change |
| :--- | :--- |
| [SettingsScreen.kt](file:///Users/vaibhav/Developer/Personal/ftw/app/src/main/java/com/vkpdeveloper/ftw/ui/compose/screens/settings/SettingsScreen.kt) | Introduce sub-screen navigation state, `BackHandler` logic, and dynamic transition animations. |
| [SettingsComponents.kt](file:///Users/vaibhav/Developer/Personal/ftw/app/src/main/java/com/vkpdeveloper/ftw/ui/compose/screens/settings/SettingsComponents.kt) | Create new premium components (e.g. `MenuRowWithPreview`, layout cards with subtle borders). |
| `PersonalizationSection.kt` (New) | Refactored screen content for theme and visual changes. |
| `GesturesSection.kt` | Refactored layout for swipes/locks mapping. |
| `LifeOsSection.kt` (New) | Consolidates budget, spents, and subscriptions UI into a unified screen. |
| `SystemSection.kt` | Refactored setup, syncing, backup, and sync directories. |

---

## 6. What to Validate

- [ ] Sub-screen state changes are responsive and animate without frame drops.
- [ ] Tapping back inside any sub-screen returns the user to the main menu (and doesn't close settings).
- [ ] Tapping back in the main menu exits settings back to the Home Screen fragment.
- [ ] Subtitles update dynamically when underlying properties change.
- [ ] Values altered within sub-screens write correctly to SharedPreferences and sync to `config.json`.
- [ ] E-ink toggle properly forces light theme colors and flat UI elements on all sub-screens.
