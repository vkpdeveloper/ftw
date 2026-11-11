import { RANGES, type Compare, type Range, type Section, type Stats } from "./stats.js";

/**
 * Server-rendered dashboard pages. Pure black with the app's white ink and
 * system font. Charts are drawn by /dashboard.js (Chart.js) from the JSON in
 * each canvas's data-chart attribute; everything else is plain HTML.
 */

const CHART_JS = {
  src: "https://cdn.jsdelivr.net/npm/chart.js@4.4.7/dist/chart.umd.min.js",
  integrity: "sha384-vsrfeLOOY6KuIYKDlmVH5UiBmgIdB1oEf7p01YgWHuqmOHfZr374+odEv96n9tNC",
};

/** Validated dark categorical slots, in order: blue, orange, aqua, yellow, magenta. */
const SERIES = ["#3987e5", "#d95926", "#199e70", "#c98500", "#d55181"] as const;
const BLUE = SERIES[0];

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

const sum = (values: number[]) => values.reduce((a, b) => a + b, 0);

const installs = (n: number, kind = "") => `${fmt(n)} ${kind}${n === 1 ? "install" : "installs"}`;

const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
/** "2026-11-08" -> "8 Nov". */
const shortDay = (day: string) => `${Number(day.slice(8, 10))} ${MONTHS[Number(day.slice(5, 7)) - 1] ?? ""}`;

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
const sectionLabel = (id: string) => ({ main: "Settings home", ai: "AI", ai_scopes: "AI scopes" })[id] ?? words(id);
const valueLabel = (id: string) =>
  ({ on_device: "On the phone", cloud: "Cloud", signed_out: "Signed out", limit: "Hit a limit", over_apps: "Over apps", quick_tile: "Quick tile" })[
    id
  ] ?? words(id);

// --- Pieces -----------------------------------------------------------------

// Figtree, the app's font, served from /fonts so the page loads nothing from other hosts.
const FONT = `Figtree, system-ui, -apple-system, "Segoe UI", "Helvetica Neue", Arial, sans-serif`;
const FONT_FACE = `@font-face{font-family:Figtree;font-style:normal;font-weight:300 900;font-display:swap;src:url(/fonts/figtree-latin.woff2) format("woff2")}`;

const shell = (title: string, body: string, scripts = "") => `<!doctype html>
<html lang="en">
  <head>
    <meta charset="utf-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover" />
    <meta name="color-scheme" content="dark" />
    <meta name="theme-color" content="#000000" />
    <meta name="robots" content="noindex, nofollow" />
    <title>${esc(title)}</title>
    <link rel="preload" href="/fonts/figtree-latin.woff2" as="font" type="font/woff2" crossorigin />
    <style>${FONT_FACE}</style>
    <link rel="stylesheet" href="/styles.css" />
    <link rel="icon" href="/favicon.ico" sizes="any" />
  </head>
  <body class="bg-black text-white antialiased" style='font-family: ${FONT}; font-weight: 400'>
${body}
${scripts}
  </body>
</html>`;

type Span = string;

/** A card in the 12-column grid. [span] is its Tailwind column classes. */
const card = (span: Span, title: string, body: string, aside = "") => `
        <div class="${span} flex min-w-0 flex-col rounded-xl border border-white/[0.08] bg-white/[0.03] p-4 sm:p-5">
          <div class="flex items-baseline justify-between gap-3">
            <h3 class="truncate text-sm font-medium text-white/70">${esc(title)}</h3>
            ${aside ? `<span class="shrink-0 text-xs text-white/40">${aside}</span>` : ""}
          </div>
          <div class="mt-3 flex min-h-0 flex-1 flex-col">${body}</div>
        </div>`;

const empty = (text = "No data yet") =>
  `<div class="flex min-h-32 flex-1 items-center justify-center text-sm text-white/40">${esc(text)}</div>`;

const FAILED = empty("Could not load. Retries in a few minutes.");

const part = <T>(s: Section<T>, render: (data: T) => string) => (s.ok ? render(s.data) : FAILED);

/** Change vs the previous period: arrow, sign and color, so it never reads by color alone. */
const delta = ({ now, prev }: Compare, digits = 0) => {
  if (!prev && !now) return `<span class="text-white/40">No change</span>`;
  if (!prev) return `<span class="text-[#4cc38a]">&#9650; New</span>`;
  const change = ((now - prev) / prev) * 100;
  if (Math.abs(change) < 0.5) return `<span class="text-white/40">No change</span>`;
  const up = change > 0;
  return `<span class="${up ? "text-[#4cc38a]" : "text-[#e66767]"}">${up ? "&#9650;" : "&#9660;"} ${fmt(Math.abs(change), digits)}%</span>`;
};

