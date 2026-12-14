# CalmOS

A minimalist, ad-free Android launcher built for digital minimalism. Text-based home screen, gesture-driven navigation, no icons in the way of you and what you actually want to do.

The whole UI is **Jetpack Compose**. Every setting persists to a single `config.json` file you can edit from a desktop or sync across devices. Beyond launching apps, CalmOS also tracks your spending and habits.

---

## Features

### Home

- 0–8 home apps shown as plain text — long-press a slot to set, tap to launch
- Clock + date with battery indicator (when status bar is hidden)
- Today's screen time chip pulled from Digital Wellbeing
- Habits day-sentence: tap a habit name to mark it done, see streak count next to it
- Glance bar: battery, today's spend, next alarm, today's steps (Health Connect)
- Light / dark / follow-system themes; daily wallpaper option
- Left / center / right alignment for both text and apps; top / center / bottom vertical positioning
- Status bar visible or hidden, full-screen immersive mode

### Gestures

- Swipe up → app drawer
- Swipe down → notifications shade or open search (configurable)
- Long-press anywhere on home → settings
- Double-tap to lock the screen (via accessibility service)
- Long-press a home app → app drawer in "set this slot" mode

### App drawer

The drawer is a single search field that searches everything at once:

- **Apps**: launch, long-press for rename / hide / app info / uninstall
- **Contacts**: type a name → tap to call (requires `READ_CONTACTS`)
- **Calculator**: `12*40`, `(180-29)/2`, etc. → tap result to copy
- **Currency**: `100 usd inr`, `5 eur jpy` → tap to copy (live FX rates)
- **Timezone**: `5pm tokyo to bengaluru`, `now in nyc` → tap to copy
- **Date math**: `today + 3 weeks`, `2026-01-15 + 90 days` → tap to copy
- **System commands**: `torch`, `lock`, `screenshot`, `dnd on`, `wifi`, `bluetooth`, `internet`, `volume`, `power menu`, `recents`, `notifications`, `quick settings`, `home`, `back`
- **App actions**: deep-actions exposed by individual apps (e.g. shortcuts)
- **Settings**: `display`, `network`, `privacy`, etc. → jump straight to that settings page
- **Clipboard history**: typing `clipboard` opens a clip browser; tap to copy
- **Manual money log**: type `coffee 220` → records a 220 INR spend with the merchant `coffee`
- **Web search fallback**: any query that doesn't match the above hits your default search engine

A neural ranker learns which item you pick for which query and bumps it up next time. The model trains on-device — no data leaves the phone.

### Finance

- **Privacy mode**: blurs every visible amount and percent. Toggle from Settings → System → Privacy
- **SMS-based parsing**: when a bank or wallet SMS arrives, CalmOS extracts the amount, merchant, account, and shows a money-log overlay so you can categorise in one tap
- **Money log overlay**: floats over any app, dismisses with one tap once saved
- **Daily / weekly breakdowns**: see today's spend, this week's spend, top merchants, top categories — all in Settings → Spents
- **Budget tracking**: income, monthly investment target, rent, fixed payments → "money left" calculation, monthly investment reminder notification
- **Spents storage**: every spend is written to a weekly JSON file inside `<root>/finance/`, so you own the data and can grep/import it anywhere
- **Day-end reconciliation**: runs nightly to flag any days where you might have missed logging a spend
- **Rebuild database**: in Settings → Spents, recomputes the local database from the JSON files on disk

### Habits

- Up to 5 active habits at a time, configured in Settings → System → Habits
- 21-day cycles, one grace day per cycle (miss a day, streak survives; miss two, it resets)
- Tap a habit name on the home screen to mark today done
- Streak count shown next to each habit
- Reorder, edit name, edit start date, disable, delete

### Voice assistant

Enable **Assistant over apps** at the top of AI settings after connecting ChatGPT, choosing a storage folder and setting CalmOS as your default launcher. A movable microphone marker stays above ordinary apps only while CalmOS is the default launcher. Changing the default launcher removes it immediately. The small microphone tucks into an edge tab after three idle seconds. Tap it to speak in an expanding capsule beside the saved marker position. The same capsule shows the transcript and then the result, without opening chat. Hold the mic for typing and close controls; uncertain matches expand into inline choices.

