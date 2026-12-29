# AGENTS.md - CalmOS Launcher Development Guidelines

## Project Overview

**CalmOS** (formerly FTW) is a minimalist, ad-free Android launcher app focused on digital minimalism and reducing screen time. The name people see is CalmOS everywhere; the package id, source package `com.vkpdeveloper.ftw`, class names like `FtwRoot`, and wire/storage ids stay `ftw` so existing installs and paired computers keep working.

- **Package:** `com.vkpdeveloper.ftw`
- **Platform:** Android (minSdk 24, targetSdk 36)
- **Language:** Kotlin
- **Architecture:** MVVM with Single Activity

---

## Tech Stack

| Component | Technology |
|-----------|------------|
| Language | Kotlin |
| UI Framework | Android View Binding |
| Navigation | Jetpack Navigation Component |
| Background Tasks | WorkManager |
| Async Operations | Kotlin Coroutines |
| Build System | Gradle (Kotlin DSL) |

### Build flavors

`:app` has two product flavors with the same package id. `full` is the released build and can share texts, call history and phone files with the computer companion. `play` leaves those out for Google Play: its manifest (`app/src/play/AndroidManifest.xml`) removes `SEND_SMS`, `RECEIVE_MMS`, `READ_CALL_LOG`, `MANAGE_EXTERNAL_STORAGE` and `WRITE_EXTERNAL_STORAGE`, and shared code checks `BuildConfig.PHONE_SYNC_FULL`. Permissions only `full` needs go in `app/src/full/AndroidManifest.xml`. Gradle tasks carry the flavor, e.g. `:app:testFullDebugUnitTest`, `:app:lintFullDebug`, `:app:compilePlayDebugKotlin`.

On a shared machine, let one agent run the Android checks after the edits land. Concurrent flavor builds have exhausted the Kotlin compiler heap, especially alongside an emulator. Start with the affected flavor. When both need checking under memory pressure, run them in sequence before starting an emulator.

```sh
./gradlew --max-workers=1 :app:compileFullDebugKotlin &&
  ./gradlew --max-workers=1 :app:compilePlayDebugKotlin
```

If another agent is building, coordinate the next check with them. Stopping a shared daemon can interrupt their build.

---

## Design Philosophy & Rules

1. **Minimalist Design** - Text-based UI (apps displayed as text, not icons)
2. **Gesture-based Navigation** - Swipes, taps, long presses
3. **Full-screen Immersive Mode** - Hides status bar by default
4. **Dynamic Theming** - Dark/light/system support
5. **E-ink Display Support** - For e-readers
6. **Tablet Support** - With landscape orientation

---

## Code Conventions

- Follow existing package structure in `app/src/main/java/com/vkpdeveloper/ftw/`
- Use MVVM pattern with ViewModel and LiveData
- Use Kotlin Coroutines for async operations
- Follow existing code style (no comments unless necessary)
- Use Android View Binding for UI

---

## Package Structure

```
app/src/main/java/com/vkpdeveloper/ftw/
├── MainActivity.kt                 # Main entry point
├── MainViewModel.kt                # ViewModel for business logic
├── data/                          # Data layer (models, prefs)
├── ui/                            # Fragments and adapters
├── helper/                        # Utility classes
└── listener/                      # Touch listeners
```

---

## Key Dependencies

- `kotlin-stdlib`
- `androidx.core.ktx`
- `androidx.appcompat`
- `androidx.recyclerview`
- `androidx.lifecycle` (ViewModel, LiveData)
- `androidx.navigation` (Fragment KTX)
- `androidx.work-runtime-ktx` (WorkManager)
- `com.google.android.material`

---

## Important Rules

1. **Never introduce secrets or keys** - Do not log or commit API keys, tokens, or credentials
2. **Maintain backward compatibility** - Consider existing users when adding features
3. **Follow the roadmap** - Prioritize features from Phase 1 (Quick Wins) when adding new functionality
4. **Keep it minimal** - Do not add unnecessary features that deviate from the core philosophy
5. **Test thoroughly** - Ensure changes work on different Android versions (24-35)
6. **Respect permissions** - Only request necessary permissions, explain why each is needed
7. **All user-facing config goes through `config.json`** - Any new user-configurable setting (categories, toggles, choices, list-shaped data) must be persisted in `<root>/config.json` as the canonical source of truth and mirrored from `Prefs`. The `AppConfig` schema and `AppConfigStore` (under `com.vkpdeveloper.ftw.config`) are the only sanctioned path. Pure app state (caches, counters, onboarding flags, transaction hashes) stays in `Prefs` only and must not leak into `config.json`.

---

## Features Priority (from Roadmap)

### Phase 1 - Quick Wins (Start Here)
- Smart Search (calculator, define, convert)
- Quick Actions (app shortcuts)
- Clipboard History
- Pull-down Quick Settings
- Usage-based Auto-Sorting
- Quick Note Widget
- Calendar Widget

### Phase 2 - Core Features
- AI App Predictor
- App Pairs/Folders
- Mini Music Player
- Live Search Results
- Gesture Trails
- URL Shortener
