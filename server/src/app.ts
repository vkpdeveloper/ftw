import { Hono } from "hono";
import { cors } from "hono/cors";
import { requestId } from "hono/request-id";
import { serveStatic } from "@hono/node-server/serve-static";
import { join } from "node:path";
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
    "ftw is a minimalist, ad-free Android launcher. Text-only home screen, gesture-driven, on-device. For the win.",
  url: "https://ftw.ordinity.com",
  repo: "https://github.com/vkpdeveloper/ftw",
  license: "AGPL-3.0",
} as const;

const DRAWER_ROWS = [
  { query: "12*40", result: "480" },
  { query: "100 usd inr", result: "8,320" },
  { query: "5pm tokyo to bengaluru", result: "1:30 PM" },
  { query: "mom", result: "call" },
  { query: "torch", result: "" },
  { query: "coffee 220", result: "220 · coffee" },
] as const;

const HOME_APPS = ["messages", "camera", "maps", "music"] as const;

const HABITS = [
  { name: "read", streak: 12, done: true },
  { name: "walk", streak: 8, done: true },
  { name: "meditate", streak: 3, done: false },
] as const;

const PRIVACY_LINES = [
  "on-device neural ranker - no query leaves the phone",
  "no analytics, no tracking, no ads",
  "all your data lives in a single config.json",
  "spends are weekly JSON files you can grep, sync, or delete",
] as const;

const CONFIG_SNIPPET = `{
  "theme": "dark",
  "home_apps": 4,
  "alignment": "left",
  "swipe_up": "app drawer",
  "swipe_down": "search"
}`;

const FINANCE_TREE = `finance/
  2026-W22.json
  2026-W21.json
  2026-W20.json`;

const PUBLIC_DIR = join(process.cwd(), "public");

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

