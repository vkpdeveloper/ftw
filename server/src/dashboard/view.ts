import type { Section, Stats } from "./stats.js";

/** Server-rendered dashboard pages. Text first, pure black, white ink, no scripts. */

const esc = (s: string) =>
  s.replace(/[&<>"']/g, (ch) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[ch]!);

const fmt = (n: number, digits = 0) =>
  n.toLocaleString("en-US", { maximumFractionDigits: digits, minimumFractionDigits: 0 });

const pct = (part: number, whole: number) => {
  if (!whole || !part) return "0%";
  const p = (part / whole) * 100;
  return p < 1 ? "<1%" : `${Math.round(p)}%`;
};

const width = (part: number, whole: number) => (whole ? Math.min(100, (part / whole) * 100) : 0).toFixed(1);

const FEATURES: Record<string, string> = {
  app_open: "Open an app",
  contact_call: "Call a contact",
  call_number: "Call a number",
  whatsapp: "WhatsApp a number",
  calculator: "Calculator",
  currency: "Currency",
  timezone: "Time zones",
  date_math: "Date math",
  device_setting: "Device setting",
  system_command: "System command",
  app_shortcut: "App shortcut",
  pinned_shortcut: "Pinned shortcut",
  link: "Link",
  clipboard: "Clipboard",
  subscriptions: "Subscriptions",
  quick_log: "Quick log",
  spend_log: "Log a spend",
  web_search: "Web search",
  app_alias: "App alias",
  app_rename: "Rename an app",
  essentials: "Essentials",
  chat: "AI chat",
  chat_history: "Chat history",
  assistant: "Assistant",
  capture: "Capture",
  deep_mode: "Deep mode",
  habit_done: "Check off a habit",
  task_add: "Add a task",
  task_done: "Finish a task",
  profile_switch: "Switch profile",
  now_playing: "Now playing",
  otp_copy: "Copy a code",
  double_tap_lock: "Double-tap to lock",
  notifications_pull: "Pull down notifications",
  app_lock: "App lock",
};

const words = (id: string) => {
  const s = id.replace(/_/g, " ").trim();
  return s ? s[0]!.toUpperCase() + s.slice(1) : "Unknown";
};
const featureLabel = (id: string) => FEATURES[id] ?? words(id);
const sectionLabel = (id: string) =>
  ({ main: "Settings home", ai: "AI", ai_scopes: "AI scopes" })[id] ?? words(id);
const installs = (n: number) => `${fmt(n)} ${n === 1 ? "install" : "installs"}`;
const valueLabel = (id: string) =>
  ({ on_device: "On the phone", cloud: "Cloud", signed_out: "Signed out", limit: "Hit a limit" })[id] ?? words(id);

// --- Pieces -----------------------------------------------------------------

const shell = (title: string, body: string) => `<!doctype html>
<html lang="en">
  <head>
    <meta charset="utf-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover" />
    <meta name="color-scheme" content="dark" />
    <meta name="theme-color" content="#000000" />
    <meta name="robots" content="noindex, nofollow" />
    <title>${esc(title)}</title>
    <link rel="stylesheet" href="/styles.css" />
    <link rel="icon" href="/favicon.ico" sizes="any" />
  </head>
  <body class="bg-bg text-fg font-sans antialiased">
${body}
  </body>
</html>`;

const section = (title: string, meta: string, body: string) => `
      <section class="border-t border-fg-10 py-10">
        <div class="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1">
          <h2 class="text-xl font-normal">${esc(title)}</h2>
          ${meta ? `<span class="text-xs text-fg-40">${esc(meta)}</span>` : ""}
        </div>
        <div class="mt-6">${body}</div>
      </section>`;

const note = (text: string) => `<p class="text-sm text-fg-40">${esc(text)}</p>`;

const tiles = (items: { value: string; label: string; sub?: string }[]) => `
          <div class="grid grid-cols-2 gap-x-6 gap-y-6 sm:grid-cols-4">
            ${items
              .map(
                (t) => `<div class="min-w-0">
              <p class="text-3xl font-light tabular-nums">${esc(t.value)}</p>
              <p class="mt-1 text-sm text-fg-50">${esc(t.label)}</p>
              ${t.sub ? `<p class="text-xs text-fg-40">${esc(t.sub)}</p>` : ""}
            </div>`,
              )
              .join("")}
          </div>`;

type Bar = { label: string; value: number; of: number; extra?: string; detail?: string };

const bars = (rows: Bar[]) => `
          <ul class="space-y-3">
            ${rows
              .map(
                (r) => `<li title="${esc(`${r.label}: ${fmt(r.value)} of ${fmt(r.of)}`)}">
              <div class="flex items-baseline justify-between gap-4 text-sm">
                <span class="min-w-0 truncate text-fg-80">${esc(r.label)}</span>
                <span class="shrink-0 tabular-nums">${r.extra ? `<span class="text-fg-40">${esc(r.extra)}</span>&nbsp; ` : ""}${pct(r.value, r.of)}</span>
              </div>
              <div class="mt-1.5 h-1 rounded-full bg-fg-06"><div class="h-1 rounded-full bg-fg-80" style="width:${width(r.value, r.of)}%"></div></div>
              ${r.detail ? `<p class="mt-1 text-xs text-fg-40">${esc(r.detail)}</p>` : ""}
            </li>`,
              )
              .join("")}
          </ul>`;

const subhead = (text: string) => `<h3 class="mb-4 mt-10 text-sm text-fg-50">${esc(text)}</h3>`;

/** Daily bars as inline SVG. Each day has a full-height hit area with a native tooltip. */
const dailyChart = (days: { day: string; value: number }[]) => {
  const max = Math.max(1, ...days.map((d) => d.value));
  const h = 80;
  const step = 10;
  const bars = days
    .map((d, i) => {
      const bh = d.value ? Math.max(2, (d.value / max) * h) : 0;
      return `<g class="group"><title>${esc(d.day)}: ${fmt(d.value)}</title>
        <rect x="${i * step}" y="0" width="${step}" height="${h}" class="fill-transparent" />
        ${bh ? `<rect x="${i * step + 1}" y="${(h - bh).toFixed(1)}" width="${step - 2}" height="${bh.toFixed(1)}" rx="1.5" class="fill-fg-50 group-hover:fill-fg" />` : ""}
      </g>`;
    })
    .join("");
  return `
          <div>
            <div class="flex justify-between text-xs text-fg-40"><span>Active installs a day</span><span class="tabular-nums">max ${fmt(max)}</span></div>
            <svg class="mt-2 block h-24 w-full" viewBox="0 0 ${days.length * step} ${h}" preserveAspectRatio="none" role="img" aria-label="Active installs a day, last 30 days">
              <line x1="0" y1="${h - 0.5}" x2="${days.length * step}" y2="${h - 0.5}" class="stroke-fg-10" stroke-width="1" vector-effect="non-scaling-stroke" />
              ${bars}
            </svg>
            <div class="mt-1 flex justify-between text-xs tabular-nums text-fg-40"><span>${esc(days[0]?.day ?? "")}</span><span>${esc(days.at(-1)?.day ?? "")}</span></div>
          </div>`;
};

const FAILED = note("Could not load this part. It retries in a few minutes.");

const part = <T>(s: Section<T>, render: (data: T) => string) => (s.ok ? render(s.data) : FAILED);

// --- Sections ---------------------------------------------------------------

const usersSection = (stats: Stats) =>
  section(
    "Users",
    "Last 30 days",
    part(stats.users, (u) =>
      u.mau === 0
        ? note("No installs have sent stats yet.")
        : tiles([
            { value: fmt(u.dau), label: "Today", sub: "last 24 hours" },
            { value: fmt(u.wau), label: "This week" },
            { value: fmt(u.mau), label: "This month" },
            { value: fmt(u.new7), label: "New this week", sub: `${fmt(u.new30)} this month` },
          ]) + `<div class="mt-10">${dailyChart(u.daily)}</div>`,
    ),
  );

const retentionSection = (stats: Stats) =>
  section(
    "Retention",
    "By first day seen",
    part(stats.retention, (r) => {
      if (r.installs === 0) return note("No installs yet.");
      const back = tiles(
        r.cameBack.map((c) => ({
          value: c.eligible ? pct(c.back, c.eligible) : "Not yet",
          label: `Back after ${c.days} ${c.days === 1 ? "day" : "days"}`,
          sub: c.eligible ? `of ${installs(c.eligible)}` : `no install is ${c.days} ${c.days === 1 ? "day" : "days"} old`,
        })),
      );
      if (r.cohorts.length === 0) return back;
      const now = Date.now();
      const rows = r.cohorts
        .map((c) => {
          const weeksOld = Math.floor((now - Date.parse(c.week)) / (7 * 86_400_000));
          const cells = c.weeks
            .map((n, i) => `<td class="py-2 pl-2 text-right">${i + 1 <= weeksOld ? pct(n, c.size) : ""}</td>`)
            .join("");
          return `<tr class="border-t border-fg-10"><td class="py-2 pr-2 text-fg-80">${esc(c.week.slice(5))}</td><td class="py-2 px-2 text-right text-fg-50">${fmt(c.size)}</td>${cells}</tr>`;
        })
        .join("");
      return `${back}${subhead("Weekly groups: share still active N weeks later")}
          <table class="w-full table-fixed text-sm tabular-nums">
            <thead class="text-xs text-fg-40"><tr><th class="pb-2 text-left font-normal">Week of</th><th class="pb-2 text-right font-normal">Installs</th><th class="pb-2 text-right font-normal">1</th><th class="pb-2 text-right font-normal">2</th><th class="pb-2 text-right font-normal">3</th><th class="pb-2 text-right font-normal">4</th></tr></thead>
            <tbody>${rows}</tbody>
          </table>`;
    }),
  );

const engagementSection = (stats: Stats) =>
  section(
    "Engagement",
    "Last 30 days",
    part(stats.engagement, (e) => {
      const total = e.activeDays.reduce((s, d) => s + d.installs, 0);
      if (total === 0) return note("No activity yet.");
      return (
        tiles([
          { value: fmt(e.visitsPerDay, 1), label: "Visits a day", sub: "per active install, 30 min apart" },
          { value: fmt(e.usesPerDay, 1), label: "Feature uses a day", sub: "per active install" },
        ]) +
        subhead("Days active in the last 30") +
        bars(e.activeDays.map((d) => ({ label: d.label, value: d.installs, of: total, extra: fmt(d.installs) })))
      );
    }),
  );

const enabledSection = (stats: Stats) =>
  section(
    "Turned on",
    stats.enabled.ok ? `Latest daily snapshot, ${installs(stats.enabled.data.installs)}` : "",
    part(stats.enabled, (e) =>
      e.installs === 0
        ? note("No snapshots in the last 8 days.")
        : bars(e.rows.map((r) => ({ label: r.label, value: r.share, of: 1 }))),
    ),
  );

const usageSection = (stats: Stats) =>
  section(
    "Most used",
    "Last 30 days, share of monthly installs",
    part(stats.usage, (rows) => {
      const mau = stats.users.ok ? stats.users.data.mau : 0;
      if (rows.length === 0 || !mau) return note("No feature has been used yet.");
      return bars(
        rows.map((r) => ({ label: featureLabel(r.feature), value: r.installs, of: mau, extra: `${fmt(r.uses)} uses` })),
      );
    }),
  );

const discoverySection = (stats: Stats) =>
  section(
    "Discovery",
    "Share of all installs that found it",
    part(stats.discovery, (d) => {
      const installs = stats.retention.ok ? stats.retention.data.installs : 0;
      const mau = stats.users.ok ? stats.users.data.mau : 0;
      const found =
        d.features.length === 0 || !installs
          ? note("Nothing found yet.")
          : bars(
              d.features.map((f) => ({
                label: featureLabel(f.feature),
                value: f.installs,
                of: installs,
                detail: `first from ${f.sources.map((s) => `${words(s.source).toLowerCase()} ${pct(s.n, f.installs)}`).join(", ")}`,
              })),
            );
      const sections =
        d.sections.length === 0 || !mau
          ? note("No settings opened in the last 30 days.")
          : bars(d.sections.map((s) => ({ label: sectionLabel(s.section), value: s.installs, of: mau })));
      return `${found}${subhead("Settings pages opened, last 30 days, share of monthly installs")}${sections}`;
    }),
  );

const aiSection = (stats: Stats) =>
  section(
    "AI",
    "Last 30 days",
    part(stats.ai, (a) => {
      if (a.requests === 0) return note("No AI requests yet.");
      const mau = stats.users.ok ? stats.users.data.mau : 0;
      const split = (title: string, rows: { value: string; n: number }[]) =>
        subhead(title) + bars(rows.map((r) => ({ label: valueLabel(r.value), value: r.n, of: a.requests, extra: fmt(r.n) })));
      return (
        tiles([
          { value: fmt(a.requests), label: "Requests" },
          { value: fmt(a.installs), label: "Installs using AI", sub: mau ? `${pct(a.installs, mau)} of monthly` : undefined },
          { value: `${fmt(a.medianMs / 1000, 1)}s`, label: "Median time" },
        ]) +
        split("Where", a.surface) +
        split("How", a.input) +
        split("Runs on", a.runtime) +
        split("Result", a.outcome) +
        (a.tools.length
          ? subhead("Tools used") +
            bars(a.tools.map((t) => ({ label: t.tool, value: t.n, of: a.tools[0]!.n, extra: fmt(t.n) })))
          : "")
      );
    }),
  );

const advancedSection = (stats: Stats) =>
  section(
    "Advanced users",
    "Last 7 days, share of weekly installs",
    part(stats.advanced, (a) =>
      a.weekly === 0
        ? note("No activity this week.")
        : bars(
            a.steps.map((s) => ({
              label: `${s.min}+ different ${s.min === 1 ? "feature" : "features"}`,
              value: s.installs,
              of: a.weekly,
              extra: fmt(s.installs),
            })),
          ),
    ),
  );

const helpsSection = (stats: Stats) =>
  section(
    "Does ftw help",
    "Last 30 days",
    part(stats.helps, (h) => {
      const anything = h.deepSessions || h.habitsDone || h.tasksDone || h.compared;
      if (!anything) return note("No deep mode, habits, tasks or long-time installs yet.");
      const visits = h.compared
        ? subhead(`Visits a day, first week vs this week (${installs(h.compared)} 14+ days old, still active)`) +
          tiles([
            { value: fmt(h.visitsFirstWeek, 1), label: "First week" },
            {
              value: fmt(h.visitsThisWeek, 1),
              label: "This week",
              sub: h.visitsFirstWeek
                ? `${h.visitsThisWeek <= h.visitsFirstWeek ? "down" : "up"} ${pct(Math.abs(h.visitsThisWeek - h.visitsFirstWeek), h.visitsFirstWeek)}`
                : undefined,
            },
          ])
        : "";
      return (
        tiles([
          {
            value: fmt(h.deepMinutes / 60, 1),
            label: "Deep mode hours",
            sub: `${fmt(h.deepSessions)} sessions, median ${fmt(h.deepMedian)} min`,
          },
          { value: fmt(h.deepInstalls), label: "Installs in deep mode" },
          { value: fmt(h.habitsDone), label: "Habits checked off", sub: `by ${installs(h.habitInstalls)}` },
          { value: fmt(h.tasksDone), label: "Tasks finished", sub: `by ${installs(h.taskInstalls)}` },
        ]) + visits
      );
    }),
  );

// --- Pages ------------------------------------------------------------------

const header = (signedIn: boolean) => `
    <header class="border-b border-fg-10 py-6">
      <div class="mx-auto flex w-full max-w-3xl items-center justify-between px-4 sm:px-8">
        <a href="/" class="font-light tracking-tight">ftw</a>
        ${
          signedIn
            ? `<form method="post" action="/dashboard/logout"><button class="text-sm text-fg-50 hover:text-fg" type="submit">Log out</button></form>`
            : ""
        }
      </div>
    </header>`;

export const loginPage = (error?: string) =>
  shell(
    "ftw stats",
    `${header(false)}
    <main class="mx-auto w-full max-w-sm px-4 py-24">
      <h1 class="text-3xl font-light tracking-tight">Stats</h1>
      <form method="post" action="/dashboard" class="mt-8 space-y-3">
        <label class="sr-only" for="password">Password</label>
        <input id="password" name="password" type="password" autocomplete="current-password" required autofocus placeholder="Password"
          class="w-full rounded-full bg-fg-06 px-5 py-3 text-base text-fg placeholder:text-fg-40 outline-none focus:ring-1 focus:ring-fg-25" />
        <button type="submit" class="w-full rounded-full bg-fg px-5 py-3 text-base font-normal text-bg hover:bg-fg-90">Open</button>
        ${error ? `<p class="pt-2 text-sm text-fg-50" role="alert">${esc(error)}</p>` : ""}
      </form>
    </main>`,
  );

export const notConnectedPage = () =>
  shell(
    "ftw stats",
    `${header(true)}
    <main class="mx-auto w-full max-w-3xl px-4 py-16 sm:px-8">
      <h1 class="text-3xl font-light tracking-tight">Stats</h1>
      <p class="mt-6 text-sm text-fg-50">PostHog is not connected. Set POSTHOG_PERSONAL_API_KEY and POSTHOG_PROJECT_ID.</p>
    </main>`,
  );

export const dashboardPage = (stats: Stats) => {
  const updated = new Date(stats.loadedAt).toISOString().slice(11, 16);
  return shell(
    "ftw stats",
    `${header(true)}
    <main class="mx-auto w-full max-w-3xl px-4 pb-24 pt-12 sm:px-8">
      <div class="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1 pb-8">
        <h1 class="text-3xl font-light tracking-tight">Stats</h1>
        <span class="text-xs text-fg-40">Updated ${updated} UTC</span>
      </div>
      ${[
        usersSection,
        retentionSection,
        engagementSection,
        enabledSection,
        usageSection,
        discoverySection,
        aiSection,
        advancedSection,
        helpsSection,
      ]
        .map((render) => render(stats))
        .join("")}
    </main>`,
  );
};