- Ask for today's recorded spending, screen time, budget or device information.
- Set one-time alarms and start timers in the phone's Clock app without bringing its existing window forward. CalmOS requests a quiet handoff; Clock apps control whether they honor it. CalmOS reports the handoff because they do not provide a universal completion receipt.
- A bare "7:00" means the next upcoming 7 AM or 7 PM, selected on the device. "7 in the morning" means 7 AM, "7 in the evening" means 7 PM. Explicit AM/PM, noon, midnight and 24-hour times keep their meaning.
- Say "Open WhatsApp" or use an app's CalmOS alias to launch it. Multiple matches need clarification. Deep-mode restrictions still apply.
- Turn CalmOS deep mode on or off. This does not force-stop other apps or block every external entry point.
- One action runs per interaction. Missing times, conflicting instructions and ambiguous app names need clarification. These explicit assistant commands run without chat's second approval dialog.
- Audio uses Android's speech recognition service, which may use its provider's servers. Recognized text uses the existing ChatGPT connection. Assistant interactions are not saved to CalmOS chat history.
- The assistant shares chat's saved memories. It can quietly save durable facts you state, update an existing fact, or forget one when asked. Simple local commands still skip AI and memory reads.
- Light haptics mark taps, the end of speech and the reply, respecting Android's feedback settings. Replies show up to two lines in a fully rounded capsule; longer replies scroll. Automatic dismissal removes the assistant's temporary task.
- Recording stops when the capsule loses focus. The idle marker does not listen or call AI. Android and protected screens can hide overlays.
- Disable the marker in AI settings or its ongoing notification. The enabled state and position mirror to `<root>/config.json`.

The marker uses Android's `specialUse` foreground service type. Play distribution requires declaring this use in Play Console. Test cross-app interaction on an isolated emulator with `./gradlew :app:connectedFullDebugAndroidTest`.

### Other

- All user-configurable settings mirror to `<root>/config.json` as the source of truth — edit on a laptop, sync via your file-sync tool of choice
- Tablet + landscape support
- E-ink mode (forces light theme, matches the rendering for e-readers)
- Locale support: English, Spanish (ES/US), German, French, Italian, Japanese, Hebrew, Arabic, Hindi, Polish, Portuguese, Russian, Swedish, Turkish, Croatian, Hungarian, Ukrainian, Chinese, Indonesian

---

## Tech stack

