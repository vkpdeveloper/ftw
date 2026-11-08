import { env, isProd, logger } from "../lib/index.js";

/**
 * Reads the app's anonymous usage stats from PostHog with HogQL. Runs only on
 * the server: the personal API key never reaches the browser. Results are
 * cached in memory for five minutes per server instance.
 */

const CACHE_MS = 5 * 60 * 1000;
const QUERY_TIMEOUT_MS = 20_000;

/**
 * Real phones only in production: agents and developers test on emulators all
 * day. Local dev keeps them so the page has something to show.
 */
const real = (alias = "") =>
  isProd ? `NOT ifNull(${alias ? `${alias}.` : ""}properties.$is_emulator, false)` : "1";

const DAYS_30 = "timestamp > now() - INTERVAL 30 DAY";
const FIRST_SEEN = `(SELECT distinct_id, min(timestamp) AS first_at, max(timestamp) AS last_at FROM events WHERE ${real()} GROUP BY distinct_id)`;

type Row = (string | number | boolean | null)[];

const num = (v: Row[number] | undefined) => (typeof v === "number" ? v : Number(v ?? 0) || 0);
const str = (v: Row[number] | undefined) => (v == null ? "" : String(v));

const hogql = async (query: string): Promise<Row[]> => {
  const res = await fetch(
    `https://us.posthog.com/api/projects/${env.POSTHOG_PROJECT_ID}/query/`,
    {
      method: "POST",
      headers: {
        Authorization: `Bearer ${env.POSTHOG_PERSONAL_API_KEY}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ query: { kind: "HogQLQuery", query }, name: "ftw dashboard" }),
      signal: AbortSignal.timeout(QUERY_TIMEOUT_MS),
    },
  );
  if (!res.ok) throw new Error(`PostHog query -> ${res.status}`);
  const body = (await res.json()) as { results?: Row[] };
  return body.results ?? [];
};

// --- Sections ---------------------------------------------------------------

const users = async () => {
  const [[totals = []], daily, fresh] = await Promise.all([
    hogql(
      `SELECT uniqIf(distinct_id, timestamp > now() - INTERVAL 1 DAY),
              uniqIf(distinct_id, timestamp > now() - INTERVAL 7 DAY),
              uniq(distinct_id)
       FROM events WHERE ${real()} AND ${DAYS_30}`,
    ),
    hogql(
      `SELECT toDate(timestamp) AS day, uniq(distinct_id)
       FROM events WHERE ${real()} AND ${DAYS_30} GROUP BY day ORDER BY day`,
    ),
    hogql(
      `SELECT toDate(first_at) AS day, count() FROM ${FIRST_SEEN}
       WHERE first_at > now() - INTERVAL 30 DAY GROUP BY day ORDER BY day`,
    ),
  ]);
  const newIn = (days: number) => {
    const from = dayKey(days - 1);
    return fresh.reduce((sum, r) => (str(r[0]).slice(0, 10) >= from ? sum + num(r[1]) : sum), 0);
  };
  return {
    dau: num(totals[0]),
    wau: num(totals[1]),
    mau: num(totals[2]),
    new7: newIn(7),
    new30: newIn(30),
    daily: lastDays(30, daily),
  };
};

/** UTC yyyy-mm-dd for [daysAgo] days before today, matching PostHog's toDate in a UTC project. */
const dayKey = (daysAgo: number) => new Date(Date.now() - daysAgo * 86_400_000).toISOString().slice(0, 10);

/** One value per day for the last [days] days, oldest first, zero where nothing came in. */
const lastDays = (days: number, rows: Row[]) => {
  const byDay = new Map(rows.map((r) => [str(r[0]).slice(0, 10), num(r[1])]));
  return Array.from({ length: days }, (_, i) => {
    const day = dayKey(days - 1 - i);
    return { day, value: byDay.get(day) ?? 0 };
  });
};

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
       WHERE ${real("e")} AND f.first_at > now() - INTERVAL 8 WEEK
       GROUP BY cohort, wk ORDER BY cohort, wk LIMIT 1000`,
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
    cohorts: [...cohorts].map(([week, weeks]) => ({
      week: week.slice(0, 10),
      size: weeks[0] ?? 0,
      weeks: [1, 2, 3, 4].map((w) => weeks[w] ?? 0),
    })),
  };
};

const ACTIVE_DAY_BUCKETS = [
  { label: "1 day", min: 1, max: 1 },
  { label: "2 to 3", min: 2, max: 3 },
  { label: "4 to 7", min: 4, max: 7 },
  { label: "8 to 14", min: 8, max: 14 },
  { label: "15 or more", min: 15, max: Infinity },
];

const engagement = async () => {
  const [[totals = []], dayRows] = await Promise.all([
    hogql(
      `SELECT countIf(event = 'app_opened'), countIf(event = 'feature_used'), uniq(distinct_id, toDate(timestamp))
       FROM events WHERE ${real()} AND ${DAYS_30}`,
    ),
    hogql(
      `SELECT days, count() FROM (
         SELECT distinct_id, uniq(toDate(timestamp)) AS days FROM events
         WHERE ${real()} AND ${DAYS_30} GROUP BY distinct_id
       ) GROUP BY days`,
    ),
  ]);
  const installDays = num(totals[2]);
  return {
    visitsPerDay: installDays ? num(totals[0]) / installDays : 0,
    usesPerDay: installDays ? num(totals[1]) / installDays : 0,
    activeDays: ACTIVE_DAY_BUCKETS.map((b) => ({
      label: b.label,
      installs: dayRows.reduce((sum, [d, n]) => (num(d) >= b.min && num(d) <= b.max ? sum + num(n) : sum), 0),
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

const usage = async () => {
  const rows = await hogql(
    `SELECT properties.feature AS f, count(), uniq(distinct_id) AS n
     FROM events WHERE ${real()} AND ${DAYS_30} AND event = 'feature_used'
     GROUP BY f ORDER BY n DESC LIMIT 100`,
  );
  return rows.map(([feature, uses, installs]) => ({
    feature: str(feature),
    uses: num(uses),
    installs: num(installs),
  }));
};

const discovery = async () => {
  const [firsts, sections] = await Promise.all([
    hogql(
      `SELECT properties.feature AS f, properties.source AS s, uniq(distinct_id)
       FROM events WHERE ${real()} AND event = 'feature_used' AND properties.first_use
       GROUP BY f, s LIMIT 1000`,
    ),
    hogql(
      `SELECT properties.section AS s, uniq(distinct_id) AS n
       FROM events WHERE ${real()} AND ${DAYS_30} AND event = 'settings_opened'
       GROUP BY s ORDER BY n DESC LIMIT 50`,
    ),
  ]);
  const features = new Map<string, { installs: number; sources: Map<string, number> }>();
  for (const [f, s, n] of firsts) {
    const entry = features.get(str(f)) ?? { installs: 0, sources: new Map() };
    entry.installs += num(n);
    entry.sources.set(str(s), (entry.sources.get(str(s)) ?? 0) + num(n));
    features.set(str(f), entry);
  }
  return {
    features: [...features]
      .map(([feature, { installs, sources }]) => ({
        feature,
        installs,
        sources: [...sources].map(([source, n]) => ({ source, n })).sort((a, b) => b.n - a.n),
      }))
      .sort((a, b) => b.installs - a.installs),
    sections: sections.map(([section, n]) => ({ section: str(section), installs: num(n) })),
  };
};

const ai = async () => {
  const where = `${real()} AND ${DAYS_30} AND event = 'ai_request'`;
  const [[totals = []], splits, tools] = await Promise.all([
    hogql(`SELECT count(), uniq(distinct_id), quantile(0.5)(toFloat(properties.duration_ms)) FROM events WHERE ${where}`),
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
    requests: num(totals[0]),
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

const advanced = async () => {
  const rows = await hogql(
    `SELECT n, count() FROM (
       SELECT distinct_id, uniqIf(properties.feature, event = 'feature_used') AS n
       FROM events WHERE ${real()} AND timestamp > now() - INTERVAL 7 DAY GROUP BY distinct_id
     ) GROUP BY n`,
  );
  const weekly = rows.reduce((sum, [, c]) => sum + num(c), 0);
  return {
    weekly,
    steps: ADVANCED_STEPS.map((min) => ({
      min,
      installs: rows.reduce((sum, [n, c]) => (num(n) >= min ? sum + num(c) : sum), 0),
    })),
  };
};

const helps = async () => {
  const [[totals = []], [visits = []]] = await Promise.all([
    hogql(
      `SELECT countIf(event = 'deep_mode_ended'),
              sumIf(toFloat(properties.minutes), event = 'deep_mode_ended'),
              quantileIf(0.5)(toFloat(properties.minutes), event = 'deep_mode_ended'),
              uniqIf(distinct_id, event = 'deep_mode_ended'),
              countIf(event = 'feature_used' AND properties.feature = 'habit_done'),
              uniqIf(distinct_id, event = 'feature_used' AND properties.feature = 'habit_done'),
              countIf(event = 'feature_used' AND properties.feature = 'task_done'),
              uniqIf(distinct_id, event = 'feature_used' AND properties.feature = 'task_done')
       FROM events WHERE ${real()} AND ${DAYS_30}`,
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
    deepMinutes: num(totals[1]),
    deepMedian: num(totals[2]),
    deepInstalls: num(totals[3]),
    habitsDone: num(totals[4]),
    habitInstalls: num(totals[5]),
    tasksDone: num(totals[6]),
    taskInstalls: num(totals[7]),
    compared: num(visits[0]),
    visitsFirstWeek: num(visits[1]),
    visitsThisWeek: num(visits[2]),
  };
};

// --- Loading ----------------------------------------------------------------

/** A section either has data or failed on its own; one bad query never blanks the page. */
export type Section<T> = { ok: true; data: T } | { ok: false };

const SECTIONS = { users, retention, engagement, enabled, usage, discovery, ai, advanced, helps };

export type Stats = {
  [K in keyof typeof SECTIONS]: Section<Awaited<ReturnType<(typeof SECTIONS)[K]>>>;
} & { loadedAt: number };

export const statsConfigured = () =>
  Boolean(env.POSTHOG_PERSONAL_API_KEY && env.POSTHOG_PROJECT_ID && /^\d+$/.test(env.POSTHOG_PROJECT_ID));

let cache: { at: number; stats: Promise<Stats> } | null = null;

const load = async (): Promise<Stats> => {
  const names = Object.keys(SECTIONS) as (keyof typeof SECTIONS)[];
  const settled = await Promise.allSettled(names.map((name) => SECTIONS[name]()));
  const stats = { loadedAt: Date.now() } as Record<string, unknown>;
  settled.forEach((result, i) => {
    const name = names[i]!;
    if (result.status === "rejected") logger.warn(`Dashboard section ${name} failed: ${String(result.reason)}`);
    stats[name] = result.status === "fulfilled" ? { ok: true, data: result.value } : { ok: false };
  });
  return stats as Stats;
};

export const getStats = (): Promise<Stats> => {
  if (cache && Date.now() - cache.at < CACHE_MS) return cache.stats;
  const stats = load();
  cache = { at: Date.now(), stats };
  // A load that throws outright should not be served for five minutes.
  stats.catch(() => {
    cache = null;
  });
  return stats;
};
