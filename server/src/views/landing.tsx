import { Container, Divider, Footer, Layout, SectionLabel, SectionLead, SectionTitle, SITE } from "./layout.js";

type DrawerRow = { query: string; result: string };

const DRAWER_ROWS: ReadonlyArray<DrawerRow> = [
  { query: "12*40", result: "480" },
  { query: "100 usd inr", result: "8,320" },
  { query: "5pm tokyo to bengaluru", result: "1:30 PM" },
  { query: "mom", result: "call" },
  { query: "torch", result: "" },
  { query: "coffee 220", result: "220 · coffee" },
];

const HOME_APPS = ["messages", "camera", "maps", "music"] as const;

const HABITS = [
  { name: "read", streak: 12, done: true },
  { name: "walk", streak: 8, done: true },
  { name: "meditate", streak: 3, done: false },
] as const;

const PRIVACY = [
  "on-device neural ranker — no query leaves the phone",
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

function Header() {
  return (
    <header class="pt-8 sm:pt-10">
      <Container>
        <div class="flex items-center justify-between text-sm">
          <a href="/" class="font-light tracking-tight">
            {SITE.name}
          </a>
          <nav class="flex items-center gap-6 text-fg-50">
            <a href="#drawer" class="hover:text-fg">drawer</a>
            <a href="#habits" class="hover:text-fg">habits</a>
            <a href="#finance" class="hover:text-fg">finance</a>
            <a href={SITE.repo} class="hover:text-fg">github</a>
          </nav>
        </div>
      </Container>
    </header>
  );
}

function Hero() {
  return (
    <section class="pt-32 pb-24 sm:pt-40 sm:pb-32">
      <Container>
        <div class="text-xs uppercase tracking-[0.2em] text-fg-40">for the win</div>
        <h1 class="mt-6 text-[clamp(4rem,18vw,11rem)] leading-[0.95] font-light tracking-tight">
          ftw<span class="text-fg-40">.</span>
        </h1>
        <p class="mt-10 max-w-xl text-lg font-light text-fg leading-relaxed sm:text-xl">
          {SITE.tagline}
        </p>
        <div class="mt-12 flex flex-wrap items-center gap-3">
          <a
            href={SITE.repo}
            class="inline-flex items-center gap-2 border border-fg px-5 py-2.5 text-sm font-light hover:bg-fg hover:text-bg transition-colors"
          >
            view on github
            <span aria-hidden>↗</span>
          </a>
          <a
            href={`${SITE.repo}#build-it-yourself`}
            class="inline-flex items-center gap-2 px-5 py-2.5 text-sm font-light text-fg-50 hover:text-fg transition-colors"
          >
            build it yourself
          </a>
        </div>
      </Container>
    </section>
  );
}

function Drawer() {
  return (
    <section id="drawer" class="scroll-mt-24">
      <Container>
        <SectionLabel>the drawer</SectionLabel>
        <SectionTitle>One field. Everything you do on your phone.</SectionTitle>
        <SectionLead>
          Type anything. Apps, contacts, math, currency, timezones, system
          commands, money. A neural ranker learns what you pick and bumps it up
          next time. All on-device.
        </SectionLead>

        <div class="border-t border-fg-10">
          {DRAWER_ROWS.map((row) => (
            <div class="grid grid-cols-[1fr_auto] items-baseline gap-6 border-b border-fg-10 py-5">
              <div class="font-mono text-base sm:text-lg">
                <span class="text-fg-40 mr-3">›</span>
                <span class="text-fg">{row.query}</span>
              </div>
              <div class="font-mono text-sm text-fg-50 sm:text-base">
                {row.result || <span class="text-fg-25">↳</span>}
              </div>
            </div>
          ))}
        </div>
      </Container>
    </section>
  );
}

function Home() {
  return (
    <section id="home">
      <Container>
        <SectionLabel>home</SectionLabel>
        <SectionTitle>Zero to eight apps. Plain text. No icons.</SectionTitle>
        <SectionLead>
          Pick the apps that matter. Long-press a slot to set, tap to launch.
          Hide everything else. The home screen is for using, not for looking.
        </SectionLead>

        <div class="border-t border-fg-10 py-12">
          <div class="flex flex-col gap-4 text-3xl font-light tracking-tight sm:text-4xl">
            {HOME_APPS.map((app) => (
              <div>{app}</div>
            ))}
          </div>
        </div>
      </Container>
    </section>
  );
}

function Habits() {
  return (
    <section id="habits">
      <Container>
        <SectionLabel>habits</SectionLabel>
        <SectionTitle>Streaks as text. No streaks as dopamine.</SectionTitle>
        <SectionLead>
          Up to five habits at a time. 21-day cycles, one grace day per cycle.
          Tap a habit to mark today done. No flames, no notifications, no
          guilt.
        </SectionLead>

        <div class="border-t border-fg-10">
          {HABITS.map((habit) => (
            <div class="flex items-baseline justify-between gap-6 border-b border-fg-10 py-5">
              <div class="flex items-baseline gap-4 text-lg sm:text-xl">
                <span
                  class={`inline-block h-1.5 w-1.5 rounded-full ${
                    habit.done ? "bg-fg" : "bg-fg-25"
                  }`}
                  aria-hidden
                />
                <span class="font-light">{habit.name}</span>
              </div>
              <span class="font-mono text-sm text-fg-50">{habit.streak}</span>
            </div>
          ))}
        </div>
      </Container>
    </section>
  );
}

function Finance() {
  return (
    <section id="finance">
      <Container>
        <SectionLabel>finance</SectionLabel>
        <SectionTitle>Every spend is a JSON file you own.</SectionTitle>
        <SectionLead>
          Bank SMS in, line item out. Categorise in one tap. Daily and weekly
          breakdowns live in plain JSON inside your own folder — sync via
          Syncthing, grep on your laptop, or back it up however you want.
        </SectionLead>

        <div class="grid gap-12 sm:grid-cols-[1fr_1fr]">
          <div>
            <div class="text-xs uppercase tracking-[0.2em] text-fg-40 mb-4">
              on disk
            </div>
            <pre class="font-mono text-sm leading-relaxed text-fg-50 whitespace-pre">{FINANCE_TREE}</pre>
          </div>
          <div>
            <div class="text-xs uppercase tracking-[0.2em] text-fg-40 mb-4">
              private
            </div>
            <p class="text-fg-50 leading-relaxed">
              Toggle <span class="text-fg">Privacy mode</span> to blur every
              visible amount and percent. Your numbers, your eyes only.
            </p>
          </div>
        </div>
      </Container>
    </section>
  );
}

function Configuration() {
  return (
    <section id="config">
      <Container>
        <SectionLabel>configuration</SectionLabel>
        <SectionTitle>config.json is the source of truth.</SectionTitle>
        <SectionLead>
          Every setting persists to a single JSON file in your chosen folder.
          Edit it on a laptop, sync it with your file-sync tool of choice, and
          FTW picks up the change on next refresh.
        </SectionLead>

        <pre class="overflow-x-auto border-t border-b border-fg-10 py-8 font-mono text-sm leading-relaxed text-fg-50"><code>{CONFIG_SNIPPET}</code></pre>
      </Container>
    </section>
  );
}

function Privacy() {
  return (
    <section id="privacy">
      <Container>
        <SectionLabel>privacy</SectionLabel>
        <SectionTitle>The default is zero data leaves the device.</SectionTitle>

        <ul class="border-t border-fg-10">
          {PRIVACY.map((line) => (
            <li class="flex items-start gap-6 border-b border-fg-10 py-5">
              <span class="mt-2 inline-block h-1.5 w-1.5 shrink-0 rounded-full bg-fg-50" aria-hidden />
              <span class="text-fg leading-relaxed">{line}</span>
            </li>
          ))}
        </ul>
      </Container>
    </section>
  );
}

function Closing() {
  return (
    <section>
      <Container>
        <div class="max-w-xl">
          <p class="text-2xl font-light leading-snug sm:text-3xl">
            Use your phone.
            <br />
            <span class="text-fg-40">Not the other way round.</span>
          </p>
          <div class="mt-10 flex flex-wrap items-center gap-3">
            <a
              href={SITE.repo}
              class="inline-flex items-center gap-2 border border-fg px-5 py-2.5 text-sm font-light hover:bg-fg hover:text-bg transition-colors"
            >
              view on github
              <span aria-hidden>↗</span>
            </a>
            <a
              href={`${SITE.repo}/releases`}
              class="inline-flex items-center gap-2 px-5 py-2.5 text-sm font-light text-fg-50 hover:text-fg transition-colors"
            >
              releases
            </a>
          </div>
        </div>
      </Container>
    </section>
  );
}

export function Landing() {
  return (
    <Layout>
      <Header />
      <main>
        <Hero />
        <Divider />
        <Drawer />
        <Divider />
        <Home />
        <Divider />
        <Habits />
        <Divider />
        <Finance />
        <Divider />
        <Configuration />
        <Divider />
        <Privacy />
        <Divider />
        <Closing />
      </main>
      <Footer />
    </Layout>
  );
}
