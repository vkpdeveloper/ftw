# AI agents

CalmOS on the computer runs a small MCP server, so an AI agent on that computer can use the paired phone: read its screen, tap, type, scroll and open apps, and work with notifications, texts, calls, contacts, files, photos, music, volume, Do not disturb, the clipboard and links.

It is off until you turn it on, on both sides, and every agent gets its own key.

## Turn it on

1. On the computer: Settings > AI agents > Let AI agents use your phone.
2. On the phone (full build of CalmOS): Settings > Computers > (this computer) > AI agents, and Control from computers.
3. On the computer: Settings > AI agents > Connect an agent, then pick your agent. Agents found on this computer come first, with a check mark when CalmOS is already in their settings.

The server listens at `http://127.0.0.1:47813/mcp` on this computer only. Each agent gets its own key (`Authorization: Bearer calmos_…`), named after it: the phone shows that name while the agent works and when it needs you. Only a hash of the key is kept, so the key is shown only while the setup is open; Make a new key gives a fresh one.

## Connecting an agent

Picking an agent offers three ways, easiest first:

- **Install**: CalmOS makes a key and adds itself to the agent for your user, in every project. For agents with their own MCP command it runs that command (arguments passed as a list, never through a shell); for the others it edits only the `calmos` entry of the agent's own settings file, keeps everything else in the file as it was, saves a `.calmos.bak` copy next to it first, and replaces the file in one step. Install again puts in a new key and stops the old one. It writes only the known file of a known agent, never a path from anywhere else.
- **Command**: one line for a terminal, with the key in it, where one line can do it safely: the agents with their own MCP command (it removes any old `calmos` entry, then adds the new one) and Codex (it appends the block only when the file has none). For the others, the file and the lines to add to it.
- **Prompt**: a short prompt to paste into the agent, which then adds the server itself, checks its MCP list and says whether it needs a restart. This also works for agents CalmOS doesn't know.

Removing an agent in Settings stops its key at once. When CalmOS installed it, Remove from (agent) also takes the `calmos` entry out of that agent's settings.

| Agent | Install | Where |
| --- | --- | --- |
| Claude Code | `claude mcp add --scope user --transport http calmos <url> --header "Authorization: Bearer <key>"` | `~/.claude.json` |
| Codex (command, and Codex in the ChatGPT app) | Settings file | `~/.codex/config.toml` (`$CODEX_HOME`): `[mcp_servers.calmos]` with `url` and `http_headers` |
| OpenCode | Settings file | `~/.config/opencode/opencode.json(c)`: `mcp.calmos` (V1 layout, read by every version), or `mcp.servers.calmos` when the file already uses the V2 layout; `type: "remote"`, `oauth: false`, `headers` |
| Antigravity (app, IDE and `agy`) | Settings file | `~/.gemini/config/mcp_config.json`: `serverUrl`, `headers` |
| Grok Build (formerly Cursor; app and `grok`) | Settings file | `~/.cursor/mcp.json`: `url`, `headers` |
| GitHub Copilot (VS Code agent mode, Copilot CLI) | Settings file | `~/.copilot/mcp-config.json` (`$COPILOT_HOME`): `type: "http"`, `url`, `headers`, `tools: ["*"]` |
| Devin Desktop (formerly Windsurf; also `devin`) | Settings file | `~/.config/devin/mcp_config.json` (`%APPDATA%\devin\mcp_config.json` on Windows): `url`, `transport: "http"`, `headers` |
| Zed | Settings file | `~/.config/zed/settings.json`: `context_servers.calmos`, `url`, `headers` |
| Cline (command line) | `cline mcp add calmos <url> --transport http --header "Authorization: Bearer <key>" --yes` | `~/.cline/data/settings/cline_mcp_settings.json`: `type: "streamableHttp"` |
| Goose | Settings file | `~/.config/goose/config.yaml`: `extensions.calmos`, `type: streamable_http`, `uri`, `headers` |
| Amp | Settings file | `~/.config/amp/settings.json`: `amp.mcpServers.calmos`, `url`, `headers` |
| Kiro | Settings file | `~/.kiro/settings/mcp.json`: `url`, `headers` |
| Factory Droid | `droid mcp add calmos <url> --type http --header "Authorization: Bearer <key>" --no-oauth` | `~/.factory/mcp.json`: `type: "http"`, `oauth: false` |
| Pi (1.0 or later, MCP built in) | Settings file | `~/.pi/agent/mcp.json`: `url`, `headers` |
| Crush | Command or prompt | One line appended to `~/.config/crush/crushrc`: `mcp add calmos --type http --url <url> --header Authorization 'Bearer <key>'` (older versions: `crush.json`) |

