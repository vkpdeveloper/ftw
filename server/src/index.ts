import { Hono } from "hono";
import { cors } from "hono/cors";
import { requestId } from "hono/request-id";
import { serveStatic } from "@hono/node-server/serve-static";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { env, isProd, logger } from "./lib/index.js";

const colors = {
  reset: "\x1b[0m",
  red: "\x1b[31m",
  green: "\x1b[32m",
  yellow: "\x1b[33m",
  blue: "\x1b[34m",
  magenta: "\x1b[35m",
  cyan: "\x1b[36m",
  gray: "\x1b[90m",
} as const;

const SITE = {
  name: "ftw",
  tagline: "A launcher for using your phone, not the other way round.",
  description:
    "ftw is a Raycast-style launcher for Android. One command bar replaces your icon grid, calculator, expense tracker, and most reasons you unlock your phone. Open source, on-device, ad-free.",
  url: "https://ftw.ordinity.com",
  repo: "https://github.com/vkpdeveloper/ftw",
  license: "GPL-3.0",
} as const;

const SCREEN_TIME_BARS = [
  { label: "average smartphone user", value: "8h 04m", width: "100%", strong: false },
  { label: "what ftw is built to get you to", value: "1h 30m", width: "19%", strong: true },
] as const;

const DRAWER_ROWS = [
  { query: "12*40", result: "480", hint: "calculator" },
  { query: "100 usd inr", result: "8,320", hint: "live fx" },
  { query: "5pm tokyo to bengaluru", result: "1:30 PM", hint: "timezones" },
  { query: "today + 3 weeks", result: "jul 2", hint: "date math" },
  { query: "mom", result: "call", hint: "contacts" },
  { query: "torch", result: "on", hint: "system" },
  { query: "coffee 220", result: "logged", hint: "money log" },
  { query: "clipboard", result: "history", hint: "clipboard" },
  { query: "wind down", result: "run", hint: "workflow" },
] as const;

const HOME_APPS = ["messages", "camera", "maps", "music"] as const;

const HABITS = [
  { name: "read", streak: 12, done: true },
  { name: "walk", streak: 8, done: true },
  { name: "meditate", streak: 3, done: false },
] as const;

const WORKFLOW_STEPS = ["dnd on", "set alarm app ready", "screen off"] as const;

const COMPOUND_PAIRS = [
  {
    combo: "command bar x finance",
    text: "Type coffee 220. The spend is logged, categorised, and counted against your budget. You never opened an app.",
  },
  {
    combo: "command bar x workflows",
    text: "Every workflow you build becomes a command. Type its name from anywhere, it runs.",
  },
  {
    combo: "habits x home screen",
    text: "Your streaks live exactly where you used to doomscroll. Tap a habit name to mark it done.",
  },
  {
    combo: "finance x glance bar",
    text: "Today's spend sits on your home screen next to the clock. It stares back before you spend more.",
  },
  {
    combo: "deep mode x dnd",
    text: "One toggle blocks twenty social apps and silences the phone. When you exit, you write down what you got done.",
  },
  {
    combo: "config.json x everything",
    text: "Every feature above is a line in one JSON file. Edit it on your laptop, sync it, version it with git.",
  },
] as const;

const PRIVACY_LINES = [
  "the neural ranker trains on-device - no query ever leaves the phone",
  "bank SMS parsing happens locally - your transactions stay yours",
  "no analytics, no tracking, no ads, no account, no cloud",
  "all your data lives in plain JSON files in a folder you choose",
] as const;

const NUMBERS = [
  { value: "0", label: "ads" },
  { value: "0", label: "trackers" },
  { value: "0", label: "accounts" },
  { value: "1", label: "config file" },
  { value: "19", label: "languages" },
  { value: "100%", label: "open source" },
] as const;

const CONFIG_SNIPPET = `{
  "theme": "dark",
  "home_apps": 4,
  "swipe_up": "app drawer",
  "swipe_down": "search",
  "habits": ["read", "walk", "meditate"],
  "workflows": ["wind down", "deep work"]
}`;

const FINANCE_TREE = `<root>/
  config.json
  finance/
    2026-W24.json
    2026-W23.json
    2026-W22.json`;

const PUBLIC_DIR = join(dirname(fileURLToPath(import.meta.url)), "../public");

const getStatusColor = (status: number) => {
  if (status >= 500) return colors.red;
  if (status >= 400) return colors.yellow;
  if (status >= 300) return colors.cyan;
  if (status >= 200) return colors.green;
  return colors.gray;
};

