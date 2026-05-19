# Life OS Brainstorm

Ideas for turning FTW into a "launcher as Life OS" — everything text-in/text-out, stored as plain files, no cloud dependency, glanceable on home.

---

## Health & Body

- **Sleep tracking integration** — pull sleep data from Health Connect, show "slept 7h 20m" on home
- **Water intake tracker** — quick-log from drawer (`water` or `250ml`), daily target with progress
- **Fasting timer** — start/stop from drawer, show elapsed time on home glance bar
- **Mood check-in** — once-a-day prompt (or manual via drawer), track over time
- **Workout log** — type `pushups 30` or `run 5km` to log, weekly summary
- **Medication reminders** — configurable times, mark-done from notification
- **Body metrics** — weight/body-fat log via drawer, trend line in settings

## Productivity & Focus

- **Pomodoro / focus timer** — `focus 25` starts a 25-min session, blocks app launches outside allowlist
- **Daily intentions** — set 1–3 things each morning, shown on home, check off through the day
- **Time-blocking** — define blocks in config, launcher shows "you should be doing X right now"
- **App budgets** — per-app daily time limits, soft warning → hard block
- **Deep work mode** — one-tap mode that enables DND, blocks social apps, starts a timer
- **Weekly review prompt** — Sunday evening notification to reflect on the week

## Knowledge & Learning

- **Daily quote / word of the day** — shown on home, rotates from a local file you curate
- **Spaced repetition flashcards** — type `review` to get today's cards, swipe to rate recall
- **Reading log** — `read "Atomic Habits" 30min` logs reading time, tracks books in progress
- **Learning streaks** — like habits but specifically for skill-building (Duolingo-style tracking without Duolingo)

## Finance (extensions)

- **Subscription tracker** — list recurring charges, show "₹X/month in subscriptions"
- **Net worth tracker** — manual monthly log of assets/liabilities, trend over time
- **Bill due dates** — upcoming bills shown in glance bar, reminders
- **Savings goals** — named goals with targets, progress shown on home
- **Expense forecasting** — based on past patterns, "you'll likely spend ₹X this month"

## Journaling & Reflection

- **Quick journal** — type `journal <text>` to append a timestamped entry to a daily markdown file
- **Gratitude log** — `grateful <thing>` appends to a gratitude file, streak tracked
- **End-of-day summary** — auto-generated: apps used, money spent, habits done, steps taken
- **Weekly/monthly reports** — generated markdown summaries you can read or export

## Relationships & Social

- **Contact frequency tracker** — "you haven't talked to X in 14 days" nudges
- **Birthday reminders** — pulled from contacts, shown in glance bar when upcoming
- **Relationship tiers** — tag contacts as close/medium/distant, different reminder cadences
- **Quick check-in templates** — type `checkin mom` → sends a pre-written "thinking of you" SMS

## Calendar & Time

- **Today's agenda** — pull from device calendar, show next 2–3 events on home
- **Countdown timers** — "42 days until trip" shown on home
- **Time spent today** — breakdown by category (work/personal/social) based on app usage
- **Weekly time audit** — pie chart of where your hours went

## Systems & Automation (workflow extensions)

- **Location-based triggers** — arrive at gym → start workout timer, arrive home → enable relaxed mode
- **Conditional workflows** — if screen time > 3h, block social apps
- **Recurring workflows** — run every Monday at 9am
- **Webhook triggers** — receive a push from IFTTT/Zapier/n8n to trigger a local workflow
- **Tasker/MacroDroid interop** — send intents back and forth

## Data & Sync

- **Daily data export** — auto-generate a daily JSON/markdown snapshot of all tracked data
- **Cross-device dashboard** — since everything is in files, a simple web viewer for the synced folder
- **CSV export** — for any tracked metric (spends, habits, mood, sleep)
- **Obsidian/Logseq integration** — journal entries and daily summaries written as markdown in your vault folder

## Minimal "Widgets" on Home

- **One-line mantra** — a personal phrase you set, always visible
- **Progress bars** — habit completion %, budget remaining %, focus hours today
- **Streak board** — all active streaks (habits, journal, reading, exercise) in one glance
- **"Today's score"** — a computed number based on habits done, screen time, spend, exercise

## Meta / Self-improvement

- **Personal scorecards** — define your own metrics, rate yourself weekly
- **Goal tracking** — quarterly goals broken into weekly milestones
- **Decision log** — `decide <choice> because <reason>` — searchable later
- **Values reminder** — configurable principles shown randomly or on unlock
