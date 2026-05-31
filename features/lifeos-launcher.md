# LifeOS Launcher — Feature Ideas

How FTW becomes a **LifeOS**: a single ambient surface that owns your context, command, and self-tracking — text-in / text-out, files-as-truth, no cloud dependency, glanceable on home. This doc proposes *new* directions; it is grounded in what the codebase already ships so each idea reuses existing infrastructure where possible.

> Companion docs: [`life-os-brainstorm.md`](./life-os-brainstorm.md) (raw idea dump), [`FTW 2.0.md`](./FTW%202.0.md) (OS-layer framing). This doc consolidates, dedupes, and prioritizes against the *current* code.

---

## Where FTW already is (so we don't re-propose it)

A scan of `app/src/main/java/com/vkpdeveloper/ftw/` shows the LifeOS spine is already partly built:

| Pillar | Already shipped | Backing code |
| --- | --- | --- |
| **Command palette** | Apps, contacts, calculator, currency, timezone, date-math, system commands, app actions/shortcuts, workflow runs, settings deeplinks, clipboard history, manual money log, web fallback | `data/SearchResult.kt`, `helper/SearchMatcher.kt`, `ranker/NeuralRanker.kt` |
| **On-device ranking** | MLP + transitions table, trains on-device, negative feedback | `ranker/` (`FeatureExtractor`, `NeuralRanker`, `RankerDatabase`) |
| **Finance / Life-log pattern** | SMS parse → overlay → Room → weekly JSON files → nightly reconciliation | `finance/` (NLS, repo, scheduler, `spents/`) |
| **Subscriptions** | Recurring charges, debit tracking, reminders | `finance/Subscription*.kt` |
| **Budget** | Income, investment target, rent, fixed payments, "money left" | `config/BudgetStore.kt` |
| **Habits** | 5 active, 21-day cycles, grace day, home day-sentence | `habits/` |
| **Workflows / agentic** | Triggers (time, charger, headset, BT, app, screen, unlock, boot) + actions (launch, URL, command, delay, chain, dial, SMS, toast) | `agentic/` |
| **Glance bar** | Battery, spend, alarm, steps (Health Connect) | `helper/GlanceBar.kt`, `helper/HealthSteps.kt` |
| **AI hook** | Detects installed AI apps, "Ask AI" file-share mode | `ai/AiAppDetector.kt`, `AskAi` in `SearchResult.kt` |
| **Clipboard** | History watcher + Room + drawer browser | `clipboard/` |
| **Accessibility / device admin** | Double-tap lock, system commands | `helper/MyAccessibilityService.kt`, `listener/DeviceAdmin.kt` |
| **Config as truth** | Everything user-facing mirrors to `config.json` | `config/AppConfig.kt`, `AppConfigStore.kt` |
| **Server** | Bun service skeleton (`server/`) — mostly idle today | `server/` |

The gap to a true LifeOS is not *more launcher* — it's **closing the loop**: capture more of life into the same file-backed log pattern, surface it glanceably, and let the agentic + ranker layers act on it.

---

## Design constraints (must hold for every idea below)

1. **Files-as-truth.** Any new tracked dimension is a flat file under `<root>/` (JSON or markdown), mirrored from a `Store`, exactly like `finance/` + `config.json`. Greppable, syncable, user-owned.
2. **Text-in / text-out.** Capture happens through the existing drawer query, not new UI surfaces, wherever possible. New `SearchResult` subtypes, not new screens.
3. **No cloud dependency by default.** On-device first. The `server/` is opt-in sync/LLM, never required.
4. **Minimal.** Each feature must justify its presence against digital-minimalism. No feature that *increases* time-in-launcher for its own sake.
5. **Schema discipline.** User-config → `AppConfig` + `AppConfigStore`. Pure state (caches, counters, hashes) → `Prefs` only. (Per `AGENTS.md` rule 7.)

---

## Tier 1 — Highest leverage (close the loop, reuse existing infra)

### 1.1 Universal "log anything" capture grammar
Generalize the manual-money-log pattern (`coffee 220`) into a **typed-log grammar** parsed in the drawer:

- `weight 72.4` → body log
- `mood 4 tired but ok` → mood log
- `water 250` → hydration
- `read 30 atomic habits` → reading log
- `j <text>` / `journal <text>` → append to today's markdown
- `did 30 pushups` → workout log

Each verb writes a timestamped line to its own weekly file (`<root>/logs/<kind>/YYYY-Www.jsonl`) using the **same repository + sync-worker shape** as `MoneyLogRepository` / `SpentsSyncWorker`. New `SearchResult.QuickLog(kind, payload, preview)` subtype; tap to confirm, identical to the money-log overlay UX. *Reuses:* SMS→overlay→Room→JSON pipeline, `SearchMatcher`, neural ranker.

**Why Tier 1:** one parser unlocks half of the `life-os-brainstorm` health/journal/learning list with zero new screens.

### 1.2 Today's agenda on home (calendar)
Pull next 2–3 events from the device `CalendarContract` and render them on `HomeScreen` as a text line, same treatment as the habits day-sentence. Add `next event` to the glance bar (`GlanceBar.buildParts` already iterates an ordered key list — add an `"agenda"` key). New `GlanceBarConfig` field + `agenda` workflow trigger ("15 min before event X").