const drawerMarkup = DRAWER_ROWS.map(
  (row) => `
    <div class="grid grid-cols-[1fr_auto] items-baseline gap-6 border-b border-fg-10 py-5">
      <div class="font-mono text-base sm:text-lg">
        <span class="text-fg-40 mr-3">&gt;</span>
        <span class="text-fg">${escapeHtml(row.query)}</span>
      </div>
      <div class="font-mono text-sm text-fg-50 sm:text-base">${row.result ? escapeHtml(row.result) : '<span class="text-fg-25">...</span>'}</div>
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

const privacyMarkup = PRIVACY_LINES.map(
  (line) => `
    <li class="flex items-start gap-6 border-b border-fg-10 py-5">
      <span class="mt-2 inline-block h-1.5 w-1.5 shrink-0 rounded-full bg-fg-50" aria-hidden="true"></span>
      <span class="text-fg leading-relaxed">${escapeHtml(line)}</span>
    </li>`,
).join("");

const renderLandingPage = () => `<!doctype html>
<html lang="en">
  <head>
    <meta charset="utf-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover" />
    <meta name="color-scheme" content="dark" />
    <meta name="theme-color" content="#000000" />
    <title>ftw - for the win</title>
    <meta name="description" content="${escapeHtml(SITE.description)}" />
    <meta property="og:title" content="ftw" />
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
          <nav class="flex items-center gap-6 text-fg-50">
            <a href="#drawer" class="hover:text-fg">drawer</a>
            <a href="#habits" class="hover:text-fg">habits</a>
            <a href="#finance" class="hover:text-fg">finance</a>
            <a href="${SITE.repo}" class="hover:text-fg">github</a>
          </nav>
        </div>
      </div>
    </header>

    <main>
      <section class="pt-32 pb-24 sm:pt-40 sm:pb-32">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          <div class="text-xs uppercase tracking-[0.2em] text-fg-40">for the win</div>
          <h1 class="mt-6 text-[clamp(4rem,18vw,11rem)] leading-[0.95] font-light tracking-tight">ftw<span class="text-fg-40">.</span></h1>
          <p class="mt-10 max-w-xl text-lg font-light text-fg leading-relaxed sm:text-xl">${escapeHtml(SITE.tagline)}</p>
          <div class="mt-12 flex flex-wrap items-center gap-3">
            <a href="${SITE.repo}" class="inline-flex items-center gap-2 border border-fg px-5 py-2.5 text-sm font-light hover:bg-fg hover:text-bg transition-colors">view on github <span aria-hidden="true">&nearr;</span></a>
            <a href="${SITE.repo}#build-it-yourself" class="inline-flex items-center gap-2 px-5 py-2.5 text-sm font-light text-fg-50 hover:text-fg transition-colors">build it yourself</a>
          </div>
        </div>
      </section>

      <hr class="my-24 border-0 h-px bg-fg-10" />

      <section id="drawer" class="scroll-mt-24">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          <div class="mb-10 text-xs uppercase tracking-[0.2em] text-fg-40">the drawer</div>
          <h2 class="mb-3 text-2xl font-light leading-tight sm:text-3xl">One field. Everything you do on your phone.</h2>
          <p class="mb-10 max-w-xl text-fg-50 leading-relaxed">Type anything. Apps, contacts, math, currency, timezones, system commands, money. A neural ranker learns what you pick and bumps it up next time. All on-device.</p>
          <div class="border-t border-fg-10">${drawerMarkup}</div>
        </div>
      </section>

      <hr class="my-24 border-0 h-px bg-fg-10" />

      <section id="home">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          <div class="mb-10 text-xs uppercase tracking-[0.2em] text-fg-40">home</div>
          <h2 class="mb-3 text-2xl font-light leading-tight sm:text-3xl">Zero to eight apps. Plain text. No icons.</h2>
          <p class="mb-10 max-w-xl text-fg-50 leading-relaxed">Pick the apps that matter. Long-press a slot to set, tap to launch. Hide everything else. The home screen is for using, not for looking.</p>
          <div class="border-t border-fg-10 py-12">
            <div class="flex flex-col gap-4 text-3xl font-light tracking-tight sm:text-4xl">${homeAppsMarkup}</div>
          </div>
        </div>
      </section>

      <hr class="my-24 border-0 h-px bg-fg-10" />

      <section id="habits">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          <div class="mb-10 text-xs uppercase tracking-[0.2em] text-fg-40">habits</div>
          <h2 class="mb-3 text-2xl font-light leading-tight sm:text-3xl">Streaks as text. No streaks as dopamine.</h2>
          <p class="mb-10 max-w-xl text-fg-50 leading-relaxed">Up to five habits at a time. 21-day cycles, one grace day per cycle. Tap a habit to mark today done. No flames, no notifications, no guilt.</p>
          <div class="border-t border-fg-10">${habitsMarkup}</div>
        </div>
      </section>

      <hr class="my-24 border-0 h-px bg-fg-10" />

      <section id="finance">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          <div class="mb-10 text-xs uppercase tracking-[0.2em] text-fg-40">finance</div>
          <h2 class="mb-3 text-2xl font-light leading-tight sm:text-3xl">Every spend is a JSON file you own.</h2>
          <p class="mb-10 max-w-xl text-fg-50 leading-relaxed">Bank SMS in, line item out. Categorise in one tap. Daily and weekly breakdowns live in plain JSON inside your own folder - sync via Syncthing, grep on your laptop, or back it up however you want.</p>
          <div class="grid gap-12 sm:grid-cols-[1fr_1fr]">
            <div>
              <div class="text-xs uppercase tracking-[0.2em] text-fg-40 mb-4">on disk</div>
              <pre class="font-mono text-sm leading-relaxed text-fg-50 whitespace-pre">${escapeHtml(FINANCE_TREE)}</pre>
            </div>
            <div>
              <div class="text-xs uppercase tracking-[0.2em] text-fg-40 mb-4">private</div>
              <p class="text-fg-50 leading-relaxed">Toggle <span class="text-fg">Privacy mode</span> to blur every visible amount and percent. Your numbers, your eyes only.</p>
            </div>
          </div>
        </div>
      </section>

      <hr class="my-24 border-0 h-px bg-fg-10" />

      <section id="config">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          <div class="mb-10 text-xs uppercase tracking-[0.2em] text-fg-40">configuration</div>
          <h2 class="mb-3 text-2xl font-light leading-tight sm:text-3xl">config.json is the source of truth.</h2>
          <p class="mb-10 max-w-xl text-fg-50 leading-relaxed">Every setting persists to a single JSON file in your chosen folder. Edit it on a laptop, sync it with your file-sync tool of choice, and FTW picks up the change on next refresh.</p>
          <pre class="overflow-x-auto border-t border-b border-fg-10 py-8 font-mono text-sm leading-relaxed text-fg-50"><code>${escapeHtml(CONFIG_SNIPPET)}</code></pre>
        </div>
      </section>

      <hr class="my-24 border-0 h-px bg-fg-10" />

      <section id="privacy">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          <div class="mb-10 text-xs uppercase tracking-[0.2em] text-fg-40">privacy</div>
          <h2 class="mb-3 text-2xl font-light leading-tight sm:text-3xl">The default is zero data leaves the device.</h2>
          <ul class="border-t border-fg-10">${privacyMarkup}</ul>
        </div>
      </section>

      <hr class="my-24 border-0 h-px bg-fg-10" />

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
      <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
        <div class="flex flex-col gap-4 text-sm text-fg-50 sm:flex-row sm:items-center sm:justify-between">
          <div class="flex items-center gap-3">
            <span class="font-light tracking-tight">ftw</span>
            <span class="text-fg-25">&middot;</span>
            <span>${SITE.license}</span>
          </div>
          <div class="flex items-center gap-6">
            <a class="text-fg hover:text-fg" href="${SITE.repo}">github</a>
            <a class="text-fg hover:text-fg" href="${SITE.repo}#readme">readme</a>
            <a class="text-fg hover:text-fg" href="${SITE.repo}/releases">releases</a>
          </div>
        </div>
      </div>
    </footer>
  </body>
</html>`;

export const app = new Hono();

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

export type AppType = typeof app;