When an agent's command isn't found (or on Windows, where those commands are scripts), Install writes its settings file instead. Finding agents: their command on the PATH a login shell would have (plus Homebrew, `~/.local/bin`, npm, bun, cargo, nvm and the agents' own folders), their app in `/Applications` or `~/Applications`, or their settings folder.

Taken off the list: Gemini CLI, which Google replaced with Antigravity CLI in 2026 (its MCP settings moved to Antigravity's file above).

Not listed: Claude Desktop, whose remote connectors connect from Anthropic's servers and so can't reach a server on 127.0.0.1, and Continue, whose docs show no way to send a header to an MCP server. The prompt for another agent covers any client that speaks Streamable HTTP:

```json
{"mcpServers":{"calmos":{"type":"http","url":"http://127.0.0.1:47813/mcp","headers":{"Authorization":"Bearer <key>"}}}}
```

The formats come from each agent's own docs; the code is `apps/desktop/src/shared/agentapps.ts` (formats, commands, prompts) and `apps/desktop/src/main/mcp/agentconfig.ts`, `agentinstall.ts` (finding agents, editing files).

## Tools

The screen loop, which is what most tasks use:

| Tool | What it does |
| --- | --- |
| `read_screen` | Lists the screen, one element per line: `[12] ImageButton desc="Send" click`. The number is how the agent points at it. A tappable row shows its text on one line (`[7] "Mom" · "See you at 3" click`); lists and sliders show their box in screen pixels, for swipes. Indented by nesting. |
| `tap` | By element number (best), by text, or by x and y. `long: true` presses and holds. |
| `type_text` | Into the focused field or an element; empty text clears it; `submit` presses the keyboard's action key. |
| `scroll`, `swipe` | Scroll a list by direction, or drag between two points. `swipe` with `zoom` (`in` or `out`) pinches with two fingers instead, round an element or the screen's middle. |
| `press_key`, `navigate` | Keys in the focused field; back, home, recents, notifications, quick settings. |
| `open_app` | By name or package name. |
| `do_steps` | Up to 20 of the screen steps above (tap, type, scroll, keys, back and home, open an app, an app action, wait) in one call (10 on phones older than direct tools), each settled before the next, for sequences the agent can predict. Each step gets the same checks as on its own, and it stops at the first one that fails or is yours. |
| `app_actions`, `run_app_action` | What up to 5 apps can start on in one step, skipping taps, and starting one: Maps navigation, a WhatsApp chat, a text, mail or calendar event typed in (never sent), and the app's own shortcuts and Android App Actions. Shortcuts need CalmOS as the home app. Payment and locked apps list nothing. |
| `wait`, `find` | Wait for something to load (optionally until some text shows; newer phones watch for the text themselves, older ones are read less and less often); list only the elements that hold some words. |
| `wait_for` | Wait, on the phone, until a step handed to you ends, an app is installed or open, some text shows or leaves, or the phone is unlocked. The phone watches for it itself, so the agent doesn't read the screen over and over. One call returns within 50 seconds with one line: done, cancelled, the screen moved on, or "Still waiting", and the agent calls again until its timeout (5 minutes unless it asks for longer). |
| `hand_off` | Hand you any step only you can do, such as typing a code sent to you by text, signing in or a CAPTCHA, with a short reason. The phone shows it with Done and Cancel, and the agent waits with `wait_for`. |
| `screenshot` | A JPEG of the screen, for games, maps, pictures and canvases where the element list says little. `tap` and `swipe` take `coords: "screenshot"` to use its pixels. |
| `draw_on_screen`, `clear_drawing` | Draw on the phone for you to see: circle, box, highlight, underline or strike through an element, spotlight it (the rest of the screen dims), point an arrow at it, number the steps of a walkthrough with badges (1, 2, 3), stamp a tick or a cross, draw a line or path, or write words such as a sum's answer. The pointer draws each mark; they clear by themselves after 15 s (`clear_after` sets the seconds; 0 keeps them until cleared or the agent's next action), a mark drawn again with the same id replaces it (to make words bigger), and a new spotlight replaces the last. Needs Settings > Labs > Show pointer, and draws on your screen, not the test display. |
| `test_pointer` | Only when you ask to see the pointer's motions: plays the ones named (such as `zigzag` or `pinch`), or `all`, as animation alone, with nothing on the phone touched, and says which played. Needs Settings > Labs > Show pointer; with it off, it says so and plays nothing. |

Every action waits for the screen to settle and returns the new screen, so the agent reads, acts and reads again in one round trip. Settling counts only the app in front's own changes (not the status bar or the keyboard), ignores views that keep ticking (clocks, typing dots, seek bars) and waits while a loading spinner shows, up to 3 seconds (5 after opening an app).

How long agents' calls take shows in Copy stats on the phone screen's delay panel, as a "Phone agents" block: per tool, the round trip and the phone's own time to act, settle and read the screen.

Everything else: `phone_status`, `list_apps`, `list_notifications`, `open_notification`, `dismiss_notification`, `reply_notification`, `notification_action`, `list_text_threads`, `read_text_thread`, `send_text`, `call`, `answer_call`, `decline_call`, `call_log`, `search_contacts`, `list_files`, `search_files`, `recent_photos`, `get_photo`, `media_control`, `set_volume`, `set_dnd`, `ring_phone`, `unlock_phone`, `set_clipboard`, `open_link`. Each needs the matching switch for this computer under Settings > Computers on the phone; when one is off, the tool says which.

## Phones and app installs

Agents use CalmOS for anything about "my phone" or "my Android phone", or for testing or checking something on a phone, without being told to.

- `list_phones` lists the phones connected to this computer, with their model, how they connect and which one is in use.
- Every tool takes an optional `device`, a phone's name or part of it. With one phone connected, tools use it. With several and no `device`, a tool answers with the list and tells the agent to ask you which one, then call again with `device` set. The agent keeps using that phone until it picks another.
- `install_app` sends an APK from this computer to the phone and opens Android's Install screen (with Dev Mode on, agents use `dev_install` instead; see below). Tapping Install stays with you: the phone shows a notification that takes you there. Once it's installed, the agent opens and drives the app with `open_app` and the screen tools. Full build only, and it needs AI agents for this computer.

## Dev Mode (Labs)

For testing apps you build. Turn on Settings > Labs > Dev Mode on the phone (full build only), with AI agents for the computer on. The phone then lists the `dev` feature and agents get ten more tools. Everything works over every route the phone is linked by: Wi-Fi, Tailscale, the relay and USB.

| Tool | What it does |
| --- | --- |
| `dev_status` | How Dev Mode reaches the phone. It leads with installs, which are always ready (Android may ask you once to allow installs from CalmOS), then whether logs and the shell are there (USB cable or debugging lane), the test apps and the run under way. |
| `dev_install` | Sends an APK and installs or updates it with no tap from you. Over the USB cable when there is one (`adb install`), else the phone installs it itself: through its debugging lane when that's on, otherwise with Android's installer, which updates a test app silently and has CalmOS press Install for a first install. The app becomes a test app. |
| `dev_start` | Starts a run: the phone watches the app for "keeps stopping" and "isn't responding" dialogs and for it closing back to the home screen, and every tool call, screenshots included, is recorded. Opens the app fresh, on the test display when it can (below). `record`: `off` (the default), `steps` for a step film at `dev_finish`, or `video`, which for now also gives the step film and says so (Screen recording, below). |
| `dev_check` | Records one thing the agent verified, passed or failed. With Show pointer on and the app on your screen (not the test display), the pointer stamps a tick or a cross for it. |
| `dev_finish` | Ends the run and writes `report.md`, `report.json`, the screenshots and any crash and app logs to `~/CalmOS/Dev runs/<package>/<when>/`, and returns the verdict, the crashes and the report's path. It puts back the test switches the run set (below) unless the agent passes `keep_switches: true`. A run with `record` on, or one that failed, with screenshots also gets a step film: the answer adds `Film: <path>` and `report.json` gains `film` (and `record`). |
| `dev_logs` | logcat: a test app's own lines, or its crashes from the crash buffer (other processes' crashes, such as old system ones, are left out; with no package it uses the run's app). Needs the cable or the debugging lane. |
| `dev_shell` | One adb shell command as a list of words, from a fixed set: `pm`, `am` and `cmd` for test apps, `dumpsys`, `settings get` (and `put` for animation scales and font size), `wm`, `logcat -d`, `getprop`, `pidof`, `run-as`, `monkey`. Anything that acts on an app must name a test app. Needs the cable or the debugging lane. The commands behind the newer test switches (`wm density <dpi>` or `reset`, 0 or 1 for `system show_touches`, `system pointer_location` and `global always_finish_activities`, `cmd locale set-app-locales` for a test app, `setprop debug.layout true` or `false`) are in the shell policy for the phone's own use, but `dev_shell` refuses them and points to `dev_switch`, which keeps what they were and puts them back. The phone (`DevShellPolicy.kt`) and the computer (`devpolicy.ts`) keep the same policy, both tested against `docs/dev-policy-vectors.json`. |
| `dev_switch` | Flips a test switch on the whole phone through the phone's debugging lane: `dark` (`dark`, `light`, `system`), `font_scale` (0.85, 1, 1.15, 1.3; 1.5 and 2 on Android 14+), `density` (`smaller`, `default`, `larger`, `largest` or a dpi from 72 to 1000), `app_locale` (a test app's language, such as `hi` or `en-US,fr`, or `system`; Android 13+; `package` names the test app, the run's by default), `animations` (`off`, 0.5, 1, 2, 5, all three scales), `show_taps`, `pointer_location`, `dont_keep_activities`, `layout_bounds` (`on`, `off`). `restore: true` puts back one setting, or all of them with no `setting`. A switch set inside a run is recorded as a run event. |
| `check_accessibility` | Checks the screen the agent acts on (its run's test display, or the phone's) for accessibility problems and lists each with the element number `read_screen` gives it (call `read_screen` before acting on one of those numbers): no label (something to press with no text, description or label), small tap target (under 48 × 48 dp, unless a bigger pressable row around it takes the tap), image without description, field without label (no hint, description or label), duplicate labels (pressable views side by side with the same words) and off-screen focus (a view that takes focus placed outside the screen, not in something that scrolls). Inside a run, `dev_finish`'s `report.md` gets an Accessibility section with each screen's issues, each once. Works on any app `read_screen` can read; payment, banking and locked apps stay off-limits and password fields are never read. Contrast isn't checked yet. Needs a phone that lists `devInspect`. |
| `dev_reset` | Clears a test app's data, stops it or uninstalls it. Needs the cable or the debugging lane. |

What stays with you:

- Android asks once to let CalmOS install apps ("Install unknown apps"), and Play Protect may ask to scan a new app. CalmOS never answers either; `dev_install` reports that it waits on you.
- CalmOS presses Install only in Android's own installer, only while a Dev Mode install of that app waits, and only on a screen that names it.
- An app that `dev_install` installs becomes a test app by itself. Only test apps can be cleared, stopped or uninstalled, or named in `dev_shell` commands that act on an app; you add apps already on the phone under Labs > Dev Mode > Test apps, and remove them there. An app uninstalled through Dev Mode stops being a test app.

### Test switches

Labs > Dev Mode > Test switches has the settings testers flip all day: dark mode, text size, display size, a test app's language, animations, show taps, pointer location, don't keep activities and layout bounds, with chips or switches, and a header like "3 changed · Restore all". Agents flip the same ones with `dev_switch`. They need the debugging lane; without it the rows are off and say so. They change the whole phone, not just the test app (an app's language is the one exception: only that test app changes, and Android forgets it when the app is uninstalled).

- Before the first change of each setting, the phone reads and keeps what it was. The phone keeps this, not the computer: a computer that goes away leaves the change in place, but the phone still knows what it was and its notification offers Restore.
- While anything differs, a quiet ongoing notification says what ("Test switches on: Dark, Text 1.3×, Animations off"), with Restore and Open. It comes back after the phone restarts. Layout bounds is gone after a restart anyway, so it drops off the list then.
- Restore, turning Dev Mode or the lane off, and Forget on the lane put everything back, newest change first. A setting you changed by hand since (in Android's own Settings) is left as you set it, and Restore says so. If the lane can't be reached, the list and the notification stay and say to reconnect the lane; if the lane was forgotten for good, Forget the list on the card takes the notification away and leaves the settings as they are.
- `dev_finish` puts back what its run set, unless the agent passed `keep_switches: true`. If that fails, the run still finishes and the agent is told the notification still offers Restore.
- Dark mode on the phone's own schedule (custom times or bedtime) isn't changed, since the lane can only put back dark, light or system.
- Layout bounds shows in apps after they restart. Display size redraws CalmOS's own screens too.
- Wi-Fi, mobile data and other network settings are never among them.

Protocol: `dev.switch {setting, value?, pkg?, restore?, keys?}` answers `{changed: {key: {before, now}}}` (an app's language is keyed `app_locale:<package>`; on restore, `now` is the value put back, with `left`, `failed`, `laneGone` and `text`). Setting needs an agent session; restore doesn't, since it only undoes. `dev.status` gains `switches {key: {before, now}}`, and the phone lists the `devSwitches` feature while Dev Mode is on.

### Inspect

Labs > Dev Mode > Inspect test apps (or Inspect on a test app's long-press sheet, which also opens it) puts the same check on the phone, for you. Over a test app it outlines every element in a thin line (amber where the check found a problem), with a small panel you can drag up and down:

- Pick tints the whole screen for one tap: the element under your finger is selected and the tint goes. It's the only time Inspect takes a touch; the outlines never do.
- Previous and Next step through the elements. The selected one shows its class, id, text, description, hint, bounds in px, size in px and dp, flags (clickable, long-clickable, focusable, enabled, checked, scrollable), its path and its issues, with Copy id. A password field shows only "password field". An element with no id says "No id. In Compose, set testTagsAsResourceId = true to see test tags here."
- Issues lists the screen's problems ("4 issues on this screen", or "No issues found on this screen."); tap one to select it.
- Close turns it off. It also turns off after 10 minutes with nothing changing on the screen, and when Dev Mode goes off.

It draws only over test apps, and only their own windows; over any other app it draws nothing and the panel says "Inspect works on test apps." It reads the screen the way agents do, again on each change but at most twice a second, and only while it's on. It needs CalmOS's accessibility service on (the full build's). It shows on the phone's screen, not on a test display; agents use `check_accessibility` there. Web content shows only as far as accessibility exposes it, and a screen of more than 6000 views shows the first 6000.

Protocol: `dev.inspect {test_display?}` answers `{pkg, app, activity?, w, h, density, nodes, issues: [{i?, rule, text}], cut?, web?}`, with `nodes` as `agent.screen` sends them; the phone lists `devInspect` while Dev Mode is on.

### Screen recording

Two kinds, both off unless asked for, and both kept where they were made: nothing is uploaded.

- Step film (computer). With `record: "steps"` on `dev_start`, or in any run that ends `fail`, `dev_finish` writes `film.mov` in the run folder: the run's step screenshots one after another, a second each (the last two), each with its step under it ("Step 3 of 12 · 0:07", then `tap "Sign in" (failed)`). The pictures are drawn in a hidden window and put in a MOV movie as JPEG pictures, so it opens with a double-click on the Mac and takes seconds to make, not the run's length. A run of more than 300 screenshots keeps its first and last and an even spread between. Where the movie can't be made, the film is `film.html` beside the screenshots, a flip-book that plays by itself in a browser (arrows step, space plays or pauses). A run with no screenshots gets no film, and with `record` on the answer says so. Agents should take screenshots where the film should show something.
- `record: "video"` is meant for a real video of the phone's screen during the run, built from the stream the phone screen window already uses. That needs the computer to keep a mirror stream per phone without its window, so it isn't there yet: a run asking for it gets the step film, and `dev_start` and `dev_finish` say so.
- Hand recording (phone). On a test app's long-press sheet, Record while testing records the phone's screen to a video on the phone while you test (Dev Mode on, full build). Android asks first in its own dialog, and you tap Start: CalmOS never presses that dialog for a recording, though it may for a computer's phone screen window. Where Android offers it (Android 14 and later on most phones), that dialog lets you record one app only, so notifications and other apps stay out; an app can't pick that choice for you. The test app opens as recording starts. A notification says it's recording, with how long and Stop, beside Android's own mark; Stop recording on the sheet stops it too, as do Dev Mode going off and 10 minutes. The video is H.264, 720 px on its long side, 30 frames a second, about 30 MB a minute, in Movies/CalmOS. If the phone turns, the video keeps its first shape and Android fits the turned screen inside it with bars. Screens an app keeps private (password fields) record as black. When it stops, a notification offers Share, Send to computer (CalmOS's own sending, as from the share sheet, when a computer is paired) and Delete, and says why it stopped when it wasn't you ("Recording stopped: phone storage is full.", "Android stopped the recording"). Labs > Dev Mode > Recordings lists them with their size, plays one when tapped, and deletes; the last 20 are kept. Android records one screen at a time, so it doesn't start while the phone's screen is shown on a computer, and a computer can't start showing it while a recording runs; each says so.

Protocol: none new for the step film. The phone lists `devRecord` while Dev Mode is on, and `dev_status` then tells agents that you can record a test app on the phone.

### Installing by dropping an APK

You can do what `dev_install` does by hand: drop an `.apk` on the phone screen window on the computer. With Dev Mode on and AI agents on for that computer, it is installed instead of copied, the same way (over the USB cable when there is one, else the phone installs it itself), and becomes a test app. The card over the top of the screen says "Installing todo-debug… 45%" while it goes, then "Installing on the phone", and the window and a banner on the computer say how it went: "Installed Todo 1.4.2 (142)", "Waiting for you on the phone: allow installs from CalmOS", or "Couldn't install …" with Android's reason in plain words (signed with a different key than the build on the phone, needs a newer Android, no build for this phone's processor, older than the build on the phone, the phone is out of space). Stop cancels an APK still on its way. Several files dropped at once go one at a time: APKs are installed, the rest copied to Downloads/CalmOS as before.

Without Dev Mode (it's off, the phone has the Play build, or AI agents are off for that computer), an APK is copied like any other file, and the banner says how to have it installed next time. Nothing about "Install unknown apps" or Play Protect changes: those stay with you, as above.

These installs are yours, not an agent's: they need no agent session, so no agent shows as using the phone, and the phone records them as from "CalmOS". Protocol: `dev.install` and `dev.adopt` with `person: true` (and `agent: "CalmOS"`), which the phone takes with no agent session while Dev Mode is on; it lists the `devDrop` feature then, and the computer installs by dropping only when the phone lists both `dev` and `devDrop`.

### Without the cable or the lane

Agents never need to ask you to turn the lane on. `dev_status` tells them installs are ready, and lists what's missing (`dev_logs`, `dev_shell`, `dev_reset`, `clear_data`, `grant_permissions`, logcat in the report) as a note to put in `dev_finish`'s summary. They install with `dev_install`, test with the screen tools, and the phone still watches for crashes and freezes. To restart the app without the lane, they go home, swipe it away in recents and open it again.

### The debugging lane (optional, Android 12 and newer)

The phone talks to its own Wireless debugging as an adb client, so agents get logs, the shell, silent first installs and granted permissions without a cable. Turn on Labs > Dev Mode > Debugging lane, then Pair: CalmOS opens Developer options and posts a notification; in Wireless debugging tap "Pair device with pairing code" and type the six digits into the notification's reply. CalmOS keeps its own adb key (wrapped by the Android keystore) and, once paired, grants itself `WRITE_SECURE_SETTINGS` through adb, which it uses only to turn Wireless debugging back on after Wi-Fi drops. Wireless debugging needs Wi-Fi; without it, or before pairing, everything above still works except the tools that say they need the lane. Forget in Labs drops the key.

### The test display (optional, Android 11 and newer)

Turn on Labs > Dev Mode > Test display and a run's app opens on a hidden screen of its own that CalmOS makes, so you can keep using the phone while an agent tests. `dev_start` takes `display`: `auto` (the default) uses the test display when it can and your screen when it can't, `test` insists on it, `phone` uses your screen. It is only for app testing: only the calls an agent makes inside its own Dev Mode run (between `dev_start` and `dev_finish`) act on it, and only test apps open there. That agent's calls outside a run, and every other agent's, act on your screen as usual. If another app opens on it (a link the test app follows), the agent's actions there are refused, apart from Back and `open_app` for a test app, and it is told to go Back. Two agents with the same name keep separate runs, and a computer too old to name the display on its run's calls can't open one. Inside the run, its calls act on it: the element list, taps, swipes and typing (Android 11+ sends accessibility gestures to any display), screenshots (CalmOS keeps the display's latest frame itself), Back (through the debugging lane, or `adb shell input -d <id> keyevent 4` over the cable, since Android's own Back can reach your screen) and `open_app` for test apps. `dev_finish` closes it, as do Stop, its computer going away (a switch to another route keeps it), turning the option or Dev Mode off, and 15 minutes with no call from that agent's run; the app on it is closed with it.

### Several agents at once (Multi test display)

Turn on Labs > Dev Mode > Multi test display (under Test display; off by default) and each agent's run gets a test display of its own, up to 5 at once, so a Claude and a Codex session, two of either, or more, can each test an app side by side. Off, one run at a time has the test display, as before.

- One package is tested in one run at a time. Two builds of an app with different package names (`com.example.todo` and `com.example.todo.beta`) run side by side.
- Every run is known: `dev_status` lists your run and every other agent's run under way, with each app's name, package, version (versionName and versionCode), agent, display and how long ago it started. `dev_start` for a package another run is testing, or with every test display taken, doesn't start: it says to wait and lists the runs under way, so the agent can pick another build or wait. A run with no call for 15 minutes holds nothing.
- Runs never share the phone's own screen: with no test display, a second run there waits too, and a test display that fails to open doesn't fall back to a screen another run is using. A run quiet for 15 minutes on the phone's screen is ended when another run takes it, and its agent is told on its next call. Starts on one phone go one at a time, and `open_app` on a test display can't open an app another run is testing.
- Each display's actions take turns only with that display's, and a display's settle reads only its own screen's changes, so one agent never waits on another's app.
- The phone has one keyboard, which types into whichever display's field was tapped last. So typing and keys from two runs go one at a time, and a run's keys are refused, with nothing typed, when another run's tap has just moved the keyboard to a field on another display: the agent taps its field again.
- Each display keeps three frames the size of the phone's screen (about 30 MB at 1080 × 2400), and each runs its own app, so five at once can make Android close apps in the background on a phone short of memory. Stop on the phone ends every agent of that computer, and a question the phone asks you pauses them all.

What Android allows without root:

- Only the shell may open another app on a display an app made. So opening apps there needs the debugging lane (the phone runs `am start --display`) or the USB cable (this computer runs it with adb). With neither, `dev_status` says so and runs use your screen. It works the same over Wi-Fi, Tailscale, the relay and USB, since the lane or the cable does the opening.
- Whether accessibility lists the test display's windows is the phone's to decide. `dev_start` says what it saw: with no element list, agents use `screenshot` and coordinates, and taps go through the debugging lane's `input` when Android won't take the gesture.
- Android's keyboard comes up on your screen, not the test display; `type` sets a field's text without it. Home, recents, the notification shade and quick settings belong to your screen and are refused there. Intents and app actions open on your screen, so agents use `dev_shell` with `am start --display` instead.
- The Developer options switch "Simulate secondary displays" isn't used: it draws over your screen and accessibility doesn't read it.

## Safety

- Off by default: the switch on the computer, AI agents for this computer on the phone, and a key per agent. Removing an agent in Settings stops its key at once.
- The server listens on 127.0.0.1 only, answers only requests addressed to 127.0.0.1 or localhost, and turns away any request that comes from a web page.
- While an agent works, the phone shows a notification naming it, with Stop. Stop cuts that computer's agents off; they get back in only if you allow it on the phone.
- Agents work in Auto, the only mode: what you ask your agent for just happens, sending, posting, texting, calling and replying included.
- A few steps stay yours: installing or removing apps (except test apps in Dev Mode, below), paying or buying, typing card numbers, PINs, CVVs or passwords, and security, lock screen, accessibility, account and permission settings. The phone doesn't do them; it shows you a notification saying what's left, and the agent waits with `wait_for` until you've done it, then carries on. Ask for "install Spotify, open it and play a song" and the agent opens the Play Store, hands you Install, waits for Android to say Spotify is installed, then opens it.
- More than 20 messages in a minute waits for your OK on the phone, for up to a minute; no answer means no.
- Payment and banking apps, and apps behind App lock, are off-limits: no reading, no screenshots, no actions. Password fields are never read or typed.
- The phone holds its screen on while an agent's call is under way and for 45 seconds after its last one, then lets it sleep as it would on its own. The computer ends an agent's session on the phone (`agent.end`) once it made no call for a minute, which drops the phone's notification; its next call starts a new session, where element numbers from before need a new `read_screen`. The phone ends a session on its own after 5 minutes without a request, as before.
- A locked phone or a screen that is off is refused until you unlock it. `unlock_phone` turns the screen on and brings up the phone's own unlock step, so face unlock can open it; it never types a PIN or gets past the lock.

## Protocol

JSON-RPC 2.0 over `POST /mcp` with JSON replies (no server-sent events): `initialize`, `ping`, `tools/list`, `tools/call`, notifications and batches. The desktop turns each tool into the phone's `agent.*` requests (`agent.start`, `agent.screen`, `agent.act`, `agent.open`, `agent.batch`, `agent.screenshot`, `agent.ask`, `agent.end`; their answers carry the phone's own timings in `ms`) or into the link's existing requests. The code is in `apps/desktop/src/main/mcp`.

## Steps handed to you

Every step handed to you shows on the phone with Done and Cancel, and either one ends the agent's wait at once. Most also end by themselves:

| Step | Ends by itself when |
| --- | --- |
| Installing or removing an app (Play Store, or an app an agent sent) | Android says the app was installed, updated or removed. |
| Android's installer or a permission prompt | The dialog closes. |
| Typing a PIN, password, card number or its code | The field it was on is gone, so the screen moved on. |
| A Pay or Buy button | Those words are gone from the app's screen. |
| A security setting | The button's words are gone from the Settings screen. |
| A step the agent hands you (a code by text, a sign-in, a CAPTCHA) | The field in focus is gone, or the words the agent named are gone, or most of the screen changed. |

Only the app the step is in counts. Going to Messages to read a code, or to your payment app, never ends it. A screen that is off or locked never ends it either. A change has to hold for under a second before it counts, so a redraw or the keyboard coming up doesn't end it. The agent is told how it ended (done, cancelled, or the screen moved on) and reads the screen again before it goes on.