**Why Tier 1:** calendar is the single biggest missing "ambient OS" signal; `GlanceBar` is built to extend.

### 1.3 Focus / Deep-work mode (modes system)
A `mode` is a named config bundle: allowed-apps allowlist, drawer filter, ringer/DND, wallpaper. `focus 25` from the drawer starts a Pomodoro that flips DND on and soft-blocks apps outside the allowlist via the **existing accessibility service** (intercept launch → show "you're in focus" instead). Modes (`Work` / `Sleep` / `Travel`) can be triggered by the **existing workflow triggers** (time, charger, BT).

**Why Tier 1:** `DeepModeManager.kt` and `MyAccessibilityService.kt` already exist; this is wiring, not new platform work. Directly serves the screen-time-reduction mission.

### 1.4 "Today's score" + streak board home surface
A computed glance line summarizing the day from data FTW *already has*: habits done, screen time (Digital Wellbeing chip already on home), spend vs. budget, steps. One number or a compact streak board. New `homeContent` value (`"score"`) alongside the existing `"apps" / "habits" / "off"`.

**Why Tier 1:** pure aggregation of existing data; no new permissions; reinforces the minimalism loop ("did I have a good day?").

---

## Tier 2 — Strong fit, moderate new work

### 2.1 Notification timeline (generalize the NLS)
`MoneyLogNotificationListenerService` already observes notifications for SMS-shaped finance events. Generalize it into a **searchable, dismissible notification log** (drawer mode like clipboard/subscriptions). Privacy-blur via the existing `PrivacyMode` CompositionLocal. *Reuses:* NLS, the clipboard-browser drawer-mode pattern (`ClipboardHistory` / `ClipboardBack` / `ClipboardItem`).

### 2.2 People / frecency layer
Contacts already searchable. Add a **frecency-ranked people row** (distinct from apps) and a lightweight contact-frequency log: "haven't talked to X in 14 days" nudge, birthday surfacing in glance bar. Capture is automatic from call/SMS intents the launcher already fires. New `SearchResult.Person`; reuse ranker for frecency.

### 2.3 Bills & savings goals (finance extensions)
Subscriptions infra (`SubscriptionStore`) already models recurring debits. Extend to:
- **Bill due dates** in glance bar ("rent due in 3d"), driven by `BudgetStore` fixed payments.
- **Savings goals**: named targets with progress, shown on home. New `GoalsStore` mirroring to `config.json` (`goals: [...]`).

### 2.4 Daily / weekly review report
Auto-generate a markdown summary (`<root>/reports/YYYY-MM-DD.md`) at day-end: apps used, spend, habits, steps, logs captured. Runs in a `WorkManager` job alongside the existing nightly `MoneyLogReconciliationReceiver`. Optionally drop into an Obsidian/Logseq vault folder if the user points `<root>` there — already true since everything is files.

### 2.5 Countdown / time-until widget
`days until <date>` parsed by the existing `DateMathHelper`; pin chosen countdowns to home/glance. Trivial extension of `SearchResult.DateMath`.

---

## Tier 3 — Bigger bets / moat

### 3.1 On-device LLM intent router
The README + `FTW 2.0.md` call this the moat. Query → structured intent via Gemini Nano (on-device) or the opt-in `server/` `/api/intent` (Groq) fallback. The **ranker still picks the target**; the LLM only classifies fuzzy queries ("remind me to call mom at 6" → workflow create). New `server/` endpoints already sketched in `FTW 2.0.md` §10.

### 3.2 Spaced-repetition / learning streaks
`review` pulls today's cards from `<root>/cards/`, swipe-to-rate recall. Learning streaks reuse the habits cycle logic (`StreakCalculator`) but for skill-building. Pure files; SM-2 algorithm runs on-device.

### 3.3 Location-light context (no GPS)
Coarse context from Wi-Fi BSSID hash as a ranker feature *and* a mode trigger ("at home network → relaxed mode"). Listed in `FTW 2.0.md` §9 as an underused ranker signal. Privacy-preserving (hash only, never raw).

### 3.4 E2E-encrypted multi-device sync
The `server/` Bun service exists but is idle. First real job: sync `config.json` + ranker weights + logs across devices, encrypted client-side. Because everything is already files, a **web companion** to view spend/habits/logs from the synced folder is a small additional surface.

### 3.5 Webhook / Tasker interop for workflows
Workflow engine already has rich triggers/actions. Add an **inbound webhook trigger** (opt-in local listener or via `server/`) and intent round-trips with Tasker/MacroDroid — turns FTW into the automation hub on-device.

---

## Explicitly out of scope (keep it minimal)

- Heavy in-launcher dashboards / charts beyond a single glance line. Reports go to markdown files, not on-screen analytics.
- Anything that adds icons or visual clutter to home. Text-only.
- Always-on GPS, mass background scraping, or cloud-required features.
- Social feeds, gamification beyond a quiet streak/score line.

---

## Suggested first slice (if building one thing)

**Tier 1.1 (log-anything grammar) + 1.4 (today's score).** Together they close the capture→surface loop using only the existing finance pipeline, `SearchMatcher`, ranker, and home-content switch — no new permissions, no new screens — and they make the "Life**OS**" claim real: FTW now records life and reflects it back, all in plain files you own.