/** Change of a rate (0..1) in percentage points. */
const pointsDelta = ({ now, prev }: Compare) => {
  const points = Math.round((now - prev) * 100);
  if (!points) return `<span class="text-white/40">No change</span>`;
  return `<span class="${points > 0 ? "text-[#4cc38a]" : "text-[#e66767]"}">${points > 0 ? "&#9650;" : "&#9660;"} ${Math.abs(points)} pts</span>`;
};

/** A tiny inline line for KPI cards. */
const sparkline = (values: number[]) => {
  if (values.length < 2 || !values.some(Boolean)) return `<div class="h-8"></div>`;
  const max = Math.max(...values);
  const w = 100;
  const h = 32;
  const points = values
    .map((v, i) => `${((i / (values.length - 1)) * w).toFixed(2)},${(h - 2 - (v / max) * (h - 4)).toFixed(2)}`)
    .join(" ");
  return `<svg class="block h-8 w-full" viewBox="0 0 ${w} ${h}" preserveAspectRatio="none" aria-hidden="true">
            <polygon points="0,${h} ${points} ${w},${h}" fill="${BLUE}" fill-opacity="0.12" />
            <polyline points="${points}" fill="none" stroke="${BLUE}" stroke-width="1.5" vector-effect="non-scaling-stroke" stroke-linejoin="round" />
          </svg>`;
};

type Kpi = { label: string; value: string; compare?: Compare; points?: boolean; spark?: number[]; note?: string };

const KPI_SPAN = "col-span-6 md:col-span-4 xl:col-span-2";

const kpi = (k: Kpi, span = KPI_SPAN) => `
        <div class="${span} flex min-w-0 flex-col rounded-xl border border-white/[0.08] bg-white/[0.03] p-4">
          <p class="truncate text-xs text-white/50">${esc(k.label)}</p>
          <p class="mt-1.5 text-2xl font-medium tabular-nums tracking-tight sm:text-3xl">${esc(k.value)}</p>
          <p class="mt-1 text-xs tabular-nums">${k.compare ? (k.points ? pointsDelta(k.compare) : delta(k.compare)) : `<span class="text-white/40">${esc(k.note ?? "")}</span>`}</p>
          ${k.spark ? `<div class="mt-3">${sparkline(k.spark)}</div>` : ""}
        </div>`;

type Series = { name: string; data: number[]; color?: string; type?: "bar" | "line"; dashed?: boolean };
type ChartSpec = {
  type: "line" | "bar" | "doughnut";
  labels: string[];
  series: Series[];
  horizontal?: boolean;
  stacked?: boolean;
  percent?: boolean;
  legend?: boolean;
};

/** A canvas that /dashboard.js turns into a chart. */
const chart = (spec: ChartSpec, label: string, height = "h-56") => `
          <div class="relative ${height} w-full">
            <canvas data-chart="${esc(JSON.stringify(spec))}" role="img" aria-label="${esc(label)}"></canvas>
          </div>`;

/** Height class for a horizontal bar chart, so bars keep one thickness however many rows there are. */
const rowsHeight = (rows: number) => (rows <= 3 ? "h-40" : rows <= 6 ? "h-56" : rows <= 10 ? "h-80" : "h-[26rem]");

/** Ranked rows with an in-row bar: the label, a value and a share. */
type Bar = { label: string; value: number; of: number; right?: string; detail?: string };

const bars = (rows: Bar[], color = BLUE) => `
          <ul class="space-y-2.5">
            ${rows
              .map(
                (r) => `<li title="${esc(`${r.label}: ${pct(r.value, r.of)}`)}">
              <div class="flex items-baseline justify-between gap-3 text-sm">
                <span class="min-w-0 truncate text-white/85">${esc(r.label)}</span>
                <span class="shrink-0 tabular-nums text-white">${r.right ? `<span class="text-white/45">${r.right}</span>&nbsp;&nbsp;` : ""}${pct(r.value, r.of)}</span>
              </div>
              <div class="mt-1 h-1.5 rounded-full bg-white/[0.06]"><div class="h-1.5 rounded-full" style="width:${width(r.value, r.of)}%;background:${color}"></div></div>
              ${r.detail ? `<p class="mt-0.5 truncate text-xs text-white/40">${esc(r.detail)}</p>` : ""}
            </li>`,
              )
              .join("")}
          </ul>`;