const getMethodColor = (method: string) => {
  switch (method) {
    case "GET":
      return colors.green;
    case "POST":
      return colors.cyan;
    case "PUT":
      return colors.yellow;
    case "DELETE":
      return colors.red;
    case "PATCH":
      return colors.magenta;
    default:
      return colors.gray;
  }
};

const getLevelColor = (level: string) => {
  switch (level) {
    case "error":
      return colors.red;
    case "warn":
      return colors.yellow;
    case "info":
      return colors.blue;
    default:
      return colors.gray;
  }
};

const escapeHtml = (value: string) =>
  value
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");

const sectionLabel = (label: string) =>
  `<div class="mb-10 text-xs uppercase tracking-[0.2em] text-fg-40">${escapeHtml(label)}</div>`;

const screenTimeMarkup = SCREEN_TIME_BARS.map(
  (bar) => `
    <div class="py-4">
      <div class="mb-3 flex items-baseline justify-between gap-4">
        <span class="text-sm ${bar.strong ? "text-fg" : "text-fg-50"}">${escapeHtml(bar.label)}</span>
        <span class="font-mono text-sm ${bar.strong ? "text-fg" : "text-fg-50"}">${escapeHtml(bar.value)}</span>
      </div>
      <div class="h-1.5 w-full bg-fg-06"><div class="h-full ${bar.strong ? "bg-fg" : "bg-fg-25"}" style="width:${bar.width}"></div></div>
    </div>`,
).join("");

const drawerMarkup = DRAWER_ROWS.map(
  (row) => `
    <div class="grid grid-cols-[1fr_auto] items-baseline gap-4 border-b border-fg-10 py-4 sm:py-5">
      <div class="min-w-0 font-mono text-sm sm:text-base">
        <span class="text-fg-40 mr-3">&gt;</span>
        <span class="text-fg break-words">${escapeHtml(row.query)}</span>
      </div>
      <div class="flex items-baseline gap-3 sm:gap-4">
        <span class="font-mono text-sm text-fg-50 sm:text-base">${escapeHtml(row.result)}</span>
        <span class="hidden w-20 text-right font-mono text-xs text-fg-25 sm:inline">${escapeHtml(row.hint)}</span>
      </div>
    </div>`,
).join("");

const homeAppsMarkup = HOME_APPS.map((appName) => `<div>${escapeHtml(appName)}</div>`).join("");

const habitsMarkup = HABITS.map(
  (habit) => `
    <div class="flex items-baseline justify-between gap-6 border-b border-fg-10 py-5">
      <div class="flex items-baseline gap-4 text-lg sm:text-xl">
        <span class="inline-block h-1.5 w-1.5 rounded-full ${habit.done ? "bg-fg" : "bg-fg-25"}" aria-hidden="true"></span>
        <span class="font-light">${escapeHtml(habit.name)}</span>
      </div>
      <span class="font-mono text-sm text-fg-50">${habit.streak}</span>
    </div>`,
).join("");

const workflowMarkup = WORKFLOW_STEPS.map(
  (step, index) => `
    <div class="flex items-baseline gap-4 border-b border-fg-10 py-4">
      <span class="w-6 shrink-0 font-mono text-xs text-fg-25">0${index + 1}</span>
      <span class="font-mono text-sm text-fg sm:text-base">${escapeHtml(step)}</span>
    </div>`,
).join("");

const compoundMarkup = COMPOUND_PAIRS.map(
  (pair) => `
    <div class="border-t border-fg-10 py-8">
      <div class="mb-3 font-mono text-xs uppercase tracking-[0.15em] text-fg-40">${escapeHtml(pair.combo)}</div>
      <p class="max-w-xl text-fg-50 leading-relaxed">${escapeHtml(pair.text)}</p>
    </div>`,
).join("");

const privacyMarkup = PRIVACY_LINES.map(
  (line) => `
    <li class="flex items-start gap-6 border-b border-fg-10 py-5">
      <span class="mt-2 inline-block h-1.5 w-1.5 shrink-0 rounded-full bg-fg-50" aria-hidden="true"></span>
      <span class="text-fg leading-relaxed">${escapeHtml(line)}</span>
    </li>`,
).join("");

const numbersMarkup = NUMBERS.map(
  (item) => `
    <div class="border-t border-fg-10 py-6">
      <div class="text-3xl font-light tracking-tight sm:text-4xl">${escapeHtml(item.value)}</div>
      <div class="mt-2 text-sm text-fg-50">${escapeHtml(item.label)}</div>
    </div>`,
).join("");