| Component        | Technology                        |
| ---------------- | --------------------------------- |
| Language         | Kotlin 2.1.20                     |
| Platform         | Android (minSdk 24, targetSdk 36) |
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
│       └── screens/         # Home, AppDrawer, Settings, Habit screens
├── helper/                  # Utilities, system commands, accessibility service
├── config/                  # AppConfig + AppConfigStore (config.json mirror)
├── finance/                 # Money log, spents, budget, SMS parser
├── habits/                  # Habit registry, repository, rollover
├── ranker/                  # Neural app ranker (on-device training)
├── clipboard/               # Clipboard history watcher + DB
└── listener/                # DeviceAdmin (legacy, only used pre-Android 9)
```

---

## Build it yourself

You'll need:

- JDK 17 (`java -version` should show 17.x)
- Android SDK with API 35 installed
- A device with USB debugging enabled (or an emulator)

Clone and build:

```bash
git clone https://github.com/vkpdeveloper/ftw.git
cd ftw
```

### Two builds: `full` and `play`

The app has two product flavors. Both use the same package id.

- **`full`** is the build we release on GitHub. With the companion app on your computer it can read and send your texts (picture and group texts included), show your call history and browse your phone's files. These need `SEND_SMS`, `READ_CALL_LOG` and All files access, each turned on by its own switch in **Settings → Computers**.
- **`play`** is for Google Play. It leaves out texts, call history and phone files entirely, so its manifest never declares `SEND_SMS`, `RECEIVE_MMS`, `READ_CALL_LOG`, `MANAGE_EXTERNAL_STORAGE` or `WRITE_EXTERNAL_STORAGE`. The code is shared and gated by `BuildConfig.PHONE_SYNC_FULL`.

Gradle tasks carry the flavor name: `assembleFullDebug`, `installFullRelease`, `assemblePlayRelease`, and so on. APKs land in `app/build/outputs/apk/<flavor>/<type>/app-<flavor>-<type>.apk`.

### Debug build (fastest, with developer logs)

```bash
./gradlew :app:installFullDebug
```

This builds and installs the debug APK on the first connected device. Package id is `com.vkpdeveloper.ftw.debug` so it can coexist with a release build.

### Release build (R8 minified, what you'd actually run daily)

You'll need a signing key. Drop a `key.properties` file in the project root:

```properties
storeFile=my-release-key.jks
storePassword=your_keystore_password
keyAlias=your_key_alias
keyPassword=your_key_password
```

Generate a keystore once if you don't have one:

```bash
keytool -genkey -v -keystore my-release-key.jks -keyalg RSA -keysize 2048 -validity 10000 -alias your_key_alias
```

Then build and install:

```bash
./build.sh
```

`build.sh` runs `:app:assembleFullRelease`, finds the first connected device whose model matches `$ADB_MODEL` (default `A063`, the Nothing Phone identifier), and runs `adb install` on it. Override the model:

```bash
ADB_MODEL=Pixel_7 ./build.sh
```

Or just use Gradle directly to install on whichever device is connected:

```bash
./gradlew :app:installFullRelease
```

The release APK lands at `app/build/outputs/apk/full/release/app-full-release.apk` if you want to sideload it elsewhere. For the Play build, use `./gradlew :app:assemblePlayRelease` (or `bundlePlayRelease` for an app bundle).

### Automated APKs and tagged releases

Every branch push runs the `CalmOS release` GitHub Actions workflow and produces a debug APK for testing. Pushes to `main` and tag pushes publish one GitHub release holding the production-signed APK, the CalmOS desktop installers (macOS, Windows, Linux) and their update feeds, plus SHA-256 checksums for all of them.

The release tag is the Android version (`vX.Y.Z`). The desktop app keeps its own version, counted on bare `desktop-vX.Y.Z` tags and shown in the release notes. The app version name comes from the tag, and the version code is deterministically derived from the tagged commit timestamp. Tags containing `nightly`, `alpha`, `beta`, `rc`, `canary`, `dev`, `snapshot`, or `preview` are published as prereleases in the matching channel. Plain semantic versions such as `v1.2.3` are stable releases and become the latest release. Unrecognized tag formats are safely treated as preview releases.

Tagged releases require all four repository Actions signing secrets:

- `FTW_RELEASE_KEYSTORE_BASE64`: the release keystore encoded as Base64
- `FTW_RELEASE_STORE_PASSWORD`
- `FTW_RELEASE_KEY_ALIAS`
- `FTW_RELEASE_KEY_PASSWORD`

`FTW_EXCHANGE_RATE_API_KEY` is optional and preserves exchange-rate updates in production builds. If any signing secret is absent, the tagged workflow stops before building or publishing. It never falls back to a debug APK.

### Set CalmOS as the default launcher

After installing, open the app once, then go to **Settings → Apps → Default apps → Home app** and pick CalmOS. Or run:

```bash
adb shell cmd role add-role-holder android.app.role.HOME com.vkpdeveloper.ftw
```

### Developer checks

Use lint as the default verification step before opening a PR:

```bash
./gradlew :app:lintFullDebug
```

---

## Configuration

Every user-configurable setting persists to `<root>/config.json` as the source of truth. The schema lives in `com.vkpdeveloper.ftw.config.AppConfig`; reads/writes go through `AppConfigStore`. Pure app state (caches, counters, onboarding flags, transaction hashes) stays in `SharedPreferences` only and never leaks into `config.json`.

To pick a root folder: open **Settings → System → Root → select a directory**. CalmOS will create a `finance/` subfolder for weekly spend files alongside `config.json`. From then on you can sync that folder via Syncthing / Dropbox / git / whatever and CalmOS will pick up changes when you tap **Settings → System → Refresh config**.

---

## Permissions

CalmOS requests these on first run; granting them is optional but unlocks features:

| Permission | What it's for |
|------------|---------------|
| `READ_CONTACTS` | contact search in the drawer |
| `CALL_PHONE` | tap a contact to dial directly (vs opening dialer) |
| `RECEIVE_SMS`, `READ_SMS` | parse bank SMS to detect spends |
| `SYSTEM_ALERT_WINDOW` | money-log overlay over other apps |
| `BIND_NOTIFICATION_LISTENER_SERVICE` | pick up bank push notifications when SMS isn't used |
| `PACKAGE_USAGE_STATS` | today's screen-time chip |
| `BIND_ACCESSIBILITY_SERVICE` | one entry in Android's Accessibility list, "CalmOS": double-tap-to-lock, lock and screenshot commands, paused apps, app lock and deep mode, plus taps, swipes and typing from a paired computer during a screen share you allow, once you accept that in Settings → Computers → Control from computers. The full build also reads the screen for AI agents you allow and presses Share screen on CalmOS's own share dialog |
| `BIND_DEVICE_ADMIN` | double-tap-to-lock fallback on pre-Android-9 devices |
| Health Connect (steps) | today's steps in the glance bar |
| `SEND_SMS` (full build only) | send texts and picture texts from your computer (Settings → Computers → Text messages) |
| `READ_CALL_LOG` (full build only) | show recent calls on your computer (Settings → Computers → Call history, off by default) |
| All files access (full build only) | browse and add phone files from your computer (Settings → Computers → Phone files) |

---

## License

[GNU GPLv3](https://www.gnu.org/licenses/gpl-3.0.en.html)
