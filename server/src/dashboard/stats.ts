import { env, isProd, logger } from "../lib/index.js";

/**
 * Reads the app's anonymous usage stats from PostHog with HogQL. Runs only on
 * the server: the personal API key never reaches the browser. Results are
 * cached in memory for five minutes per server instance and range.
 */

const CACHE_MS = 5 * 60 * 1000;
const QUERY_TIMEOUT_MS = 20_000;

export const RANGES = [7, 30, 90] as const;
export type Range = (typeof RANGES)[number];
export const DEFAULT_RANGE: Range = 30;

export const parseRange = (value: string | undefined): Range =>
  RANGES.find((r) => String(r) === value) ?? DEFAULT_RANGE;

/**
 * Real phones only in production: agents and developers test on emulators all
 * day. Local dev keeps them so the page has something to show. The desktop
 * app sends to the same project (platform 'desktop'), so every phone section
 * leaves it out; phone builds before the companion send no platform.
 */
const real = (alias = "") => {
  const p = alias ? `${alias}.` : "";
  const phone = `ifNull(${p}properties.platform, 'android') != 'desktop'`;
  return isProd ? `NOT ifNull(${p}properties.$is_emulator, false) AND ${phone}` : phone;
};

/** Desktop app events. Dev builds send nothing unless pointed elsewhere, so there is no emulator filter. */
const DESKTOP = "properties.platform = 'desktop'";

const within = (days: number) => `timestamp > now() - INTERVAL ${days} DAY`;
/** The [days] days before the current period, for "vs previous period". */
const before = (days: number) => `timestamp <= now() - INTERVAL ${days} DAY AND timestamp > now() - INTERVAL ${days * 2} DAY`;
const FIRST_SEEN = `(SELECT distinct_id, min(timestamp) AS first_at, max(timestamp) AS last_at FROM events WHERE ${real()} GROUP BY distinct_id)`;

type Row = (string | number | boolean | null)[];

const num = (v: Row[number] | undefined) => (typeof v === "number" ? v : Number(v ?? 0) || 0);
const str = (v: Row[number] | undefined) => (v == null ? "" : String(v));

const hogql = async (query: string): Promise<Row[]> => {
  const res = await fetch(`https://us.posthog.com/api/projects/${env.POSTHOG_PROJECT_ID}/query/`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${env.POSTHOG_PERSONAL_API_KEY}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify({ query: { kind: "HogQLQuery", query }, name: "calmos dashboard" }),
    signal: AbortSignal.timeout(QUERY_TIMEOUT_MS),
  });
  if (!res.ok) throw new Error(`PostHog query -> ${res.status}`);
  const body = (await res.json()) as { results?: Row[] };
  return body.results ?? [];
};

/** UTC yyyy-mm-dd for [daysAgo] days before today, matching PostHog's toDate in a UTC project. */
const dayKey = (daysAgo: number) => new Date(Date.now() - daysAgo * 86_400_000).toISOString().slice(0, 10);

/** The last [days] days, oldest first. */
const dayKeys = (days: number) => Array.from({ length: days }, (_, i) => dayKey(days - 1 - i));

/** Rows keyed by their first column (a day), so missing days read as zero. */
const byDay = (rows: Row[]) => new Map(rows.map((r) => [str(r[0]).slice(0, 10), r]));

const sum = (values: number[]) => values.reduce((a, b) => a + b, 0);

/** A total for this period and the one before it. */
export type Compare = { now: number; prev: number };

// --- Sections ---------------------------------------------------------------