/** One 100% bar split into parts, with a legend. For two to four parts. */
const splitBar = (title: string, parts: { label: string; n: number }[]) => {
  const total = sum(parts.map((p) => p.n));
  if (!total) return "";
  return `
          <div>
            <p class="text-xs text-white/50">${esc(title)}</p>
            <div class="mt-1.5 flex h-2.5 gap-0.5 overflow-hidden rounded-full">
              ${parts.map((p, i) => `<div title="${esc(`${p.label}: ${pct(p.n, total)}`)}" style="width:${width(p.n, total)}%;background:${SERIES[i % SERIES.length]}"></div>`).join("")}
            </div>
            <div class="mt-1.5 flex flex-wrap gap-x-4 gap-y-1 text-xs text-white/70">
              ${parts.map((p, i) => `<span class="inline-flex items-center gap-1.5"><span class="size-2 rounded-full" style="background:${SERIES[i % SERIES.length]}"></span>${esc(p.label)} <span class="tabular-nums text-white">${pct(p.n, total)}</span></span>`).join("")}
            </div>
          </div>`;
};

const sectionHead = (id: string, title: string) => `
        <h2 id="${id}" class="col-span-12 scroll-mt-32 pt-6 text-base font-medium text-white first:pt-0 lg:scroll-mt-20">${esc(title)}</h2>`;

// --- Sections ---------------------------------------------------------------

const NAV = [
  { id: "overview", label: "Overview" },
  { id: "engagement", label: "Engagement" },
  { id: "retention", label: "Retention" },
  { id: "features", label: "Features" },
  { id: "discovery", label: "Discovery" },
  { id: "ai", label: "AI" },
  { id: "power", label: "Power users" },
  { id: "helps", label: "Does it help" },
  { id: "companion", label: "Companion" },
] as const;

const overviewSection = (stats: Stats) => {
  const head = sectionHead("overview", "Overview");
  if (!stats.overview.ok) return head + card("col-span-12", "Overview", FAILED);
  const o = stats.overview.data;
  const labels = o.days.map(shortDay);
  const kpis = [
    { label: "Active installs", value: fmt(o.active.now), compare: o.active, spark: o.dau },
    { label: "Active today", value: fmt(o.today.now), compare: o.today, spark: o.dau.slice(-14) },
    { label: "New installs", value: fmt(o.newInstalls.total.now), compare: o.newInstalls.total, spark: o.newInstalls.values },
    { label: "Visits", value: fmt(o.visits.total.now), compare: o.visits.total, spark: o.visits.values },
    { label: "Feature uses", value: fmt(o.uses.total.now), compare: o.uses.total, spark: o.uses.values },
    { label: "AI requests", value: fmt(o.aiRequests.total.now), compare: o.aiRequests.total, spark: o.aiRequests.values },
  ]
    .map((k) => kpi(k))
    .join("");
  const actives = o.mau.some(Boolean)
    ? chart(
        {
          type: "line",
          labels,
          series: [
            { name: "Daily", data: o.dau, color: SERIES[0] },
            { name: "Weekly", data: o.wau, color: SERIES[1] },
            { name: "Monthly", data: o.mau, color: SERIES[2] },
          ],
          legend: true,
        },
        "Daily, weekly and monthly active installs",
        "h-64 xl:h-72",
      )
    : empty();
  const fresh = o.newInstalls.total.now
    ? chart({ type: "bar", labels, series: [{ name: "New installs", data: o.newInstalls.values }] }, "New installs a day", "h-64 xl:h-72")
    : empty("No new installs in this range");
  return (
    head +
    kpis +
    card("col-span-12 xl:col-span-8", "Active installs", actives, "Rolling 7 and 30 days") +
    card("col-span-12 xl:col-span-4", "New installs", fresh, "First seen")
  );
};

const engagementSection = (stats: Stats) => {
  const head = sectionHead("engagement", "Engagement");
  const o = stats.overview.ok ? stats.overview.data : null;
  const e = stats.engagement.ok ? stats.engagement.data : null;
  const lastDau = o?.dau.at(-1) ?? 0;
  const lastMau = o?.mau.at(-1) ?? 0;
  const kpis = [
    e ? kpi({ label: "Visits a day", value: fmt(e.visitsPerDay.now, 1), compare: e.visitsPerDay }, "col-span-6 xl:col-span-3") : "",
    e ? kpi({ label: "Feature uses a day", value: fmt(e.usesPerDay.now, 1), compare: e.usesPerDay }, "col-span-6 xl:col-span-3") : "",
    o
      ? kpi({ label: "Daily / monthly", value: lastMau ? pct(lastDau, lastMau) : "0%", note: "Of monthly installs, today" }, "col-span-6 xl:col-span-3")
      : "",
    o ? kpi({ label: "Deep mode hours", value: fmt(o.deepMinutes.total.now / 60, 1), compare: o.deepMinutes.total }, "col-span-6 xl:col-span-3") : "",
  ].join("");
  const daily =
    o && (o.visits.total.now || o.uses.total.now)
      ? chart(
          {
            type: "bar",
            labels: o.days.map(shortDay),
            series: [
              { name: "Visits", data: o.visits.values, color: SERIES[0] },
              { name: "Feature uses", data: o.uses.values, color: SERIES[1] },
            ],
            legend: true,
          },
          "Visits and feature uses a day",
        )
      : o
        ? empty()
        : FAILED;
  const total = e ? sum(e.activeDays.map((d) => d.installs)) : 0;
  const days = e
    ? total
      ? chart(
          { type: "bar", labels: e.activeDays.map((d) => d.label), series: [{ name: "Installs", data: e.activeDays.map((d) => d.installs) }] },
          "Installs by number of active days",
        )
      : empty()
    : FAILED;
  return (
    head +
    kpis +
    card("col-span-12 xl:col-span-8", "Visits and feature uses", daily, "Per day, all installs") +
    card("col-span-12 xl:col-span-4", "Days active", days, "Installs by active days")
  );
};

