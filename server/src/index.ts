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
  title: "ftw — open-source Android launcher with a Raycast-style command bar",
  tagline: "A launcher for using your phone, not the other way round.",
  description:
    "ftw is a free, open-source Android launcher. One Raycast-style command bar replaces your icon grid, calculator, and expense tracker. On-device, ad-free, private.",
  url: "https://ftw.ordinity.com",
  ogImage: "https://ftw.ordinity.com/og-image.png",
  ogImageAlt:
    "ftw — your phone takes 8 hours a day, take them back. Raycast-style command bar for Android.",
  repo: "https://github.com/vkpdeveloper/ftw",
  author: "vkpdeveloper",
  authorUrl: "https://github.com/vkpdeveloper",
  license: "GPL-3.0",
  lastmod: "2026-06-12",
} as const;

const FAQ = [
  {
    q: "What is ftw?",
    a: "ftw is a free, open-source launcher for Android. Instead of an icon grid, it gives you a Raycast-style command bar: swipe up, type, and launch apps, call contacts, do math, convert currency and timezones, log expenses, or run workflows from one field.",
  },
  {
    q: "Is ftw free and open source?",
    a: "Yes. ftw is licensed under GPL-3.0 with the full source code on GitHub. There are no ads, no accounts, and no paid tiers. You can install it from GitHub releases or build it yourself.",
  },
  {
    q: "Does ftw collect my data?",
    a: "No. Zero data leaves the device. The neural ranker trains on-device, bank SMS parsing for expense tracking happens locally, and there are no analytics, no tracking, and no cloud. All your data lives in plain JSON files in a folder you choose.",
  },
  {
    q: "What can the ftw command bar do?",
    a: "Search and launch apps, call or message contacts, calculate, convert currency with live rates, convert timezones, do date math, view clipboard history, toggle system settings like the torch, log expenses, and run trigger-action workflows. Anything that matches nothing falls through to web search.",
  },
  {
    q: "Which Android versions does ftw support?",
    a: "ftw supports Android 7.0 (API 24) and newer, including tablets, landscape, and e-ink screens, with 19 languages.",
  },
] as const;

const FEATURE_LIST = [
  "Raycast-style command bar for apps, contacts, and smart results",
  "Calculator, live currency conversion, timezone and date math",
  "On-device expense tracking with bank SMS parsing",
  "Habit streaks on the home screen",
  "Deep mode: block social apps and silence the phone with one toggle",
  "Trigger-action workflow automations",
  "Single config.json as the source of truth, syncable with any file-sync tool",
  "No ads, no tracking, no accounts — zero data leaves the device",
] as const;

const STRUCTURED_DATA = {
  "@context": "https://schema.org",
  "@graph": [
    {
      "@type": "Person",
      "@id": `${SITE.url}/#person`,
      name: SITE.author,
      url: SITE.authorUrl,
    },
    {
      "@type": "WebSite",
      "@id": `${SITE.url}/#website`,
      url: `${SITE.url}/`,
      name: SITE.name,
      description: SITE.description,
      inLanguage: "en",
      publisher: { "@id": `${SITE.url}/#person` },
    },
    {
      "@type": "WebPage",
      "@id": `${SITE.url}/#webpage`,
      url: `${SITE.url}/`,
      name: SITE.title,
      description: SITE.description,
      isPartOf: { "@id": `${SITE.url}/#website` },
      about: { "@id": `${SITE.url}/#app` },
      primaryImageOfPage: SITE.ogImage,
      dateModified: SITE.lastmod,
      inLanguage: "en",
    },
    {
      "@type": "SoftwareApplication",
      "@id": `${SITE.url}/#app`,
      name: SITE.name,
      url: `${SITE.url}/`,
      description: SITE.description,
      applicationCategory: "UtilitiesApplication",
      operatingSystem: "Android 7.0+",
      offers: { "@type": "Offer", price: "0", priceCurrency: "USD" },
      isAccessibleForFree: true,
      license: "https://www.gnu.org/licenses/gpl-3.0.html",
      downloadUrl: `${SITE.repo}/releases`,
      installUrl: `${SITE.repo}/releases`,
      softwareHelp: `${SITE.repo}#readme`,
      sameAs: [SITE.repo],
      author: { "@id": `${SITE.url}/#person` },
      image: SITE.ogImage,
      featureList: [...FEATURE_LIST],
    },
    {
      "@type": "FAQPage",
      "@id": `${SITE.url}/#faq`,
      mainEntity: FAQ.map((item) => ({
        "@type": "Question",
        name: item.q,
        acceptedAnswer: { "@type": "Answer", text: item.a },
      })),
    },
  ],
} as const;