const overview = async (range: Range) => {
  const [series, rolling, fresh, [totals = []]] = await Promise.all([
    hogql(
      `SELECT toDate(timestamp) AS day,
              uniq(distinct_id),
              countIf(event = 'app_opened'),
              countIf(event = 'feature_used'),
              countIf(event = 'ai_request'),
              sumIf(toFloat(properties.minutes), event = 'deep_mode_ended'),
              countIf(event = 'feature_used' AND properties.feature = 'habit_done'),
              countIf(event = 'feature_used' AND properties.feature = 'task_done')
       FROM events WHERE ${real()} AND ${within(range * 2)} GROUP BY day ORDER BY day`,
    ),
    // Each active install-day counts towards the next 7 and 30 days, giving
    // rolling weekly and monthly actives for every day in the range.
    hogql(
      `SELECT d + k AS day, uniqIf(id, k < 7), uniq(id)
       FROM (SELECT DISTINCT distinct_id AS id, toDate(timestamp) AS d FROM events WHERE ${real()} AND ${within(range + 30)})
       ARRAY JOIN range(0, 30) AS k
       WHERE day <= today() AND day > today() - ${range}
       GROUP BY day ORDER BY day`,
    ),
    hogql(
      `SELECT toDate(first_at) AS day, count() FROM ${FIRST_SEEN}
       WHERE first_at > now() - INTERVAL ${range * 2} DAY GROUP BY day ORDER BY day`,
    ),
    hogql(
      `SELECT uniqIf(distinct_id, ${within(range)}), uniqIf(distinct_id, ${before(range)}),
              uniqIf(distinct_id, ${within(1)}), uniqIf(distinct_id, ${before(1)})
       FROM events WHERE ${real()} AND ${within(range * 2)}`,
    ),
  ]);
  const days = dayKeys(range * 2);
  const seriesDays = byDay(series);
  const freshDays = byDay(fresh);
  const rollingDays = byDay(rolling);
  const column = (rows: Map<string, Row>, i: number) => days.map((d) => num(rows.get(d)?.[i]));
  // Current period is the second half; the first half is only there for the comparison.
  const split = (values: number[]) => ({ values: values.slice(range), total: { now: sum(values.slice(range)), prev: sum(values.slice(0, range)) } });
  const current = days.slice(range);
  return {
    days: current,
    active: { now: num(totals[0]), prev: num(totals[1]) },
    today: { now: num(totals[2]), prev: num(totals[3]) },
    dau: column(seriesDays, 1).slice(range),
    wau: current.map((d) => num(rollingDays.get(d)?.[1])),
    mau: current.map((d) => num(rollingDays.get(d)?.[2])),
    newInstalls: split(column(freshDays, 1)),
    visits: split(column(seriesDays, 2)),
    uses: split(column(seriesDays, 3)),
    aiRequests: split(column(seriesDays, 4)),
    deepMinutes: split(column(seriesDays, 5)),
    habitsDone: split(column(seriesDays, 6)),
    tasksDone: split(column(seriesDays, 7)),
  };
};

const COHORT_WEEKS = 8;

const retention = async () => {
  const [[back = []], cohortRows] = await Promise.all([
    hogql(
      `SELECT count(),
              countIf(first_at < now() - INTERVAL 1 DAY), countIf(first_at < now() - INTERVAL 1 DAY AND last_at >= first_at + INTERVAL 1 DAY),
              countIf(first_at < now() - INTERVAL 7 DAY), countIf(first_at < now() - INTERVAL 7 DAY AND last_at >= first_at + INTERVAL 7 DAY),
              countIf(first_at < now() - INTERVAL 30 DAY), countIf(first_at < now() - INTERVAL 30 DAY AND last_at >= first_at + INTERVAL 30 DAY)
       FROM ${FIRST_SEEN}`,
    ),
    hogql(
      `SELECT toStartOfWeek(f.first_at, 1) AS cohort,
              dateDiff('week', toStartOfWeek(f.first_at, 1), toStartOfWeek(e.timestamp, 1)) AS wk,
              uniq(e.distinct_id)
       FROM events e JOIN ${FIRST_SEEN} AS f ON e.distinct_id = f.distinct_id
       WHERE ${real("e")} AND f.first_at > now() - INTERVAL ${COHORT_WEEKS + 2} WEEK
       GROUP BY cohort, wk ORDER BY cohort, wk LIMIT 2000`,
    ),
  ]);
  const cohorts = new Map<string, number[]>();
  for (const [cohort, wk, n] of cohortRows) {
    const weeks = cohorts.get(str(cohort)) ?? [];
    weeks[num(wk)] = num(n);
    cohorts.set(str(cohort), weeks);
  }
  return {
    installs: num(back[0]),
    cameBack: [1, 7, 30].map((days, i) => ({
      days,
      eligible: num(back[1 + i * 2]),
      back: num(back[2 + i * 2]),
    })),
    weeks: COHORT_WEEKS,
    cohorts: [...cohorts].map(([week, weeks]) => ({
      week: week.slice(0, 10),
      size: weeks[0] ?? 0,
      weeks: Array.from({ length: COHORT_WEEKS }, (_, w) => weeks[w + 1] ?? 0),
    })),
  };
};