const retentionSection = (stats: Stats) => {
  const head = sectionHead("retention", "Retention");
  if (!stats.retention.ok) return head + card("col-span-12", "Retention", FAILED);
  const r = stats.retention.data;
  if (r.installs === 0) return head + card("col-span-12", "Retention", empty("No installs yet"));
  const cameBack = r.cameBack
    .map((c) => {
      const label = `Day ${c.days}`;
      return `<div>
              <div class="flex items-baseline justify-between text-sm">
                <span class="text-white/85">${label}</span>
                <span class="tabular-nums">${c.eligible ? pct(c.back, c.eligible) : `<span class="text-white/40">Not yet</span>`}</span>
              </div>
              <div class="mt-1 h-1.5 rounded-full bg-white/[0.06]"><div class="h-1.5 rounded-full" style="width:${width(c.back, c.eligible)}%;background:${BLUE}"></div></div>
              <p class="mt-0.5 text-xs text-white/40">${c.eligible ? `${fmt(c.back)} of ${fmt(c.eligible)} installs` : `No install is ${c.days} ${c.days === 1 ? "day" : "days"} old`}</p>
            </div>`;
    })
    .join("");

  const now = Date.now();
  const cell = (n: number, size: number, ready: boolean) => {
    if (!ready) return `<td class="p-0.5"><div class="h-8 rounded"></div></td>`;
    const share = size ? n / size : 0;
    const alpha = share ? 0.12 + share * 0.78 : 0.04;
    return `<td class="p-0.5"><div class="flex h-8 items-center justify-center rounded text-xs tabular-nums" style="background:rgba(57,135,229,${alpha.toFixed(2)})" title="${esc(`${fmt(n)} of ${fmt(size)}`)}">${pct(n, size)}</div></td>`;
  };
  const weeks = Array.from({ length: r.weeks }, (_, i) => i + 1);
  const ready = (week: string, w: number) => w <= Math.floor((now - Date.parse(week)) / (7 * 86_400_000));
  const average = weeks.map((w) => {
    const eligible = r.cohorts.filter((c) => ready(c.week, w));
    return { n: sum(eligible.map((c) => c.weeks[w - 1] ?? 0)), size: sum(eligible.map((c) => c.size)), ready: eligible.length > 0 };
  });
  const heatmap = r.cohorts.length
    ? `<div class="-mx-1 overflow-x-auto">
            <table class="w-full min-w-[560px] table-fixed text-sm">
              <thead class="text-xs text-white/45">
                <tr><th class="w-20 pb-1 text-left font-normal">Week of</th><th class="w-16 pb-1 text-right font-normal">Installs</th>${weeks.map((w) => `<th class="pb-1 text-center font-normal">W${w}</th>`).join("")}</tr>
              </thead>
              <tbody>
                <tr><td class="py-0.5 text-white/70">Average</td><td></td>${average.map((a) => cell(a.n, a.size, a.ready)).join("")}</tr>
                ${r.cohorts
                  .map(
                    (c) =>
                      `<tr><td class="py-0.5 tabular-nums text-white/70">${esc(shortDay(c.week))}</td><td class="pr-2 text-right tabular-nums text-white/50">${fmt(c.size)}</td>${c.weeks.map((n, i) => cell(n, c.size, ready(c.week, i + 1))).join("")}</tr>`,
                  )
                  .join("")}
              </tbody>
            </table>
          </div>`
    : empty("No weekly groups yet");
  return (
    head +
    card("col-span-12 xl:col-span-4", "Came back after", `<div class="space-y-4">${cameBack}</div>`, `${installs(r.installs)}, all time`) +
    card("col-span-12 xl:col-span-8", "Weekly groups", heatmap, "Share still active N weeks later")
  );
};