const structuredDataJson = JSON.stringify(STRUCTURED_DATA).replaceAll("<", "\\u003c");

const renderPrivacyPage = () => `<!doctype html>
<html lang="en">
  <head>
    <meta charset="utf-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover" />
    <meta name="color-scheme" content="dark" />
    <meta name="theme-color" content="#000000" />
    <title>Privacy policy — ftw</title>
    <meta name="description" content="How the ftw Android launcher handles permissions and data." />
    <meta name="robots" content="index, follow" />
    <link rel="canonical" href="${SITE.url}/privacy" />
    <link rel="stylesheet" href="/styles.css" />
    <link rel="icon" href="/icon.svg" type="image/svg+xml" />
  </head>
  <body class="bg-bg text-fg font-sans antialiased">
    <header class="border-b border-fg-10 py-6">
      <div class="mx-auto flex w-full max-w-2xl items-center justify-between px-6 sm:px-8">
        <a href="/" class="font-light tracking-tight">ftw</a>
        <a href="/" class="text-sm text-fg-50 hover:text-fg">home</a>
      </div>
    </header>
    <main class="mx-auto w-full max-w-2xl px-6 py-16 sm:px-8 sm:py-24">
      <h1 class="text-4xl font-light tracking-tight sm:text-5xl">Privacy policy</h1>
      <p class="mt-5 text-sm text-fg-40">Effective 5 July 2026</p>

      <div class="mt-14 space-y-12 text-base leading-relaxed text-fg-50">
        <section>
          <h2 class="text-xl font-normal text-fg">Summary</h2>
          <p class="mt-4">ftw is an Android launcher built to work without advertising, analytics, tracking, or an ftw account. Personal information used by launcher features is processed on your device. ftw does not sell personal information.</p>
        </section>

        <section>
          <h2 class="text-xl font-normal text-fg">Information processed on your device</h2>
          <p class="mt-4">Depending on the features you enable, ftw may process installed-app information, app usage statistics, contacts, SMS transaction messages, notification content, clipboard entries, Health Connect step counts, alarms, battery state, Bluetooth state, and finance or habit records you enter. This information supports app search, screen-time summaries, contact actions, transaction detection, clipboard history, glance information, workflows, habits, and budgeting.</p>
          <p class="mt-4">These features are optional. Their data remains in local app storage or in the folder you select for ftw configuration and finance files. Android system settings can be used to revoke permissions at any time.</p>
        </section>

        <section>
          <h2 class="text-xl font-normal text-fg">Network requests</h2>
          <p class="mt-4">ftw can access the internet for features you request, including currency conversion rates, webpage titles, web searches, and links opened in external services. Those providers receive the technical information normally sent with an internet request, such as an IP address. Their own privacy policies govern that processing.</p>
        </section>

        <section>
          <h2 class="text-xl font-normal text-fg">Permissions</h2>
          <p class="mt-4">ftw requests permissions only when needed for a feature. Accessibility access is used for the optional double-tap-to-lock action. Notification access and SMS access support optional on-device transaction detection. Contacts access supports contact search and calling. Usage access supports screen-time information and local app ranking. Health Connect access reads step counts for the glance bar. Overlay, exact alarm, and battery-optimization permissions support reminders, workflows, and the transaction-entry overlay.</p>
        </section>

        <section>
          <h2 class="text-xl font-normal text-fg">Storage, retention, and deletion</h2>
          <p class="mt-4">ftw stores settings and feature data locally. You control retained files in the root folder you select. You can delete those files, clear the app's storage, or uninstall ftw to remove locally stored data. ftw does not maintain a remote user profile to delete.</p>
        </section>

        <section>
          <h2 class="text-xl font-normal text-fg">Children</h2>
          <p class="mt-4">ftw is a general-purpose utility and is not directed to children. The app does not knowingly collect children's personal information.</p>
        </section>

        <section>
          <h2 class="text-xl font-normal text-fg">Security and changes</h2>
          <p class="mt-4">Local processing reduces the amount of information transmitted, but no device or storage method is completely secure. This policy may be updated when ftw's features or legal requirements change. The effective date above identifies the current version.</p>
        </section>

        <section>
          <h2 class="text-xl font-normal text-fg">Contact</h2>
          <p class="mt-4">Questions about this policy can be submitted through the <a class="text-fg underline decoration-fg-25 underline-offset-4 hover:decoration-fg" href="${SITE.repo}/issues">ftw GitHub issue tracker</a>.</p>
        </section>
      </div>
    </main>
    <footer class="border-t border-fg-10 py-10">
      <div class="mx-auto flex w-full max-w-2xl items-center justify-between px-6 text-sm text-fg-50 sm:px-8">
        <span>ftw · GPL-3.0</span>
        <a class="text-fg" href="${SITE.repo}">source code</a>
      </div>
    </footer>
  </body>
</html>`;