const ACTIVE_DAY_BUCKETS = [
  { label: "1", min: 1, max: 1 },
  { label: "2-3", min: 2, max: 3 },
  { label: "4-7", min: 4, max: 7 },
  { label: "8-14", min: 8, max: 14 },
  { label: "15-30", min: 15, max: 30 },
  { label: "31+", min: 31, max: Infinity },
];

const engagement = async (range: Range) => {
  const [[totals = []], dayRows] = await Promise.all([
    hogql(
      `SELECT countIf(event = 'app_opened' AND ${within(range)}), countIf(event = 'feature_used' AND ${within(range)}),
              uniqIf(distinct_id, toDate(timestamp), ${within(range)}),
              countIf(event = 'app_opened' AND ${before(range)}), countIf(event = 'feature_used' AND ${before(range)}),
              uniqIf(distinct_id, toDate(timestamp), ${before(range)})
       FROM events WHERE ${real()} AND ${within(range * 2)}`,
    ),
    hogql(
      `SELECT days, count() FROM (
         SELECT distinct_id, uniq(toDate(timestamp)) AS days FROM events
         WHERE ${real()} AND ${within(range)} GROUP BY distinct_id
       ) GROUP BY days`,
    ),
  ]);
  const perDay = (count: number, installDays: number) => (installDays ? count / installDays : 0);
  return {
    visitsPerDay: { now: perDay(num(totals[0]), num(totals[2])), prev: perDay(num(totals[3]), num(totals[5])) },
    usesPerDay: { now: perDay(num(totals[1]), num(totals[2])), prev: perDay(num(totals[4]), num(totals[5])) },
    activeDays: ACTIVE_DAY_BUCKETS.filter((b) => b.min <= range).map((b) => ({
      label: b.label,
      installs: dayRows.reduce((total, [d, n]) => (num(d) >= b.min && num(d) <= b.max ? total + num(n) : total), 0),
    })),
  };
};

/** `features_snapshot` keys and what counts as "on". The app's FeatureSnapshot.kt owns the keys. */
const ENABLED: { label: string; key: string; on: string }[] = [
  { label: "Default home app", key: "default_launcher", on: "= true" },
  { label: "AI on", key: "ai_mode", on: "!= 'off'" },
  { label: "AI on this phone only", key: "ai_mode", on: "= 'local'" },
  { label: "AI chat", key: "chat_on", on: "= true" },
  { label: "Phone assistant", key: "assistant_role", on: "= true" },
  { label: "Habits", key: "habits", on: "> 0" },
  { label: "Habits on home", key: "habits_on_home", on: "= true" },
  { label: "Budget set", key: "spends_budget_set", on: "= true" },
  { label: "SMS access (spends)", key: "granted_sms", on: "= true" },
  { label: "Subscriptions", key: "subscriptions", on: "> 0" },
  { label: "Profiles (2 or more)", key: "profiles", on: "> 1" },
  { label: "Links", key: "links", on: "> 0" },
  { label: "App aliases", key: "aliases", on: "> 0" },
  { label: "Paused apps", key: "paused_apps", on: "> 0" },
  { label: "App lock", key: "app_lock", on: "= true" },
  { label: "OTP codes", key: "otp_codes", on: "= true" },
  { label: "Offers filter", key: "offers_filter", on: "= true" },
  { label: "Hide during Do Not Disturb", key: "dnd_hide", on: "= true" },
  { label: "Now playing", key: "now_playing", on: "= true" },
  { label: "Screen time", key: "screen_time_on", on: "= true" },
  { label: "Dock", key: "dock_mode", on: "= true" },
  { label: "Status bar shown", key: "status_bar", on: "= true" },
  { label: "Drawer shortcuts", key: "drawer_shortcuts", on: "= true" },
  { label: "Double-tap to lock", key: "double_tap_lock", on: "= true" },
  { label: "Hide amounts", key: "hide_amounts", on: "= true" },
  { label: "Daily tip", key: "daily_tip", on: "= true" },
  { label: "Drive backup", key: "backup_daily", on: "= true" },
  { label: "Own folder", key: "custom_folder", on: "= true" },
  { label: "Glance: steps", key: "glance_steps", on: "= true" },
  { label: "Glance: spend", key: "glance_spend", on: "= true" },
  { label: "Notification access", key: "granted_notification_listener", on: "= true" },
  { label: "Usage access", key: "granted_usage_stats", on: "= true" },
  { label: "Contacts access", key: "granted_contacts", on: "= true" },
];