const featuresSection = (stats: Stats) => {
  const head = sectionHead("features", "Features");
  const active = stats.overview.ok ? stats.overview.data.active.now : 0;
  const used = part(stats.usage, (rows) => {
    if (rows.length === 0 || !active) return empty("No feature used in this range");
    const top = rows.slice(0, 15);
    return chart(
      {
        type: "bar",
        horizontal: true,
        percent: true,
        labels: top.map((r) => featureLabel(r.feature)),
        series: [{ name: "Share of active installs", data: top.map((r) => Math.round((r.installs / active) * 1000) / 10) }],
      },
      "Features by share of active installs",
      rowsHeight(top.length),
    );
  });
  const table = part(stats.usage, (rows) => {
    if (rows.length === 0) return empty("No feature used in this range");
    return `<div class="-mx-1 max-h-96 overflow-auto">
            <table class="w-full text-sm">
              <thead class="sticky top-0 bg-[#080808] text-xs text-white/45"><tr><th class="px-1 pb-1.5 text-left font-normal">Feature</th><th class="px-1 pb-1.5 text-right font-normal">Installs</th><th class="px-1 pb-1.5 text-right font-normal">Uses</th><th class="hidden px-1 pb-1.5 text-right font-normal sm:table-cell">vs before</th></tr></thead>
              <tbody>
                ${rows
                  .map(
                    (r) =>
                      `<tr class="border-t border-white/[0.06]"><td class="max-w-0 truncate px-1 py-1.5 text-white/85">${esc(featureLabel(r.feature))}</td><td class="px-1 py-1.5 text-right tabular-nums">${fmt(r.installs)}</td><td class="px-1 py-1.5 text-right tabular-nums text-white/70">${fmt(r.uses)}</td><td class="hidden px-1 py-1.5 text-right text-xs tabular-nums sm:table-cell">${delta({ now: r.uses, prev: r.prevUses })}</td></tr>`,
                  )
                  .join("")}
              </tbody>
            </table>
          </div>`;
  });
  const turnedOn = part(stats.enabled, (e) =>
    e.installs === 0
      ? empty("No snapshots in the last 8 days")
      : `<div class="gap-x-8 md:columns-2 2xl:columns-3 [&>ul>li]:break-inside-avoid">${bars(e.rows.map((r) => ({ label: r.label, value: r.share, of: 1 })))}</div>`,
  );
  return (
    head +
    card("col-span-12 xl:col-span-6", "Most used", used, "Share of active installs") +
    card("col-span-12 xl:col-span-6", "All features", table, "This range vs the one before") +
    card("col-span-12", "Turned on", turnedOn, stats.enabled.ok ? `Latest daily snapshot, ${installs(stats.enabled.data.installs)}` : "")
  );
};

const discoverySection = (stats: Stats) => {
  const head = sectionHead("discovery", "Discovery");
  const active = stats.overview.ok ? stats.overview.data.active.now : 0;
  if (!stats.discovery.ok) return head + card("col-span-12", "Discovery", FAILED);
  const d = stats.discovery.data;
  const top = d.sources.slice(0, 4);
  const rest = sum(d.sources.slice(4).map((s) => s.n));
  const sourceRows = rest ? [...top, { source: "other", n: rest }] : top;
  const sources = sourceRows.length
    ? chart(
        { type: "doughnut", labels: sourceRows.map((s) => valueLabel(s.source)), series: [{ name: "First uses", data: sourceRows.map((s) => s.n) }], legend: true },
        "Where features were first used",
      )
    : empty("Nothing found in this range");
  const found = d.features.length
    ? bars(
        d.features.slice(0, 10).map((f) => ({
          label: featureLabel(f.feature),
          value: f.installs,
          of: active || d.features[0]!.installs,
          right: `${fmt(f.installs)}`,
          detail: `first from ${f.sources.slice(0, 2).map((s) => valueLabel(s.source).toLowerCase()).join(", ")}`,
        })),
      )
    : empty("Nothing found in this range");
  const pages =
    d.sections.length && active
      ? chart(
          {
            type: "bar",
            horizontal: true,
            percent: true,
            labels: d.sections.slice(0, 10).map((s) => sectionLabel(s.section)),
            series: [{ name: "Share of active installs", data: d.sections.slice(0, 10).map((s) => Math.round((s.installs / active) * 1000) / 10) }],
          },
          "Settings pages opened",
          rowsHeight(Math.min(d.sections.length, 10)),
        )
      : empty("No settings opened in this range");
  return (
    head +
    card("col-span-12 md:col-span-6 xl:col-span-4", "First used from", sources, "First uses") +
    card("col-span-12 md:col-span-6 xl:col-span-4", "Found for the first time", found, "Share of active installs") +
    card("col-span-12 xl:col-span-4", "Settings pages opened", pages, "Share of active installs")
  );
};

