import { Hono } from "hono";
import { cors } from "hono/cors";
import { requestId } from "hono/request-id";
import { serveStatic } from "@hono/node-server/serve-static";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { isProd, logger } from "./lib/index.js";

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
  title: "ftw — a quiet Android launcher",
  tagline: "Use your phone. Not the other way round.",
  description:
    "ftw is a quiet Android launcher. Just text. No icons, no ads, no feed. One search bar for apps, math, money, contacts, and commands — all on-device. One-time purchase.",
  url: "https://ftw.ordinity.com",
  ogImage: "https://ftw.ordinity.com/og-image.png",
  ogImageAlt: "ftw — a quiet Android launcher. Just text. No icons, no ads, no feed.",
  repo: "https://github.com/vkpdeveloper/ftw",
  playStore: "https://play.google.com/store/apps/details?id=com.vkpdeveloper.ftw",
  author: "vkpdeveloper",
  authorUrl: "https://github.com/vkpdeveloper",
  lastmod: "2026-07-09",
} as const;

const FAQ = [
  {
    q: "What is ftw?",
    a: "ftw is a minimalist launcher for Android. Instead of an icon grid, it gives you a Raycast-style command bar: swipe up, type, and launch apps, call contacts, do math, convert currency and timezones, log expenses, or run workflows from one field.",
  },
  {
    q: "How much does ftw cost?",
    a: "One-time purchase based on your storefront region — ₹299 in India, $10 elsewhere. No subscription, no ads, no freemium lock after a trial.",
  },
  {
    q: "Does ftw collect my data?",
    a: "No. Zero data leaves the device. The neural ranker trains on-device, bank SMS parsing for expense tracking happens locally, and there are no analytics, no tracking, and no ftw cloud account. All your data lives in plain JSON files in a folder you choose.",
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
      offers: [
        {
          "@type": "Offer",
          price: "299",
          priceCurrency: "INR",
          availability: "https://schema.org/InStock",
          description: "One-time purchase · India",
        },
        {
          "@type": "Offer",
          price: "10",
          priceCurrency: "USD",
          availability: "https://schema.org/InStock",
          description: "One-time purchase · outside India",
        },
      ],
      isAccessibleForFree: false,
      downloadUrl: SITE.playStore,
      installUrl: SITE.playStore,
      author: { "@id": `${SITE.url}/#person` },
      image: SITE.ogImage,
      featureList: [...FEATURE_LIST],
      sameAs: [SITE.playStore],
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
    <link rel="icon" href="/favicon.ico" sizes="any" />
    <link rel="icon" type="image/png" sizes="32x32" href="/favicon-32x32.png" />
    <link rel="apple-touch-icon" sizes="180x180" href="/apple-touch-icon.png" />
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
          <p class="mt-4">ftw requests permissions only when needed for a feature. Accessibility access powers optional conveniences: the double-tap-to-lock action, lock and screenshot system commands, and workflows triggered when an app opens; ftw observes only which app comes to the foreground and never reads or stores screen content. Notification access and SMS access support optional on-device transaction detection. Contacts access supports contact search and calling. Usage access supports screen-time information and local app ranking. Health Connect access reads step counts for the glance bar. Overlay, exact alarm, and battery-optimization permissions support reminders, workflows, and the transaction-entry overlay.</p>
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
        <span>ftw · one-time purchase</span>
        <a class="text-fg" href="${SITE.playStore}">play store</a>
      </div>
    </footer>
  </body>
</html>`;

const PUBLIC_DIR = join(dirname(fileURLToPath(import.meta.url)), "../public");
const SERVER_DIR = join(dirname(fileURLToPath(import.meta.url)), "..");
const landingHtml = Bun.file(join(SERVER_DIR, "landing.html"));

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

const htmlHeaders = {
  "Content-Type": "text/html; charset=utf-8",
  "Cache-Control": "public, max-age=300",
} as const;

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

const isIndiaCountry = (code: string) => code.trim().toUpperCase() === "IN";

const applyLandingPricing = (html: string, countryCode: string) => {
  const india = isIndiaCountry(countryCode);
  const amount = india ? "₹299" : "$10";
  const region = india ? "India" : "International";
  // Server-side paint so users never flash both prices.
  // Use a replacer fn — "$10" would be misread as "$1" + "0" in a string replacement.
  return html
    .replace(
      /(<[^>]*\bdata-price-amount\b[^>]*>)([^<]*)(<\/)/g,
      (_m, open: string, _old: string, close: string) => `${open}${amount}${close}`,
    )
    .replace(
      /(<[^>]*\bdata-price-region\b[^>]*>)([^<]*)(<\/)/g,
      (_m, open: string, _old: string, close: string) => `${open}${region}${close}`,
    );
};

const serveLanding = async (c: {
  req: { header: (name: string) => string | undefined };
  body: (data: string, status: number, headers: Record<string, string>) => Response;
}) => {
  let html = await landingHtml.text();
  // Inject structured data once, after the theme-color meta.
  if (!html.includes("application/ld+json")) {
    html = html.replace(
      "</head>",
      `    <script type="application/ld+json">${structuredDataJson}</script>\n  </head>`,
    );
  }
  // Prefer edge geo headers (Vercel / Cloudflare). Empty → client fallback.
  const country = (
    c.req.header("x-vercel-ip-country") ||
    c.req.header("cf-ipcountry") ||
    c.req.header("x-country-code") ||
    ""
  ).toUpperCase();
  if (!html.includes('data-country=')) {
    html = html.replace("<html lang=\"en\">", `<html lang="en" data-country="${country}">`);
  } else {
    html = html.replace(/data-country="[^"]*"/, `data-country="${country}"`);
  }
  if (country) {
    html = applyLandingPricing(html, country);
  }
  return c.body(html, 200, htmlHeaders);
};

app.get("/", serveLanding);

// Old landing variants → home
app.get("/v2", (c) => c.redirect("/", 301));
app.get("/v3", (c) => c.redirect("/", 301));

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

- One-time purchase (region-based storefront pricing) — no subscription
- Android 7.0+ (API 24), tablets, landscape and e-ink supported, 19 languages
- Privacy: on-device processing — no ads, no tracking, no analytics, no ftw cloud account
- The search ranker is a neural net trained entirely on-device
- Expense tracking parses bank SMS locally; every spend is a JSON file the user owns
- Deep mode blocks social apps and silences the phone with one toggle
- Habit streaks (up to five habits, 21-day cycles) live on the home screen as plain text
- Workflows: trigger-action automations (time, charger, headset, Bluetooth, screen, boot)
- All configuration lives in one config.json, syncable with any file-sync tool

## Links

- [Website](${SITE.url}/): landing page
- [Google Play](${SITE.playStore}): download ftw
- [Pricing](${SITE.url}/#pricing): one-time purchase
- [Privacy](${SITE.url}/privacy): privacy policy

## FAQ

${FAQ.map((item) => `### ${item.q}\n\n${item.a}`).join("\n\n")}
`;

app.get("/privacy", (c) => c.html(renderPrivacyPage()));
app.get("/robots.txt", (c) => c.text(ROBOTS_TXT));
app.get("/sitemap.xml", (c) =>
  c.body(SITEMAP_XML, 200, { "Content-Type": "application/xml; charset=utf-8" }),
);
app.get("/llms.txt", (c) => c.text(LLMS_TXT));
app.get("/health", (c) => c.json({ status: "ok" }));
app.get("/api/hello", (c) => c.json({ message: "Hello from FTW Server!" }));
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