const SCREEN_TIME_BARS = [
  { label: "average smartphone user", value: "8h 04m", width: "100%", strong: false },
  { label: "what ftw is built to get you to", value: "1h 30m", width: "19%", strong: true },
] as const;

const DRAWER_ROWS = [
  { query: "12*40", result: "480", hint: "calculator" },
  { query: "100 usd inr", result: "8,320", hint: "live fx" },
  { query: "5pm tokyo to bengaluru", result: "1:30 PM", hint: "timezones" },
  { query: "mom", result: "call", hint: "contacts" },
  { query: "coffee 220", result: "logged", hint: "money log" },
  { query: "wind down", result: "run", hint: "workflow" },
] as const;

const FEATURE_LINES = [
  { name: "deep mode", text: "one toggle blocks social apps and silences the phone" },
  { name: "habits", text: "streaks as plain text on your home screen, no dopamine tricks" },
  { name: "finance", text: "bank SMS parsed on-device, every spend a JSON file you own" },
  { name: "workflows", text: "trigger-action automations - charger at 10pm, wind down" },
  { name: "config.json", text: "one file is the source of truth, sync it however you like" },
  { name: "privacy", text: "no ads, no tracking, no account - zero data leaves the device" },
] as const;

const PUBLIC_DIR = join(dirname(fileURLToPath(import.meta.url)), "../public");
const SERVER_DIR = join(dirname(fileURLToPath(import.meta.url)), "..");

const v2Html = Bun.file(join(SERVER_DIR, "v2.html"));
const v2Css = Bun.file(join(SERVER_DIR, "v2.css"));
const v2Js = Bun.file(join(SERVER_DIR, "v2.js"));
const v3Html = Bun.file(join(SERVER_DIR, "v3.html"));
const v3Css = Bun.file(join(SERVER_DIR, "v3.css"));
const v3Js = Bun.file(join(SERVER_DIR, "v3.js"));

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

const featuresMarkup = FEATURE_LINES.map(
  (feature) => `
    <div class="grid grid-cols-[7rem_1fr] items-baseline gap-4 border-b border-fg-10 py-4 sm:grid-cols-[9rem_1fr] sm:py-5">
      <span class="font-mono text-xs uppercase tracking-[0.15em] text-fg-40">${escapeHtml(feature.name)}</span>
      <span class="text-sm text-fg-50 leading-relaxed sm:text-base">${escapeHtml(feature.text)}</span>
    </div>`,
).join("");