const enabled = async () => {
  const keys = [...new Set(ENABLED.map((f) => f.key))];
  // Each install's latest snapshot from the last 8 days (it is sent once a day while ftw is used).
  const [row = []] = await hogql(
    `SELECT count(), ${ENABLED.map((f) => `avg(if(ifNull(${f.key} ${f.on}, false), 1, 0))`).join(", ")}
     FROM (
       SELECT distinct_id, ${keys.map((k) => `argMax(properties.${k}, timestamp) AS ${k}`).join(", ")}
       FROM events WHERE ${real()} AND event = 'features_snapshot' AND timestamp > now() - INTERVAL 8 DAY
       GROUP BY distinct_id
     )`,
  );
  const installs = num(row[0]);
  return {
    installs,
    rows: installs
      ? ENABLED.map((f, i) => ({ label: f.label, share: num(row[i + 1]) })).sort((a, b) => b.share - a.share)
      : [],
  };
};

const usage = async (range: Range) => {
  const rows = await hogql(
    `SELECT properties.feature AS f, countIf(${within(range)}) AS uses, uniqIf(distinct_id, ${within(range)}) AS n,
            countIf(${before(range)})
     FROM events WHERE ${real()} AND ${within(range * 2)} AND event = 'feature_used'
     GROUP BY f HAVING n > 0 ORDER BY n DESC, uses DESC LIMIT 100`,
  );
  return rows.map(([feature, uses, installs, prevUses]) => ({
    feature: str(feature),
    uses: num(uses),
    installs: num(installs),
    prevUses: num(prevUses),
  }));
};

const discovery = async (range: Range) => {
  const [firsts, sections] = await Promise.all([
    hogql(
      `SELECT properties.feature AS f, properties.source AS s, uniq(distinct_id)
       FROM events WHERE ${real()} AND ${within(range)} AND event = 'feature_used' AND properties.first_use
       GROUP BY f, s LIMIT 1000`,
    ),
    hogql(
      `SELECT properties.section AS s, uniq(distinct_id) AS n
       FROM events WHERE ${real()} AND ${within(range)} AND event = 'settings_opened'
       GROUP BY s ORDER BY n DESC LIMIT 50`,
    ),
  ]);
  const features = new Map<string, { installs: number; sources: Map<string, number> }>();
  const sources = new Map<string, number>();
  for (const [f, s, n] of firsts) {
    const entry = features.get(str(f)) ?? { installs: 0, sources: new Map() };
    entry.installs += num(n);
    entry.sources.set(str(s), (entry.sources.get(str(s)) ?? 0) + num(n));
    features.set(str(f), entry);
    sources.set(str(s), (sources.get(str(s)) ?? 0) + num(n));
  }
  return {
    features: [...features]
      .map(([feature, entry]) => ({
        feature,
        installs: entry.installs,
        sources: [...entry.sources].map(([source, n]) => ({ source, n })).sort((a, b) => b.n - a.n),
      }))
      .sort((a, b) => b.installs - a.installs),
    sources: [...sources].map(([source, n]) => ({ source, n })).sort((a, b) => b.n - a.n),
    sections: sections.map(([section, n]) => ({ section: str(section), installs: num(n) })),
  };
};

