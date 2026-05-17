# FTW — For The Win

A minimalist, ad-free Android launcher built for digital minimalism. Text-based home screen, gesture-driven navigation, no icons in the way of you and what you actually want to do.

FTW is a fork of [Olauncher](https://github.com/tanujnotes/Olauncher), heavily extended with finance tracking, habit tracking, workflows, a neural app ranker, and a Jetpack Compose UI.

---

## Features

### Home
- 0–8 home apps as plain text (long-press to set, tap to launch)
- Clock + date with battery indicator
- Today's screen time chip (Digital Wellbeing)
- Habits day-sentence — tap to mark a habit done, with streak counts
- Glance bar — battery, today's spend, next alarm, today's steps
- Swipe up → app drawer, swipe down → notifications, long-press → settings
- Light / dark / follow-system themes, daily wallpaper option
- Left / center / right alignment, top / center / bottom positioning

### App drawer
- Real search across apps, contacts, settings, calculator (`12*40`), currency conversion (`100 usd inr`), timezone conversion, date math (`today + 3 weeks`), system commands (torch, lock, wifi…), app deep-actions, workflow runs, clipboard history
- Neural ranker that learns from your taps over time — apps you use rise to the top
- Long-press for rename / hide / app info / uninstall
- Manual money-log entry: type `coffee 220` to log a spend right from the drawer

### Finance
- Privacy mode (blurs all amounts and percents) toggleable from settings
- SMS-based transaction parsing — automatic spend detection from bank SMS
- Money log overlay for quick categorisation
- Daily / weekly spending breakdowns by merchant and category
- Budget tracking — income, investment, rent, fixed payments, money left calculation, monthly investment reminders
- Spents stored as weekly JSON in a user-chosen folder; rebuildable

### Habits
- Up to 5 active habits, 21-day cycles with one grace day per cycle
- Tap on home to mark done; streak count per habit
- Reorder, edit, disable, delete

### Workflows
- Trigger-action automations (manual, time-of-day, charger / headset / Bluetooth events, app launched / closed, screen on / off, device unlocked, boot)
- Actions: launch app, open URL, system command, delay, run another workflow, dial, SMS, toast

### Other
- All settings mirror to a single `config.json` file in your chosen root folder, so you can edit them on a desktop or sync across devices
- Tablet + landscape support
- E-ink mode

---

## Tech stack

| Component        | Technology                        |
| ---------------- | --------------------------------- |
| Language         | Kotlin 2.1.20                     |
| Platform         | Android (minSdk 24, targetSdk 35) |
| UI               | **Jetpack Compose**               |
| Architecture     | MVVM (single activity)            |
| Navigation       | Jetpack Navigation (fragments host `ComposeView`) |
| Persistence      | SharedPreferences + Room          |
| Background tasks | WorkManager                       |
| Async            | Kotlin Coroutines + Flow          |
| Build            | AGP 8.7.3, Gradle 8.11, Java 17   |

The whole UI is native Compose. Each screen is a thin `Fragment` hosting a `ComposeView` so the existing Jetpack Navigation graph stays. The Compose layer has its own theme (`FtwTheme`), widgets (`FtwText`, `SimpleTextField`), gesture modifier (`FtwGestures` for swipes / taps / long-press), and a privacy-blur `CompositionLocal`.

---

## Project layout

```
app/src/main/java/com/vkpdeveloper/ftw/
├── MainActivity.kt          # Single activity, hosts NavHostFragment
├── MainViewModel.kt         # Shared state across screens
├── data/                    # Models, Prefs, SearchResult
├── ui/                      # Fragments (each hosts a ComposeView)
│   └── compose/
│       ├── theme/           # FtwTheme, colors, typography, dimens
│       ├── widgets/         # FtwText, SimpleTextField
│       ├── gesture/         # FtwGestures modifier
│       ├── privacy/         # LocalPrivacyMode + Modifier.privacyBlur
│       ├── dialogs/         # MessageDialog, MoneyLogDialog
│       └── screens/         # Home, AppDrawer, Settings, Workflow, Habit screens
├── helper/                  # Utilities
├── config/                  # AppConfig + AppConfigStore (config.json)
├── finance/                 # Money log, spents, budget
├── habits/                  # Habit registry, repository, rollover
├── agentic/                 # Workflow registry, engine, triggers
├── ranker/                  # Neural app ranker
├── clipboard/               # Clipboard history
└── listener/                # Touch listeners (legacy, only DeviceAdmin in active use)
```

---

## Build & install

```bash
# Debug build + install
./gradlew :app:installDebug

# Release build + install on a connected device matching $ADB_MODEL
./build.sh
```

`build.sh` builds the release APK with R8, then `adb install`s it on the first device whose model matches `ADB_MODEL` (default: `A063`). Override with `ADB_MODEL=YOUR_MODEL ./build.sh`.

---

## Configuration

User-configurable settings persist to `<root>/config.json` as the canonical source of truth, mirrored from `Prefs`. The schema and `AppConfigStore` (under `com.vkpdeveloper.ftw.config`) are the only sanctioned path. Pure app state (caches, counters, onboarding flags, transaction hashes) stays in `Prefs` only and never leaks into `config.json`.

To pick a root folder: open Settings → System → Root → select a directory. FTW will create a `finance/` subfolder for weekly spend files alongside `config.json`.

---

## License

[GNU GPLv3](https://www.gnu.org/licenses/gpl-3.0.en.html) — same as Olauncher.

## Credits

Forked from [Olauncher](https://github.com/tanujnotes/Olauncher) by [@tanujnotes](https://x.com/tanujnotes).