const renderLandingPage = () => `<!doctype html>
<html lang="en">
  <head>
    <meta charset="utf-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover" />
    <meta name="color-scheme" content="dark" />
    <meta name="theme-color" content="#000000" />
    <title>${escapeHtml(SITE.title)}</title>
    <meta name="description" content="${escapeHtml(SITE.description)}" />
    <meta name="author" content="${escapeHtml(SITE.author)}" />
    <meta name="robots" content="index, follow, max-snippet:-1, max-image-preview:large, max-video-preview:-1" />
    <link rel="canonical" href="${SITE.url}/" />
    <meta property="og:site_name" content="${escapeHtml(SITE.name)}" />
    <meta property="og:title" content="${escapeHtml(SITE.title)}" />
    <meta property="og:description" content="${escapeHtml(SITE.description)}" />
    <meta property="og:type" content="website" />
    <meta property="og:url" content="${SITE.url}/" />
    <meta property="og:locale" content="en_US" />
    <meta property="og:image" content="${SITE.ogImage}" />
    <meta property="og:image:width" content="1200" />
    <meta property="og:image:height" content="630" />
    <meta property="og:image:type" content="image/png" />
    <meta property="og:image:alt" content="${escapeHtml(SITE.ogImageAlt)}" />
    <meta name="twitter:card" content="summary_large_image" />
    <meta name="twitter:title" content="${escapeHtml(SITE.title)}" />
    <meta name="twitter:description" content="${escapeHtml(SITE.description)}" />
    <meta name="twitter:image" content="${SITE.ogImage}" />
    <meta name="twitter:image:alt" content="${escapeHtml(SITE.ogImageAlt)}" />
    <link rel="stylesheet" href="/styles.css" />
    <link rel="icon" href="/icon.svg" type="image/svg+xml" />
    <link rel="apple-touch-icon" href="/apple-touch-icon.png" />
    <script type="application/ld+json">${structuredDataJson}</script>
  </head>
  <body class="bg-bg text-fg font-sans antialiased">
    <header class="pt-8 sm:pt-10">
      <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
        <div class="flex items-center justify-between text-sm">
          <a href="/" class="font-light tracking-tight">${SITE.name}</a>
          <nav class="flex items-center gap-4 text-fg-50 sm:gap-6">
            <a href="#command-bar" class="hover:text-fg">command bar</a>
            <a href="${SITE.repo}/releases" class="hover:text-fg">releases</a>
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
          <p class="mb-10 max-w-xl text-fg-50 leading-relaxed">Swipe up, type, done. Apps, contacts, math, currency, timezones, system toggles, money logging, workflows - one field for all of it, ranked by an on-device neural net that learns what you pick.</p>
          <div class="border-t border-fg-10">${drawerMarkup}</div>
          <p class="mt-6 text-sm text-fg-40 leading-relaxed">Anything that matches nothing falls through to web search. One field, zero dead ends.</p>
        </div>
      </section>
      <hr class="my-20 border-0 h-px bg-fg-10 sm:my-24" />
      <section id="features">
        <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">
          ${sectionLabel("also in the box")}
          <h2 class="mb-10 text-2xl font-light leading-tight sm:text-3xl">Not separate apps. That&#39;s the point.</h2>
          <div class="border-t border-fg-10">${featuresMarkup}</div>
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
      <div class="mx-auto w-full max-w-2xl px-6 sm:px-8"><div class="flex flex-col gap-4 text-sm text-fg-50 sm:flex-row sm:items-center sm:justify-between"><div class="flex items-center gap-3"><span class="font-light tracking-tight">ftw</span><span class="text-fg-25">&middot;</span><span>${SITE.license}</span></div><div class="flex items-center gap-6"><a class="text-fg hover:text-fg" href="/privacy">privacy</a><a class="text-fg hover:text-fg" href="${SITE.repo}">github</a><a class="text-fg hover:text-fg" href="${SITE.repo}#readme">readme</a><a class="text-fg hover:text-fg" href="${SITE.repo}/releases">releases</a></div></div></div>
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

app.get("/v2", async (c) =>
  c.body(await v2Html.text(), 200, { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "public, max-age=300" }),
);
app.get("/v2.css", async (c) =>
  c.body(await v2Css.text(), 200, { "Content-Type": "text/css; charset=utf-8", "Cache-Control": "public, max-age=3600" }),
);
app.get("/v2.js", async (c) =>
  c.body(await v2Js.text(), 200, {
    "Content-Type": "application/javascript; charset=utf-8",
    "Cache-Control": "public, max-age=3600",
  }),
);

app.get("/v3", async (c) =>
  c.body(await v3Html.text(), 200, { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "public, max-age=300" }),
);
app.get("/v3.css", async (c) =>
  c.body(await v3Css.text(), 200, { "Content-Type": "text/css; charset=utf-8", "Cache-Control": "public, max-age=3600" }),
);
app.get("/v3.js", async (c) =>
  c.body(await v3Js.text(), 200, {
    "Content-Type": "application/javascript; charset=utf-8",
    "Cache-Control": "public, max-age=3600",
  }),
);

app.use("/*", serveStatic({ root: PUBLIC_DIR }));

const ROBOTS_TXT = `# ftw — ${SITE.url}
User-agent: *
Allow: /