const ai = async (range: Range) => {
  const where = `${real()} AND ${within(range)} AND event = 'ai_request'`;
  const [[totals = []], splits, tools] = await Promise.all([
    hogql(
      `SELECT countIf(${within(range)}), uniqIf(distinct_id, ${within(range)}),
              quantileIf(0.5)(toFloat(properties.duration_ms), ${within(range)}),
              countIf(${within(range)} AND properties.outcome = 'success'),
              countIf(${before(range)}), countIf(${before(range)} AND properties.outcome = 'success')
       FROM events WHERE ${real()} AND ${within(range * 2)} AND event = 'ai_request'`,
    ),
    hogql(
      `SELECT properties.surface, properties.input, properties.runtime, properties.outcome, count()
       FROM events WHERE ${where} GROUP BY 1, 2, 3, 4 LIMIT 500`,
    ),
    hogql(
      `SELECT arrayJoin(JSONExtract(ifNull(toString(properties.tools), '[]'), 'Array(String)')) AS t, count() AS n
       FROM events WHERE ${where} GROUP BY t ORDER BY n DESC LIMIT 15`,
    ),
  ]);
  const tally = (index: number) => {
    const counts = new Map<string, number>();
    for (const row of splits) counts.set(str(row[index]), (counts.get(str(row[index])) ?? 0) + num(row[4]));
    return [...counts].map(([value, n]) => ({ value, n })).sort((a, b) => b.n - a.n);
  };
  return {
    requests: { now: num(totals[0]), prev: num(totals[4]) },
    success: { now: num(totals[3]), prev: num(totals[5]) },
    installs: num(totals[1]),
    medianMs: num(totals[2]),
    surface: tally(0),
    input: tally(1),
    runtime: tally(2),
    outcome: tally(3),
    tools: tools.map(([tool, n]) => ({ tool: str(tool), n: num(n) })),
  };
};

const ADVANCED_STEPS = [1, 3, 5, 8];

const advanced = async (range: Range) => {
  const rows = await hogql(
    `SELECT n, count() FROM (
       SELECT distinct_id, uniqIf(properties.feature, event = 'feature_used') AS n
       FROM events WHERE ${real()} AND ${within(range)} GROUP BY distinct_id
     ) GROUP BY n ORDER BY n`,
  );
  const active = rows.reduce((total, [, c]) => total + num(c), 0);
  return {
    active,
    histogram: rows.map(([n, c]) => ({ features: num(n), installs: num(c) })),
    steps: ADVANCED_STEPS.map((min) => ({
      min,
      installs: rows.reduce((total, [n, c]) => (num(n) >= min ? total + num(c) : total), 0),
    })),
  };
};

const helps = async (range: Range) => {
  const [[totals = []], [visits = []]] = await Promise.all([
    hogql(
      `SELECT countIf(event = 'deep_mode_ended'),
              quantileIf(0.5)(toFloat(properties.minutes), event = 'deep_mode_ended'),
              uniqIf(distinct_id, event = 'deep_mode_ended'),
              uniqIf(distinct_id, event = 'feature_used' AND properties.feature = 'habit_done'),
              uniqIf(distinct_id, event = 'feature_used' AND properties.feature = 'task_done')
       FROM events WHERE ${real()} AND ${within(range)}`,
    ),
    // Installs seen 14+ days ago and still around this week: visits a day in
    // their first week against this week.
    hogql(
      `SELECT count(), avg(early), avg(recent) FROM (
         SELECT e.distinct_id,
                countIf(e.timestamp < f.first_at + INTERVAL 7 DAY) / 7 AS early,
                countIf(e.timestamp > now() - INTERVAL 7 DAY) / 7 AS recent
         FROM events e JOIN ${FIRST_SEEN} AS f ON e.distinct_id = f.distinct_id
         WHERE ${real("e")} AND e.event = 'app_opened' AND f.first_at < now() - INTERVAL 14 DAY
         GROUP BY e.distinct_id
         HAVING recent > 0
       )`,
    ),
  ]);
  return {
    deepSessions: num(totals[0]),
    deepMedian: num(totals[1]),
    deepInstalls: num(totals[2]),
    habitInstalls: num(totals[3]),
    taskInstalls: num(totals[4]),
    compared: num(visits[0]),
    visitsFirstWeek: num(visits[1]),
    visitsThisWeek: num(visits[2]),
  };
};

/**
 * The desktop companion. People, not ids: before pairing a computer sends
 * under its own id and aliases it to the phone's id once paired, so
 * person_id counts a computer and its phone as one.
 */
