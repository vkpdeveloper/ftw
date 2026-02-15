# FTW (For The Win) - Launcher Enhancement Plan

## Table of Contents

1. [Project Overview](#project-overview)
2. [Tech Stack & Architecture](#tech-stack--architecture)
3. [Current Features](#current-features)
4. [Proposed Enhancements](#proposed-enhancements)
5. [Implementation Roadmap](#implementation-roadmap)

---

## Project Overview

### What is FTW?

**FTW (For The Win)** is a **minimalist, ad-free Android launcher app** focused on digital minimalism and reducing screen time. The app is designed for users who want a distraction-free home screen with just the essentials - showing only 0-8 apps, clock, date, and screen time.

### Design Philosophy

- **Minimalist design** - Text-based UI (apps displayed as text, not icons)
- **Gesture-based navigation** - Swipes, taps, long presses
- **Full-screen immersive mode** - Hides status bar by default
- **Dynamic theming** - Dark/light/system support
- **E-ink display support** - For e-readers
- **Tablet support** - With landscape orientation

---

## Tech Stack & Architecture

### Technology Stack

| Component        | Technology                        |
| ---------------- | --------------------------------- |
| Language         | Kotlin                            |
| Platform         | Android (minSdk 24, targetSdk 35) |
| Architecture     | MVVM                              |
| UI Framework     | Android View Binding              |
| Navigation       | Jetpack Navigation Component      |
| Background Tasks | WorkManager                       |
| Async Operations | Kotlin Coroutines                 |
| Build System     | Gradle (Kotlin DSL)               |
| Java Version     | Java 17                           |

### Key Dependencies

- `kotlin-stdlib`
- `androidx.core.ktx`
- `androidx.appcompat`
- `androidx.recyclerview`
- `androidx.lifecycle` (ViewModel, LiveData)
- `androidx.navigation` (Fragment KTX)
- `androidx.work-runtime-ktx` (WorkManager)
- `com.google.android.material`

### Package Structure

```
app/src/main/java/com/vkpdeveloper/ftw/
├── MainActivity.kt                 # Main entry point, navigation setup
├── MainViewModel.kt                 # ViewModel for business logic
├── data/
│   ├── AppModel.kt                 # Data class for apps
│   ├── Constants.kt                # App constants and URLs
│   ├── DrawerCharacterModel.kt     # For drawer character indexing
│   └── Prefs.kt                    # SharedPreferences wrapper
├── ui/
│   ├── HomeFragment.kt             # Home screen UI
│   ├── SettingsFragment.kt         # Settings screen UI
│   ├── AppDrawerFragment.kt       # App drawer UI
│   └── AppDrawerAdapter.kt        # RecyclerView adapter
├── helper/
│   ├── Utils.kt                    # Utility functions
│   ├── Extensions.kt               # Kotlin extensions
│   ├── WallpaperWorker.kt         # Background wallpaper updates
│   ├── MyAccessibilityService.kt  # Accessibility service for lock
│   ├── AppUsageStats.kt            # Usage statistics tracking
│   ├── AppFilterHelper.kt         # App filtering logic
│   ├── FakeHomeActivity.kt        # For launcher switching
│   ├── SingleLiveEvent.kt         # LiveData wrapper
│   └── usageStats/                # Usage stats sub-package
└── listener/
    ├── OnSwipeTouchListener.kt     # Gesture detection
    ├── ViewSwipeTouchListener.kt  # View-specific gestures
    └── DeviceAdmin.kt             # Device admin receiver
```

### Architecture Pattern

- **Single Activity Architecture** with Navigation Component
- **Three main fragments:**
  1. `HomeFragment` - Main home screen
  2. `AppDrawerFragment` - App list/search
  3. `SettingsFragment` - Settings screen

### Permissions Required

- `SET_WALLPAPER` - For wallpaper changes
- `EXPAND_STATUS_BAR` - For notification panel
- `QUERY_ALL_PACKAGES` - To list all apps
- `REQUEST_DELETE_PACKAGES` - For uninstall
- `INTERNET` - For downloading wallpapers
- `PACKAGE_USAGE_STATS` - For screen time tracking
- Device Admin - For lock functionality
- Accessibility Service - For double-tap to lock (Android 10+)

---

## Current Features

### Home Screen Features

- ✅ Configurable home screen apps (0-8 apps)
- ✅ Clock and date display (customizable visibility)
- ✅ Screen time display (via Digital Wellbeing API)
- ✅ App alignment options (left, center, right, bottom)
- ✅ Status bar visibility toggle
- ✅ Swipe gestures:
  - Swipe up → Opens app drawer
  - Swipe down → Opens notifications or search (configurable)
  - Swipe left → Opens camera app (or custom app)
  - Swipe right → Opens phone dialer (or custom app)
- ✅ Double tap to lock screen
- ✅ Daily wallpaper updates
- ✅ Customizable text size (7 levels)

### App Drawer Features

- ✅ Search functionality with auto-launch
- ✅ App hiding (hide apps from the drawer)
- ✅ App renaming (custom labels)
- ✅ App filtering and sorting
- ✅ Quick uninstall access
- ✅ Alphabetical organization

### Settings & Customization

- ✅ Theme modes: Dark, Light, System default
- ✅ Text size scaling
- ✅ Home app count (0-8)
- ✅ App alignment (horizontal and vertical)
- ✅ Swipe gesture customization
- ✅ Daily wallpaper toggle
- ✅ Lock mode (double-tap to lock)
- ✅ Auto-show keyboard option
- ✅ Hidden apps management

### User Engagement

- ✅ Onboarding tips for new users
- ✅ Contextual dialogs for features
- ✅ Digital Wellbeing integration
- ✅ Battery percentage display
- ✅ New app detection

---

## Proposed Enhancements

### Category 1: AI & Smart Features

#### 1.1 AI App Predictor

- **Description:** ML-based app predictions on home screen based on time, location, and usage patterns
- **Complexity:** High
- **Implementation:**
  - Track app usage patterns (time of day, day of week, location)
  - Use TensorFlow Lite for on-device ML
  - Show predicted apps on home screen or as suggestions
- **Use Case:** Show Spotify in the morning, Slack during work hours, YouTube in evening

#### 1.2 Smart Search

- **Description:** Unified search for apps, contacts, calculator, unit converter, web search, define words
- **Complexity:** Medium
- **Implementation:**
  - Parse search query to determine intent
  - `calc: 15 * 4` → Opens calculator with result
  - `define: photosynthesis` → Shows definition
  - `convert: 100 usd to eur` → Shows conversion
  - Fallback to web search for unrecognized queries
- **Use Case:** Single search bar does everything

#### 1.3 AI Assistant Swipe

- **Description:** Swipe gesture opens AI chatbot for quick queries/actions
- **Complexity:** Medium
- **Implementation:**
  - Add new swipe direction (e.g., swipe up twice or long swipe)
  - Integrate with local AI (TensorFlow Lite) or cloud AI API
  - Voice input support for hands-free queries
- **Use Case:** Ask "What's my schedule today?" or "Call Mom"

#### 1.4 Usage-based Auto-Sorting

- **Description:** Auto-sort app drawer by frequency of use
- **Complexity:** Low
- **Implementation:**
  - Track launch counts per app
  - Periodically reorder drawer by usage frequency
  - Option to keep favorites at top
- **Use Case:** Most-used apps always at top

#### 1.5 Smart Notifications

- **Description:** AI-summarized notifications grouped by app/category
- **Complexity:** High
- **Implementation:**
  - Use ML to summarize notification content
  - Group notifications by app or category (work, social, promo)
  - Smart notification timing (don't disturb during focus hours)
- **Use Case:** "3 messages from WhatsApp, 2 emails" instead of individual notifications

---

### Category 2: Productivity Boosters

#### 2.1 Quick Actions (App Shortcuts)

- **Description:** Long-press apps for shortcuts (e.g., Gmail → compose, camera → selfie)
- **Complexity:** Medium
- **Implementation:**
  - Use Android App Shortcuts API
  - Detect common intents for popular apps
  - Allow custom shortcut creation
- **Use Case:** Long-press Gmail → Show "New Email" and "Search" options

#### 2.2 App Pairs / Folders

- **Description:** Group 2+ apps to launch together (side-by-side or sequential)
- **Complexity:** Medium
- **Implementation:**
  - Create pair/group concept in Prefs
  - Long-press to create pair
  - Swipe to open pair in split-screen
- **Use Case:** WhatsApp + Telegram, or Calculator + Notes

#### 2.3 Floating Widgets

- **Description:** Draggable mini-widgets on home screen
- **Complexity:** High
- **Implementation:**
  - Create widget container overlay
  - Support system widgets (clock, weather, battery)
  - Allow positioning and resizing
- **Use Case:** Floating weather widget in corner

#### 2.4 Quick Note Widget

- **Description:** Floating sticky note on home screen
- **Complexity:** Low
- **Implementation:**
  - Simple text storage in SharedPreferences
  - Overlay TextView on home screen
  - Edit on tap
- **Use Case:** Quick reminders, shopping lists

#### 2.5 Calendar Widget

- **Description:** Upcoming events preview on home screen
- **Complexity:** Medium
- **Implementation:**
  - Read device calendar via CalendarProvider
  - Display next 3-5 events
  - Tap to open calendar app
- **Use Case:** See today's meetings at a glance

#### 2.6 Tasker / LlamaNet Integration

- **Description:** Trigger automation via gestures
- **Complexity:** Medium
- **Implementation:**
  - Add Tasker intent support
  - Allow assigning Tasker tasks to gestures
  - Support for LlamaNet and MacroDroid
- **Use Case:** Swipe right → Enable "Driving Mode"

#### 2.7 URL Shortener

- **Description:** Quick access to shorten/share URLs
- **Complexity:** Low
- **Implementation:**
  - Add URL shortening service integration
  - Quick share sheet integration
  - Copy shortened URL to clipboard
- **Use Case:** Share links quickly

#### 2.8 Clipboard History

- **Description:** Access recent copied items
- **Complexity:** Low
- **Implementation:**
  - Monitor clipboard changes (with permission)
  - Store last N items in memory
  - Quick paste from app drawer
- **Use Case:** Re-copy previously copied text

#### 2.9 Mini Music Player

- **Description:** Current track info + controls on home screen
- **Complexity:** Medium
- **Implementation:**
  - Use MediaSession API to detect playback
  - Show media notification style controls
  - Previous/Play/Next buttons
- **Use Case:** Control Spotify without opening app

#### 2.10 Pull-down Quick Settings

- **Description:** Swipe down reveals WiFi/Bluetooth toggles
- **Complexity:** Medium
- **Implementation:**
  - Use SystemUI API (requires system permission or tiles)
  - Alternative: Quick Settings tile approach
- **Use Case:** Toggle WiFi without swiping from top

---

### Category 3: Enhanced UI/UX

#### 3.1 Live Search Results

- **Description:** Search shows results as you type with categories
- **Complexity:** Low
- **Implementation:**
  - Filter apps in real-time
  - Show category headers (Apps, Games, Settings)
  - Highlight matching text
- **Use Case:** Type "cam" → Instantly see "Camera", "Snapchat"

#### 3.2 Gesture Trails

- **Description:** Visual feedback for swipe gestures
- **Complexity:** Low
- **Implementation:**
  - Draw path following finger
  - Fade out animation
  - Customizable colors
- **Use Case:** Better visual confirmation of gestures

#### 3.3 Icon Pack Support

- **Description:** Support third-party icon packs
- **Complexity:** Medium
- **Implementation:**
  - Use IconPackManager or similar
  - Apply icons to home apps
  - Allow per-app icon customization
- **Use Case:** Match launcher with system theme

#### 3.4 Animated Wallpapers

- **Description:** Support live/animated wallpapers
- **Complexity:** Low
- **Implementation:**
  - Already supported by Android, just need to not restrict
  - Add option to disable static-only mode
- **Use Case:** Use Pixel Live Wallpapers

---

### Category 4: Privacy & Focus

#### 4.1 App Lock

- **Description:** PIN/fingerprint protect specific apps
- **Complexity:** Medium
- **Implementation:**
  - Use AccessibilityService to intercept app launches
  - Show lock screen before launching protected apps
  - Support biometric authentication
- **Use Case:** Lock WhatsApp, Gallery, Banking apps

#### 4.2 Focus Mode

- **Description:** Auto-hide distracting apps during work hours
- **Complexity:** Medium
- **Implementation:**
  - Define focus schedules (work hours, study time)
  - Configure which apps to hide
  - Auto-enable during scheduled times
- **Use Case:** Hide games and social apps during work

#### 4.3 Invisible Mode

- **Description:** Hide launcher completely (use as utility)
- **Complexity:** Low
- **Implementation:**
  - Option to disable home button functionality
  - Use as app drawer/utility only
- **Use Case:** Use as a powerful app drawer alongside other launchers

#### 4.4 Usage Dashboard

- **Description:** Detailed screen time analytics
- **Complexity:** Medium
- **Implementation:**
  - Use UsageStatsManager
  - Show daily/weekly/monthly trends
  - Category breakdown
- **Use Case:** "I spent 4h on Instagram today, need to cut back"

---

### Category 5: Data & Backup

#### 5.1 Settings Export/Import

- **Description:** JSON backup of all settings
- **Complexity:** Low
- **Implementation:**
  - Serialize Prefs to JSON
  - Export to file/Share sheet
  - Import and restore
- **Use Case:** Backup config, share with friends

#### 5.2 Cloud Sync

- **Description:** Sync settings via GitHub Gist (no account needed)
- **Complexity:** Medium
- **Implementation:**
  - Use anonymous Gist API
  - User provides gist URL or token
  - Sync on demand
- **Use Case:** Sync settings across devices

#### 5.3 Theme Presets

- **Description:** Save and load theme configurations
- **Complexity:** Low
- **Implementation:**
  - Save current theme as preset
  - List of preset themes
  - Quick switch between presets
- **Use Case:** "Work" theme vs "Personal" theme

---

## Implementation Roadmap

### Phase 1: Quick Wins (Week 1-2)

Start with low-complexity, high-impact features:

| #   | Feature                                    | Priority | Complexity |
| --- | ------------------------------------------ | -------- | ---------- |
| 1   | Smart Search (calculator, define, convert) | P0       | Low        |
| 2   | Quick Actions (app shortcuts)              | P0       | Medium     |
| 3   | Clipboard History                          | P1       | Low        |
| 4   | Pull-down Quick Settings                   | P1       | Medium     |
| 5   | Usage-based Auto-Sorting                   | P1       | Low        |
| 6   | Quick Note Widget                          | P1       | Low        |
| 7   | Calendar Widget                            | P1       | Medium     |

### Phase 2: Core Features (Week 3-4)

Build the main differentiating features:

| #   | Feature             | Priority | Complexity |
| --- | ------------------- | -------- | ---------- |
| 1   | AI App Predictor    | P0       | High       |
| 2   | App Pairs/Folders   | P0       | Medium     |
| 3   | Mini Music Player   | P0       | Medium     |
| 4   | Live Search Results | P0       | Low        |
| 5   | Gesture Trails      | P1       | Low        |
| 6   | URL Shortener       | P1       | Low        |

### Phase 3: Advanced Features (Week 5-8)

Complex features requiring significant development:

| #   | Feature             | Priority | Complexity |
| --- | ------------------- | -------- | ---------- |
| 1   | AI Assistant Swipe  | P0       | Medium     |
| 2   | Floating Widgets    | P0       | High       |
| 3   | App Lock            | P1       | Medium     |
| 4   | Focus Mode          | P1       | Medium     |
| 5   | Smart Notifications | P1       | High       |
| 6   | Usage Dashboard     | P1       | Medium     |
| 7   | Icon Pack Support   | P2       | Medium     |

### Phase 4: Polish & Sync (Week 9-10)

Finishing touches and data features:

| #   | Feature                    | Priority | Complexity |
| --- | -------------------------- | -------- | ---------- |
| 1   | Settings Export/Import     | P1       | Low        |
| 2   | Cloud Sync                 | P1       | Medium     |
| 3   | Theme Presets              | P2       | Low        |
| 4   | Invisible Mode             | P2       | Low        |
| 5   | Animated Wallpaper Support | P2       | Low        |

---

## Technical Notes

### Key Files to Modify

1. **Prefs.kt** - Add new preference keys for features
2. **MainViewModel.kt** - Add business logic for new features
3. **HomeFragment.kt** - Add widgets, AI predictions
4. **AppDrawerFragment.kt** - Add smart search, clipboard history
5. **SettingsFragment.kt** - Add new settings toggles
6. **Utils.kt** - Add helper functions

### New Files to Create

1. **feature/FeatureName.kt** - Feature-specific logic
2. **widget/WidgetName.kt** - Custom widgets
3. **ai/Predictor.kt** - ML models
4. **backup/Exporter.kt** - Export/import logic

### Testing Strategy

1. Unit tests for utility functions
2. Integration tests for feature flows
3. UI tests for critical user paths
4. Beta testing with focus group

---

## Summary

FTW is already an excellent minimalist launcher with a solid foundation. By adding **AI-powered features** and **productivity boosters**, it can become a truly "for the win" launcher that combines minimalism with power-user features.

The recommended approach:

1. Start with quick wins (Smart Search, Quick Actions)
2. Build core differentiating features (AI Predictor, App Pairs)
3. Add advanced features (App Lock, Focus Mode)
4. Polish with backup/sync features

This roadmap maintains FTW's minimalist philosophy while adding powerful features that users actually want.

---

_Generated: February 2026_
_For: FTW Launcher (com.vkpdeveloper.ftw)_