const aiSection = (stats: Stats) => {
  const head = sectionHead("ai", "AI");
  if (!stats.ai.ok) return head + card("col-span-12", "AI", FAILED);
  const a = stats.ai.data;
  const active = stats.overview.ok ? stats.overview.data.active.now : 0;
  const daily = stats.overview.ok ? stats.overview.data.aiRequests.values : [];
  const kpis = [
    kpi({ label: "Requests", value: fmt(a.requests.now), compare: a.requests, spark: daily }, "col-span-6 xl:col-span-3"),
    kpi(
      {
        label: "Success rate",
        value: a.requests.now ? pct(a.success.now, a.requests.now) : "0%",
        compare: a.requests.prev && a.requests.now ? { now: a.success.now / a.requests.now, prev: a.success.prev / a.requests.prev } : undefined,
        points: true,
        note: a.requests.now ? "No earlier requests" : "No requests yet",
      },
      "col-span-6 xl:col-span-3",
    ),
    kpi({ label: "Installs using AI", value: fmt(a.installs), note: active ? `${pct(a.installs, active)} of active installs` : "" }, "col-span-6 xl:col-span-3"),
    kpi({ label: "Median time", value: a.requests.now ? `${fmt(a.medianMs / 1000, 1)}s` : "None", note: "From ask to answer" }, "col-span-6 xl:col-span-3"),
  ].join("");
  if (a.requests.now === 0) return head + kpis + card("col-span-12", "Requests a day", empty("No AI requests in this range"));
  const perDay = stats.overview.ok
    ? chart(
        { type: "bar", labels: stats.overview.data.days.map(shortDay), series: [{ name: "Requests", data: daily }] },
        "AI requests a day",
      )
    : FAILED;
  const splits = `<div class="space-y-5">
            ${splitBar("Where", a.surface.map((s) => ({ label: valueLabel(s.value), n: s.n })))}
            ${splitBar("How", a.input.map((s) => ({ label: valueLabel(s.value), n: s.n })))}
            ${splitBar("Runs on", a.runtime.map((s) => ({ label: valueLabel(s.value), n: s.n })))}
          </div>`;
  const outcome = bars(a.outcome.map((o) => ({ label: valueLabel(o.value), value: o.n, of: a.requests.now, right: fmt(o.n) })));
  const tools = a.tools.length
    ? chart(
        { type: "bar", horizontal: true, labels: a.tools.map((t) => t.tool), series: [{ name: "Calls", data: a.tools.map((t) => t.n) }] },
        "Tools used",
        rowsHeight(a.tools.length),
      )
    : empty("No tools used");
  return (
    head +
    kpis +
    card("col-span-12 xl:col-span-8", "Requests a day", perDay) +
    card("col-span-12 md:col-span-6 xl:col-span-4", "Split", splits) +
    card("col-span-12 md:col-span-6 xl:col-span-4", "Result", outcome) +
    card("col-span-12 xl:col-span-8", "Tools used", tools)
  );
};

const powerSection = (stats: Stats) => {
  const head = sectionHead("power", "Power users");
  if (!stats.advanced.ok) return head + card("col-span-12", "Power users", FAILED);
  const a = stats.advanced.data;
  if (a.active === 0) return head + card("col-span-12", "Different features used", empty("No activity in this range"));
  const maxFeatures = Math.max(...a.histogram.map((h) => h.features), 1);
  const labels = Array.from({ length: maxFeatures + 1 }, (_, i) => String(i));
  const counts = labels.map((_, i) => a.histogram.find((h) => h.features === i)?.installs ?? 0);
  return (
    head +
    card(
      "col-span-12 xl:col-span-8",
      "Different features used",
      chart({ type: "bar", labels, series: [{ name: "Installs", data: counts }] }, "Installs by number of different features used"),
      "Installs by count",
    ) +
    card(
      "col-span-12 xl:col-span-4",
      "Used at least",
      bars(
        a.steps.map((s) => ({ label: `${s.min} ${s.min === 1 ? "feature" : "features"}`, value: s.installs, of: a.active, right: fmt(s.installs) })),
      ),
      installs(a.active, "active "),
    )
  );
};