# AI / answer-engine crawlers are welcome
User-agent: GPTBot
Allow: /

User-agent: OAI-SearchBot
Allow: /

User-agent: ChatGPT-User
Allow: /

User-agent: ClaudeBot
Allow: /

User-agent: Claude-User
Allow: /

User-agent: Claude-SearchBot
Allow: /

User-agent: PerplexityBot
Allow: /

User-agent: Google-Extended
Allow: /

User-agent: CCBot
Allow: /

Sitemap: ${SITE.url}/sitemap.xml
`;

const SITEMAP_XML = `<?xml version="1.0" encoding="UTF-8"?>
<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
  <url>
    <loc>${SITE.url}/</loc>
    <lastmod>${SITE.lastmod}</lastmod>
    <changefreq>monthly</changefreq>
    <priority>1.0</priority>
  </url>
  <url>
    <loc>${SITE.url}/privacy</loc>
    <lastmod>2026-07-05</lastmod>
    <changefreq>yearly</changefreq>
    <priority>0.5</priority>
  </url>
</urlset>
`;

const LLMS_TXT = `# ftw

> ${SITE.description}

ftw replaces the Android home screen with a Raycast-style command bar. Swipe up, type, and: launch apps, call contacts, calculate, convert currency with live rates, convert timezones, do date math, view clipboard history, toggle system settings, log expenses, and run workflows. Queries that match nothing fall through to web search.

## Key facts

- Free and open source (${SITE.license}): ${SITE.repo}
- Android 7.0+ (API 24), tablets, landscape and e-ink supported, 19 languages
- Privacy: zero data leaves the device — no ads, no tracking, no analytics, no accounts, no cloud
- The search ranker is a neural net trained entirely on-device
- Expense tracking parses bank SMS locally; every spend is a JSON file the user owns
- Deep mode blocks social apps and silences the phone with one toggle
- Habit streaks (up to five habits, 21-day cycles) live on the home screen as plain text
- Workflows: trigger-action automations (time, charger, headset, Bluetooth, screen, boot)
- All configuration lives in one config.json, syncable with any file-sync tool

## Links

- [Website](${SITE.url}/): landing page
- [GitHub](${SITE.repo}): source code and README
- [Releases](${SITE.repo}/releases): downloadable APKs

## FAQ

${FAQ.map((item) => `### ${item.q}\n\n${item.a}`).join("\n\n")}
`;

app.get("/", (c) => c.html(renderLandingPage()));
app.get("/privacy", (c) => c.html(renderPrivacyPage()));
app.get("/robots.txt", (c) => c.text(ROBOTS_TXT));
app.get("/sitemap.xml", (c) =>
  c.body(SITEMAP_XML, 200, { "Content-Type": "application/xml; charset=utf-8" }),
);
app.get("/llms.txt", (c) => c.text(LLMS_TXT));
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
