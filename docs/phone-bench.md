# Phone bench: battery and speed against 0.1.80

`apps/desktop/bench/phone-bench.ts` measures one build on the real phone and Mac in one run
and prints a table against 0.1.80 (`apps/desktop/bench/baseline-0.1.80.json`) and,
with `--compare`, against an earlier run of itself.

## What the 0.1.80 baseline is

The only numbers kept from 0.1.80 are the phone screen's Copy stats in PR #234 (phone
v0.0.121, Mac 0.1.80, over Tailscale): 77 ms link round trip, 171 ms click to picture,
69 frames dropped on the phone, 30 KB waiting for ack, and an Ask bar reply p95 of 8.2 s.

There are no battery numbers from 0.1.80, and 0.1.80 had no MCP server, so neither can be
compared with it. Putting 0.1.80 back on the phone to measure it would mean uninstalling
CalmOS (Android won't downgrade a release build in place), which loses its pairing and
settings. What answers "does the pointer cost anything" is the A/B inside one build: the
agent phase runs twice, Show pointer on and off, on the same phone, battery and route.
Keep each run's JSON and pass it to `--compare` next time, so later builds have a real
baseline.

## Once, on the phone and the Mac

1. On the phone: Developer options > Wireless debugging, on.
   Tap **Pair device with pairing code**.
2. On the Mac: `adb pair <ip>:<pairing port>` with that code, then
   `adb connect <ip>:<port>` with the port the Wireless debugging page shows.
   `adb devices` should list the phone.
3. In CalmOS on the Mac: Settings > AI agents, make a key named Bench and copy it. The bench
   asks for it at the start (or reads `CALMOS_TOKEN`); it never goes on the command line,
   where other users of the Mac could see it.

## Each run

1. Unplug the phone (a plugged phone shows no drain) and close other heavy apps on it.
2. From `apps/desktop` on the build you're testing:

   ```
   bun bench/phone-bench.ts --label v0.0.172
   ```

   Add `--compare bench-results/phone-<earlier>.json` to compare with an earlier run.
3. Follow the prompts. The default run is about 25 minutes:
   - **idle** (5 min): the bench turns the screen off and waits.
   - **agent** (5 min, twice): unlock the phone when asked. The bench drives it over MCP
     (reads, Settings > About phone, Calculator 7 and 8, a screenshot, home; nothing is
     sent or changed), then asks you to flip Settings > Labs > Show pointer and runs again.
     `--no-ab` runs it once.
   - **mirror** (5 min): open the phone screen window on the Mac, turn on Show delay, and
     use the phone from it. When asked, press **Copy stats**.
4. The bench prints the tables and saves the run to `bench-results/`.

`--minutes`, `--phases idle,agent,mirror`, `--serial` (when adb sees more than one
device) and `--stats file` (Copy stats read from a file instead of the clipboard; the mirror
phase still runs) change
the run. `--compare-only a.json b.json` prints a table from two saved runs.

## What each number is

- **Phone drain (mA)**: the whole phone, from the fuel gauge's charge counter.
- **CalmOS energy (mAh/h)**: CalmOS's own share in batterystats, read before and after.
- **CalmOS CPU (s/min)**: CPU time of CalmOS's processes, from `ps`.
- **MCP**: the first call's time (agent session start), each tool's median and p95, and a
  whole round of the script.
- **Copy stats**: click to picture, link round trip (right after video and after a pause),
  first tap after idle, drops, waiting for ack, first picture after asking, the Ask bar's
  Enter to reply, and the new Link block: connect (dial to secure session), back after a
  drop, route moves and failovers.

A change under 10% reads as "same". Battery over 5 minutes is rough: run it twice, or use
`--minutes 15`, before reading a small difference as real.