const helpsSection = (stats: Stats) => {
  const head = sectionHead("helps", "Does it help");
  if (!stats.helps.ok || !stats.overview.ok) return head + card("col-span-12", "Does it help", FAILED);
  const h = stats.helps.data;
  const o = stats.overview.data;
  const kpis = [
    kpi({ label: "Deep mode sessions", value: fmt(h.deepSessions), note: h.deepSessions ? `median ${fmt(h.deepMedian)} min, ${installs(h.deepInstalls)}` : "None yet" }, "col-span-6 xl:col-span-3"),
    kpi({ label: "Habits checked off", value: fmt(o.habitsDone.total.now), compare: o.habitsDone.total, spark: o.habitsDone.values }, "col-span-6 xl:col-span-3"),
    kpi({ label: "Tasks finished", value: fmt(o.tasksDone.total.now), compare: o.tasksDone.total, spark: o.tasksDone.values }, "col-span-6 xl:col-span-3"),
    kpi(
      h.compared
        ? {
            label: "Visits a day vs week 1",
            value: `${fmt(h.visitsThisWeek, 1)} / ${fmt(h.visitsFirstWeek, 1)}`,
            compare: { now: h.visitsThisWeek, prev: h.visitsFirstWeek },
          }
        : { label: "Visits a day vs week 1", value: "-", note: "Needs installs 14+ days old" },
      "col-span-6 xl:col-span-3",
    ),
  ].join("");
  const labels = o.days.map(shortDay);
  const deep = o.deepMinutes.total.now
    ? chart({ type: "bar", labels, series: [{ name: "Minutes", data: o.deepMinutes.values.map((m) => Math.round(m)) }] }, "Deep mode minutes a day")
    : empty("No deep mode in this range");
  const done =
    o.habitsDone.total.now || o.tasksDone.total.now
      ? chart(
          {
            type: "bar",
            labels,
            stacked: true,
            series: [
              { name: "Habits", data: o.habitsDone.values, color: SERIES[0] },
              { name: "Tasks", data: o.tasksDone.values, color: SERIES[1] },
            ],
            legend: true,
          },
          "Habits checked off and tasks finished a day",
        )
      : empty("No habits or tasks in this range");
  return (
    head +
    kpis +
    card("col-span-12 xl:col-span-6", "Deep mode minutes", deep, "Per day") +
    card(
      "col-span-12 xl:col-span-6",
      "Habits and tasks done",
      done,
      h.habitInstalls || h.taskInstalls ? `Habits by ${installs(h.habitInstalls)}, tasks by ${installs(h.taskInstalls)}` : "",
    )
  );
};

// --- Pages ------------------------------------------------------------------

const OS_LABELS: Record<string, string> = { macos: "macOS", linux: "Linux", windows: "Windows" };

/** Phone feature groups a computer asks for (`computer_*` on the phone, prefix dropped). */
const PHONE_ASKS: Record<string, string> = {
  sms: "SMS",
  phone_files: "Phone files",
  files: "Sent files",
  links: "Sent links",
  device: "Phone controls",
  deep: "Deep mode",
  screen: "Screen mirror",
};

/** The desktop app, and how phones use it. */
const companionSection = (stats: Stats) => {
  const head = sectionHead("companion", "Companion");
  if (!stats.companion.ok) return head + card("col-span-12", "Companion", FAILED);
  const c = stats.companion.data;
  const span = "col-span-6 xl:col-span-3";
  const kpis = [
    kpi(
      {
        label: "Installs with a computer",
        value: c.snapshots ? pct(c.withComputer, c.snapshots) : "0%",
        note: c.snapshots ? `${installs(c.withComputer)} of ${fmt(c.snapshots)}` : "No snapshots yet",
      },
      span,
    ),
    kpi({ label: "Desktop people", value: fmt(c.people), note: "In this range" }, span),
    kpi({ label: "Desktop today", value: fmt(c.dau.at(-1) ?? 0), spark: c.dau }, span),
    kpi({ label: "Desktop features used", value: fmt(c.features.length), note: "Different ones" }, span),
  ].join("");
  const dau = c.dau.some(Boolean)
    ? chart({ type: "bar", labels: c.days.map(shortDay), series: [{ name: "People", data: c.dau }] }, "Desktop active people a day")
    : empty("No desktop use in this range");
  const features = c.features.length
    ? bars(c.features.map((f) => ({ label: featureLabel(f.feature), value: f.people, of: c.people, right: `${fmt(f.uses)} uses` })))
    : empty("No desktop feature used");
  const phoneAsks = c.phoneAsks.length
    ? bars(c.phoneAsks.map((f) => ({ label: PHONE_ASKS[f.feature] ?? words(f.feature), value: f.installs, of: c.withComputer || f.installs, right: installs(f.installs) })))
    : empty("No requests from a computer");
  const os = splitBar("Desktop people", c.os.map((o) => ({ label: OS_LABELS[o.os] ?? words(o.os), n: o.people }))) || empty("No desktop use in this range");
  return (
    head +
    kpis +
    card("col-span-12 xl:col-span-8", "Desktop active a day", dau) +
    card("col-span-12 md:col-span-6 xl:col-span-4", "OS", os) +
    card("col-span-12 md:col-span-6", "Desktop features", features, "Share of desktop people") +
    card("col-span-12 md:col-span-6", "Asked of the phone", phoneAsks, "Installs, once a day per feature")
  );
};

const rangeControl = (current: Range) => `
      <nav class="flex shrink-0 rounded-lg border border-white/[0.08] bg-white/[0.03] p-0.5 text-sm" aria-label="Date range">
        ${RANGES.map(
          (r) =>
            `<a href="/dashboard?range=${r}" class="rounded-md px-3 py-1 tabular-nums ${r === current ? "bg-white/[0.12] text-white" : "text-white/55 hover:text-white"}"${r === current ? ' aria-current="page"' : ""}>${r}d</a>`,
        ).join("")}
      </nav>`;

