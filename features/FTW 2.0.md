# FTW 2.0 — OS-as-Launcher Feature Brainstorm

Direction: move from "minimal launcher with smart drawer + finance bolt-on" to an **ambient OS layer** that owns context, command, and automation across the device.

Categorized by theme. Not prioritized except for the final "highest leverage" section.

---

## 1. Universal Command Palette (Raycast / Spotlight style)

The drawer already has a `SearchResult` sealed class and neural ranker. Extend it from "apps + contacts + 5 smart results" to a full command surface.

- **App actions / deeplinks** — "WhatsApp <contact>", "Spotify play <song>", "Maps <place>". Use Android App Shortcuts API + a per-app intent registry.
- **Settings deeplinks as searchable items** — "wifi", "bluetooth", "battery saver", "default apps" using `Settings.ACTION_*` intents.
- **System commands** — toggle wifi/torch/DND, screenshot, lock, reboot. Needs accessibility service (already shipped).
- **Math + unit + date math** — extend `Calculator` to handle "3 weeks from monday", "12 USD in INR".

---

## 2. Memory / Context Layer (the "OS" leverage)

Things only a launcher with accessibility + NLS can do well.

- **Cross-app clipboard history** — accessibility svc can observe; persist in Room.
- **Recent screens / intents journal** — "reopen what I was doing 10 min ago".
- **Notification timeline** — generalize `MoneyLogNotificationListenerService`. Searchable, dismissible from launcher.
- **Snooze app / notification till X** — WorkManager is already in the stack.

---

## 3. Agentic Layer

Neural ranker + accessibility service make this realistic.

- **Workflows** — chain "open Uber → set home → launch Spotify" on triggers (time, location, BT connect, charger plug).
- **Tasker-lite scripting** via JSON config (config.json pattern already established).
- **On-device LLM hook** — Gemini Nano / llama.cpp — for query → intent translation. Ranker features already exist; the LLM picks the intent and the ranker picks the target.

---

## 4. Finance Module → "Life Log" Generalization

The money-log infrastructure (NLS parsing + reconciliation receiver + Room repo + scheduler + overlay) is a reusable pattern.

- **Health log** — steps via `SensorManager`, sleep via screen-off heuristic.
- **App-usage budgets** — `UsageStats` already wired. Soft-block / grayscale apps after limit. Digital wellbeing replacement.
- **Habit tracker** w/ home-screen widget.

---

## 5. Home Screen Surfaces

`HomeFragment` is sparse today.

- **Glanceable widgets** — today's spend (already in `BudgetStore`), next calendar event, weather, alarm, battery temp.
- **At-a-glance bar** — "📍 home · 🔋 87% · 💰 ₹420 today · ⏰ standup 11am".
- **Edge gestures** — swipe-from-edge for drawer / notif shade / quick action. Per-app gesture targets already exist in config; extend to system-level surfaces.

---

## 6. Privacy / Lockdown (OS-grade)

- **App locker** — accessibility intercept + biometric.
- **Per-app network gate** via `VpnService`. Tailscale UI already shipped — extend.
- **Incognito launch** — clear app data after session (root or device-admin scoped).
- **Sensitive-app hiding** behind hidden query (drawer already has filter hooks).

---

## 7. Communication Hub

Contacts + `CALL_PHONE` + SMS perms already granted.

- **Unified inbox** — SMS + missed calls + WhatsApp notif (via NLS) sorted by person.
- **Quick compose from drawer search** — "text mom dinner ready".
- **Frecency-ranked people** as a top-level drawer row, distinct from apps.

---

## 8. Focus / Mode System

- **Modes**: Work / Sleep / Travel — each swaps wallpaper, allowed apps, drawer filter, ringer.
- **Triggers**: time, location, calendar, NFC tag.
- Plumbing already exists: `WallpaperWorker`, `AppConfigStore`, accessibility.

---

## 9. Ranker Upgrades

You have an MLP + transitions table. Underused signal:

- **Time-of-day embedding** (cyclic sin/cos) if not already extracted.
- **Sequence model** — predict next app from last-3 sequence (transition table is ready).
- **Location buckets** — coarse, no GPS — wifi BSSID hash as a feature.
- **Negative feedback** — long-press → "not this" → pairwise hinge already supports it.

---

## 10. Sync & Multi-Device

The `server/` Bun service exists but currently does nothing (one hello route). Natural wins:

- **E2E-encrypted sync** of config + ranker weights across devices.
- **Drawer state mirror** to tablet / desktop (Tailscale already in).
- **Web companion** for budgets / spend — server already has a `logs/` dir.

Likely first server endpoints to build:

1. `/api/intent` — query → structured intent via Groq (latency).
2. `/api/title` — move `UrlTitleHelper` server-side (caching, JS render via headless).
3. `/api/wallpaper` — curated daily wallpaper, replaces the gist URL.
4. `/api/sync/{config,ranker,budgets}` — multi-device sync.
5. `/api/parse-sms` — LLM fallback for SMS shapes `SmsTransactionParser` misses.

---

## 11. Voice

- **Push-to-talk button** on home → on-device speech (`SpeechRecognizer`) → command palette query.

---

## 12. Dev-Quality / Infra Gaps

Noticed while scanning the tree:

- No tests dir visible. Neural ranker especially needs unit tests (feature extractor determinism, weight serialization).
- `:serviceProcess` for accessibility is good. Consider the same isolation for NLS to contain crashes.
- No crash reporting (Sentry / Firebase). For an OS-replacement use case, critical.
- `QUERY_ALL_PACKAGES` will flag a Play review if you ever publish — plan the declaration.

---

## Highest-Leverage Picks (if forced to pick 3)

1. **Command palette** — biggest UX delta; all infra exists.
2. **Workflows + modes** — turns the launcher into an ambient OS.
3. **On-device LLM intent router** — moat vs every other launcher.