const renderLandingPage = () => `<!doctype html>
<html lang="en">
  <head>
    <meta charset="utf-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover" />
    <meta name="color-scheme" content="dark" />
    <meta name="theme-color" content="#000000" />
    <title>ftw - Raycast for your Android home screen</title>
    <meta name="description" content="${escapeHtml(SITE.description)}" />
    <meta property="og:title" content="ftw - Raycast for your Android home screen" />
    <meta property="og:description" content="${escapeHtml(SITE.description)}" />
    <meta property="og:type" content="website" />
    <meta property="og:url" content="${escapeHtml(SITE.url)}" />
    <link rel="stylesheet" href="/styles.css" />
    <link rel="icon" href="data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 100 100'%3E%3Crect width='100' height='100' fill='%23000'/%3E%3Ctext x='50' y='66' font-family='system-ui,sans-serif' font-size='56' font-weight='300' text-anchor='middle' fill='white'%3Ef%3C/text%3E%3C/svg%3E" />
  </head>
  <body class="bg-bg text-fg font-sans antialiased">
    <header class="pt-8 sm:pt-10">
      <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
        <div class="flex items-center justify-between text-sm">
          <a href="/" class="font-light tracking-tight">${SITE.name}</a>
          <nav class="flex items-center gap-4 text-fg-50 sm:gap-6">
            <a href="#command-bar" class="hover:text-fg">command bar</a>
            <a href="#focus" class="hover:text-fg">focus</a>
            <a href="#finance" class="hover:text-fg">finance</a>
            <a href="${SITE.repo}" class="hover:text-fg">github</a>
          </nav>
        </div>
      </div>
    </header>
    <main>
      <section class="pt-28 pb-20 sm:pt-40 sm:pb-28">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          <div class="text-xs uppercase tracking-[0.2em] text-fg-40">ftw &middot; open-source android launcher</div>
          <h1 class="mt-8 text-[clamp(2.75rem,9vw,5.5rem)] leading-[1.02] font-light tracking-tight">Your phone takes<br />8 hours a day.<br /><span class="text-fg-40">Take them back.</span></h1>
          <p class="mt-10 max-w-xl text-lg font-light text-fg leading-relaxed sm:text-xl">ftw is Raycast for your Android home screen. One command bar replaces your icon grid, your calculator, your expense tracker, and most of the reasons you unlock your phone.</p>
          <div class="mt-12 flex flex-wrap items-center gap-3">
            <a href="${SITE.repo}" class="inline-flex items-center gap-2 border border-fg px-5 py-2.5 text-sm font-light hover:bg-fg hover:text-bg transition-colors">view on github <span aria-hidden="true">&nearr;</span></a>
            <a href="${SITE.repo}#build-it-yourself" class="inline-flex items-center gap-2 px-5 py-2.5 text-sm font-light text-fg-50 hover:text-fg transition-colors">build it yourself</a>
          </div>
          <div class="mt-20 border-t border-fg-10">${screenTimeMarkup}</div>
          <p class="mt-4 text-sm text-fg-40 leading-relaxed">No icons to wander into. No feed to fall into. You unlock, you do the thing, you put the phone down.</p>
        </div>
      </section>
      <hr class="my-20 border-0 h-px bg-fg-10 sm:my-24" />
      <section id="command-bar" class="scroll-mt-24">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          ${sectionLabel("the command bar")}
          <h2 class="mb-3 text-2xl font-light leading-tight sm:text-3xl">If you&#39;ve used Raycast, you already know how this works.</h2>
          <p class="mb-10 max-w-xl text-fg-50 leading-relaxed">Swipe up, type, done. Apps, contacts, math, currency, timezones, date math, clipboard history, system toggles, money logging, workflows. A neural ranker learns what you pick for each query and bumps it up next time - trained entirely on-device.</p>
          <div class="border-t border-fg-10">${drawerMarkup}</div>
          <p class="mt-6 text-sm text-fg-40 leading-relaxed">Anything that matches nothing falls through to web search. One field, zero dead ends.</p>
        </div>
      </section>
      <hr class="my-20 border-0 h-px bg-fg-10 sm:my-24" />
      <section id="home">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          ${sectionLabel("home")}
          <h2 class="mb-3 text-2xl font-light leading-tight sm:text-3xl">Zero to eight apps. Plain text. No icons.</h2>
          <p class="mb-10 max-w-xl text-fg-50 leading-relaxed">Pick the apps that matter and hide everything else. Around them: the time, today&#39;s screen time, your habit streaks, and a glance bar with battery, today&#39;s spend, next alarm, and steps. Everything you check compulsively, answered in one look.</p>
          <div class="border-t border-fg-10 py-12">
            <div class="font-mono text-sm text-fg-50">9:41 &middot; wed, jun 11</div>
            <div class="mt-8 flex flex-col gap-4 text-3xl font-light tracking-tight sm:text-4xl">${homeAppsMarkup}</div>
            <div class="mt-10 font-mono text-xs text-fg-40 sm:text-sm">1h 12m today &middot; 86% &middot; &#8377;220 spent &middot; alarm 6:30 &middot; 4,213 steps</div>
          </div>
        </div>
      </section>
      <hr class="my-20 border-0 h-px bg-fg-10 sm:my-24" />
      <section id="focus" class="scroll-mt-24">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          ${sectionLabel("deep mode")}
          <h2 class="mb-3 text-2xl font-light leading-tight sm:text-3xl">One toggle. Twenty social apps gone.</h2>
          <p class="mb-16 max-w-xl text-fg-50 leading-relaxed">Deep mode blocks Instagram, YouTube, Twitter, Reddit and the rest of the usual suspects, flips on Do Not Disturb, and starts a session. When you come back out, it asks one question: what did you get done? The answer is logged to a file you own.</p>
          ${sectionLabel("habits")}
          <h3 class="mb-3 text-xl font-light leading-tight sm:text-2xl">Streaks as text. Not streaks as dopamine.</h3>
          <p class="mb-10 max-w-xl text-fg-50 leading-relaxed">Up to five habits, 21-day cycles, one grace day per cycle. Tap a habit on the home screen to mark today done. No flames, no notifications, no guilt.</p>
          <div class="border-t border-fg-10">${habitsMarkup}</div>
        </div>
      </section>
      <hr class="my-20 border-0 h-px bg-fg-10 sm:my-24" />
      <section id="finance" class="scroll-mt-24">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          ${sectionLabel("finance")}
          <h2 class="mb-3 text-2xl font-light leading-tight sm:text-3xl">Every spend is a JSON file you own.</h2>
          <p class="mb-10 max-w-xl text-fg-50 leading-relaxed">A bank SMS arrives, ftw parses it on-device and floats a one-tap overlay to categorise it. Daily and weekly breakdowns, top merchants, a budget with a live &quot;money left&quot; number, and a nightly check for spends you forgot to log. Privacy mode blurs every amount on screen.</p>
          <div class="grid gap-12 sm:grid-cols-2">
            <div>
              <div class="mb-4 text-xs uppercase tracking-[0.2em] text-fg-40">on disk</div>
              <pre class="font-mono text-sm leading-relaxed text-fg-50 whitespace-pre">${escapeHtml(FINANCE_TREE)}</pre>
            </div>
            <div>
              <div class="mb-4 text-xs uppercase tracking-[0.2em] text-fg-40">yours</div>
              <p class="text-fg-50 leading-relaxed">Weekly files in a folder you pick. Sync with Syncthing, grep on your laptop, version with git. No bank logins, no aggregator, no one else&#39;s server.</p>
            </div>
          </div>
        </div>
      </section>
      <hr class="my-20 border-0 h-px bg-fg-10 sm:my-24" />
      <section id="workflows">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          ${sectionLabel("workflows")}
          <h2 class="mb-3 text-2xl font-light leading-tight sm:text-3xl">If charger connects at 10pm, wind down.</h2>
          <p class="mb-10 max-w-xl text-fg-50 leading-relaxed">Trigger-action automations, no extra app. Triggers: time of day, charger, headset, Bluetooth, app launched or closed, screen on or off, unlock, boot. Actions: launch apps, open URLs, run system commands, send SMS, chain other workflows - or run any of it manually by typing its name in the command bar.</p>
          <div class="border-t border-fg-10">
            <div class="flex items-baseline gap-4 border-b border-fg-10 py-4">
              <span class="w-6 shrink-0 font-mono text-xs text-fg-25">if</span>
              <span class="font-mono text-sm text-fg-50">charger connected &middot; after 10pm</span>
            </div>
            ${workflowMarkup}
          </div>
        </div>
      </section>
      <hr class="my-20 border-0 h-px bg-fg-10 sm:my-24" />
      <section id="compound">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          ${sectionLabel("it compounds")}
          <h2 class="mb-10 text-2xl font-light leading-tight sm:text-3xl">None of these are separate apps. That&#39;s the point.</h2>
          ${compoundMarkup}
        </div>
      </section>
      <hr class="my-20 border-0 h-px bg-fg-10 sm:my-24" />
      <section id="config">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          ${sectionLabel("configuration")}
          <h2 class="mb-3 text-2xl font-light leading-tight sm:text-3xl">config.json is the source of truth.</h2>
          <p class="mb-10 max-w-xl text-fg-50 leading-relaxed">Every setting persists to a single JSON file in your chosen folder. Edit it on a laptop, sync it with your file-sync tool of choice, and ftw picks up the change on next refresh. Tablets, landscape, e-ink screens, and 19 languages supported.</p>
          <pre class="overflow-x-auto border-t border-b border-fg-10 py-8 font-mono text-sm leading-relaxed text-fg-50"><code>${escapeHtml(CONFIG_SNIPPET)}</code></pre>
        </div>
      </section>
      <hr class="my-20 border-0 h-px bg-fg-10 sm:my-24" />
      <section id="privacy">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          ${sectionLabel("privacy")}
          <h2 class="mb-10 text-2xl font-light leading-tight sm:text-3xl">The default is zero data leaves the device.</h2>
          <ul class="border-t border-fg-10">${privacyMarkup}</ul>
          <div class="mt-16 grid grid-cols-2 gap-x-8 sm:grid-cols-3">${numbersMarkup}</div>
        </div>
      </section>
      <hr class="my-20 border-0 h-px bg-fg-10 sm:my-24" />
      <section>
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          <div class="max-w-xl">
            <p class="text-2xl font-light leading-snug sm:text-3xl">Use your phone.<br /><span class="text-fg-40">Not the other way round.</span></p>
            <div class="mt-10 flex flex-wrap items-center gap-3">
              <a href="${SITE.repo}" class="inline-flex items-center gap-2 border border-fg px-5 py-2.5 text-sm font-light hover:bg-fg hover:text-bg transition-colors">view on github <span aria-hidden="true">&nearr;</span></a>
              <a href="${SITE.repo}/releases" class="inline-flex items-center gap-2 px-5 py-2.5 text-sm font-light text-fg-50 hover:text-fg transition-colors">releases</a>
            </div>
          </div>
        </div>
      </section>
    </main>
    <footer class="mt-32 border-t border-fg-10 py-12">
      <div class="mx-auto w-full max-w-2xl px-6 sm:px-8"><div class="flex flex-col gap-4 text-sm text-fg-50 sm:flex-row sm:items-center sm:justify-between"><div class="flex items-center gap-3"><span class="font-light tracking-tight">ftw</span><span class="text-fg-25">&middot;</span><span>${SITE.license}</span></div><div class="flex items-center gap-6"><a class="text-fg hover:text-fg" href="${SITE.repo}">github</a><a class="text-fg hover:text-fg" href="${SITE.repo}#readme">readme</a><a class="text-fg hover:text-fg" href="${SITE.repo}/releases">releases</a></div></div></div>
    </footer>
  </body>
</html>`;