const companion = async (range: Range) => {
  const [[paired = []], [people = []], daily, features, phoneAsks, os] = await Promise.all([
    // Each install's latest snapshot from the last 8 days, as in `enabled`.
    hogql(
      `SELECT count(), countIf(ifNull(toInt(paired), 0) > 0) FROM (
         SELECT distinct_id, argMax(properties.paired_computers, timestamp) AS paired
         FROM events WHERE ${real()} AND event = 'features_snapshot' AND timestamp > now() - INTERVAL 8 DAY
         GROUP BY distinct_id
       )`,
    ),
    hogql(`SELECT uniq(person_id) FROM events WHERE ${DESKTOP} AND ${within(range)}`),
    hogql(
      `SELECT toDate(timestamp) AS day, uniq(person_id)
       FROM events WHERE ${DESKTOP} AND ${within(range)} GROUP BY day ORDER BY day`,
    ),
    hogql(
      `SELECT properties.feature AS f, count(), uniq(person_id) AS n
       FROM events WHERE ${DESKTOP} AND ${within(range)} AND event = 'feature_used'
       GROUP BY f ORDER BY n DESC, count() DESC LIMIT 50`,
    ),
    hogql(
      `SELECT properties.feature AS f, uniq(distinct_id) AS n
       FROM events WHERE ${real()} AND ${within(range)} AND event = 'feature_used' AND properties.source = 'computer'
       GROUP BY f ORDER BY n DESC LIMIT 30`,
    ),
    hogql(
      `SELECT properties.os AS os, uniq(person_id) AS n
       FROM events WHERE ${DESKTOP} AND ${within(range)} GROUP BY os ORDER BY n DESC LIMIT 10`,
    ),
  ]);
  const days = dayKeys(range);
  const dailyRows = byDay(daily);
  return {
    snapshots: num(paired[0]),
    withComputer: num(paired[1]),
    days,
    dau: days.map((d) => num(dailyRows.get(d)?.[1])),
    people: num(people[0]),
    features: features.map(([feature, uses, n]) => ({ feature: str(feature), uses: num(uses), people: num(n) })),
    phoneAsks: phoneAsks.map(([feature, n]) => ({ feature: str(feature).replace(/^computer_/, ""), installs: num(n) })),
    os: os.map(([name, n]) => ({ os: str(name), people: num(n) })),
  };
};

// --- Loading ----------------------------------------------------------------

/** A section either has data or failed on its own; one bad query never blanks the page. */
export type Section<T> = { ok: true; data: T } | { ok: false };

const SECTIONS = { overview, retention, engagement, enabled, usage, discovery, ai, advanced, helps, companion };

export type Stats = {
  [K in keyof typeof SECTIONS]: Section<Awaited<ReturnType<(typeof SECTIONS)[K]>>>;
} & { loadedAt: number; range: Range };

export const statsConfigured = () =>
  Boolean(env.POSTHOG_PERSONAL_API_KEY && env.POSTHOG_PROJECT_ID && /^\d+$/.test(env.POSTHOG_PROJECT_ID));

const cache = new Map<Range, { at: number; stats: Promise<Stats> }>();

const load = async (range: Range): Promise<Stats> => {
  const names = Object.keys(SECTIONS) as (keyof typeof SECTIONS)[];
  const settled = await Promise.allSettled(names.map((name) => SECTIONS[name](range)));
  const stats: Record<string, unknown> = { loadedAt: Date.now(), range };
  settled.forEach((result, i) => {
    const name = names[i]!;
    if (result.status === "rejected") logger.warn(`Dashboard section ${name} failed: ${String(result.reason)}`);
    stats[name] = result.status === "fulfilled" ? { ok: true, data: result.value } : { ok: false };
  });
  return stats as Stats;
};

export const getStats = (range: Range): Promise<Stats> => {
  const hit = cache.get(range);
  if (hit && Date.now() - hit.at < CACHE_MS) return hit.stats;
  const stats = load(range);
  cache.set(range, { at: Date.now(), stats });
  // A load that throws outright should not be served for five minutes.
  stats.catch(() => cache.delete(range));
  return stats;
};