const logout = (classes: string) =>
  `<form method="post" action="/dashboard/logout"><button class="${classes}" type="submit">Log out</button></form>`;

const brand = `<span class="text-lg font-medium tracking-tight">CalmOS</span>`;

export const loginPage = (error?: string) =>
  shell(
    "CalmOS stats",
    `
    <main class="flex min-h-dvh items-center justify-center px-4">
      <div class="w-full max-w-sm rounded-xl border border-white/[0.08] bg-white/[0.03] p-6 sm:p-8">
        ${brand}
        <h1 class="mt-6 text-2xl font-medium tracking-tight">Stats</h1>
        <form method="post" action="/dashboard" class="mt-6 space-y-3">
          <label class="block text-sm text-white/60" for="password">Password</label>
          <input id="password" name="password" type="password" autocomplete="current-password" required autofocus
            class="w-full rounded-lg border border-white/[0.12] bg-black px-3.5 py-2.5 text-base text-white outline-none focus:border-white/40" />
          <button type="submit" class="w-full rounded-lg bg-white px-4 py-2.5 text-base font-medium text-black hover:bg-white/90">Sign in</button>
          ${error ? `<p class="pt-1 text-sm text-[#e66767]" role="alert">${esc(error)}</p>` : ""}
        </form>
      </div>
    </main>`,
  );

export const notConnectedPage = () =>
  shell(
    "CalmOS stats",
    `
    <main class="flex min-h-dvh items-center justify-center px-4">
      <div class="w-full max-w-md rounded-xl border border-white/[0.08] bg-white/[0.03] p-6">
        ${brand}
        <p class="mt-4 text-sm text-white/60">PostHog is not connected. Set POSTHOG_PERSONAL_API_KEY and POSTHOG_PROJECT_ID.</p>
        <div class="mt-4">${logout("text-sm text-white/60 hover:text-white")}</div>
      </div>
    </main>`,
  );

export const dashboardPage = (stats: Stats) => {
  const updated = new Date(stats.loadedAt).toISOString().slice(11, 16);
  const navLink = (n: (typeof NAV)[number], classes: string) => `<a href="#${n.id}" class="${classes}">${esc(n.label)}</a>`;
  return shell(
    "CalmOS stats",
    `
    <aside class="fixed inset-y-0 left-0 z-20 hidden w-56 flex-col border-r border-white/[0.08] bg-black px-3 py-5 lg:flex">
      <div class="px-2">${brand}</div>
      <nav class="mt-8 flex flex-col gap-0.5 text-sm">
        ${NAV.map((n) => navLink(n, "rounded-md px-2 py-1.5 text-white/65 hover:bg-white/[0.06] hover:text-white")).join("")}
      </nav>
      <div class="mt-auto space-y-3 px-2 text-xs text-white/40">
        <p>Updated ${updated} UTC</p>
        ${logout("text-sm text-white/60 hover:text-white")}
      </div>
    </aside>
    <div class="lg:pl-56">
      <header class="sticky top-0 z-10 border-b border-white/[0.08] bg-black">
        <div class="flex items-center justify-between gap-3 px-4 py-3 lg:px-6">
          <div class="flex min-w-0 items-baseline gap-3">
            <span class="lg:hidden">${brand}</span>
            <h1 class="hidden text-lg font-medium lg:block">Stats</h1>
            <span class="hidden truncate text-xs text-white/40 sm:inline">Last ${stats.range} days vs the ${stats.range} before</span>
          </div>
          <div class="flex items-center gap-3">
            ${rangeControl(stats.range)}
            <span class="lg:hidden">${logout("text-sm text-white/60 hover:text-white")}</span>
          </div>
        </div>
        <nav class="flex gap-1 overflow-x-auto px-3 pb-2 text-sm lg:hidden" aria-label="Sections">
          ${NAV.map((n) => navLink(n, "shrink-0 rounded-md px-2.5 py-1 text-white/65 hover:bg-white/[0.06] hover:text-white")).join("")}
        </nav>
      </header>
      <main class="grid grid-cols-12 items-stretch gap-3 p-3 sm:p-4 lg:p-6 xl:gap-4">
        ${[overviewSection, engagementSection, retentionSection, featuresSection, discoverySection, aiSection, powerSection, helpsSection, companionSection]
          .map((render) => render(stats))
          .join("")}
        <p class="col-span-12 pt-4 text-xs text-white/35 lg:hidden">Updated ${updated} UTC</p>
      </main>
    </div>`,
    `<script src="${CHART_JS.src}" integrity="${CHART_JS.integrity}" crossorigin="anonymous"></script>
    <script src="/dashboard.js"></script>`,
  );
};