const app = new Hono();

app.use(requestId());
app.use("*", cors());

app.use("*", async (c, next) => {
  const start = Date.now();
  const method = c.req.method;
  const path = c.req.path;
  const requestId = c.req.header("x-request-id") || c.var.requestId;

  await next();

  const duration = Date.now() - start;
  const status = c.res.status;
  const level = status >= 500 ? "error" : status >= 400 ? "warn" : "info";
  const levelColor = getLevelColor(level);
  const methodColor = getMethodColor(method);
  const statusColor = getStatusColor(status);
  const message = `${methodColor}${method}${colors.reset} ${path} -> ${statusColor}${status}${colors.reset} (${colors.gray}${duration}ms${colors.reset}) [${colors.gray}req-id: ${requestId}${colors.reset}]`;

  if (isProd) {
    logger[level as "info" | "warn" | "error"](
      `${method} ${path} -> ${status} (${duration}ms) [req-id: ${requestId}]`,
    );
  } else {
    console.log(`${levelColor}[${level.toUpperCase()}]${colors.reset} ${message}`);
  }
});

app.use("/*", serveStatic({ root: PUBLIC_DIR }));

app.get("/", (c) => c.html(renderLandingPage()));
app.get("/health", (c) => c.json({ status: "ok" }));
app.get("/api/hello", (c) => c.json({ message: "Hello from FTW Server!" }));
app.get("/favicon.ico", (c) => c.body(null, 204));
app.get("/favicon.png", (c) => c.body(null, 204));

app.notFound((c) => c.json({ error: "Not Found" }, 404));

app.onError((err, c) => {
  const requestId = c.req.header("x-request-id") || c.var.requestId;
  logger.error(`[req-id: ${requestId}] Unhandled error: ${err.message}`);
  return c.json({ error: "Internal Server Error" }, 500);
});

if (isProd) {
  const signals: ("SIGTERM" | "SIGINT")[] = ["SIGTERM", "SIGINT"];
  signals.forEach((signal) => {
    process.on(signal, () => {
      logger.info(`Received ${signal}, shutting down gracefully...`);
      process.exit(0);
    });
  });
}

export default app;
