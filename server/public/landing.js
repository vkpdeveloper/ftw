const reduced = window.matchMedia("(prefers-reduced-motion: reduce)").matches;

const $ = (s, r = document) => r.querySelector(s);
const $$ = (s, r = document) => [...r.querySelectorAll(s)];

// ── Search demo script (mirrors OnboardingDemoSearch) ──

const SEARCH_SCRIPT = [
  { query: "128*7", title: "= 896", caption: null },
  { query: "50 usd", title: "= 4,187 INR", caption: null },
  { query: "torch", title: "Torch", caption: "System command" },
  { query: "time in tokyo", title: "9:41 PM", caption: "Tokyo · tomorrow" },
  { query: "coffee 220", title: "₹220 logged", caption: "coffee · money log" },
];

const DEMO_RESULTS = [
  {
    match: (q) => /^[\d\s*+\-/.%()]+$/.test(q.trim()) && /\d/.test(q),
    rows: (q) => {
      try {
        // Safe-ish eval for demo only — digits and operators
        const expr = q.replace(/[^0-9+\-*/().%\s]/g, "");
        // eslint-disable-next-line no-new-func
        const val = Function(`"use strict"; return (${expr.replace(/%/g, "/100")})`)();
        if (typeof val === "number" && Number.isFinite(val)) {
          return [{ q, r: String(Math.round(val * 1000) / 1000), h: "calculator" }];
        }
      } catch {
        /* ignore */
      }
      return [{ q: "12*40", r: "480", h: "calculator" }];
    },
  },
  {
    match: (q) => /usd|inr|eur|gbp|jpy|fx|convert/i.test(q),
    rows: () => [{ q: "100 usd inr", r: "8,320", h: "live fx" }],
  },
  {
    match: (q) => /tokyo|bengaluru|timezone|time in|to\s/i.test(q),
    rows: () => [{ q: "time in tokyo", r: "9:41 PM", h: "timezones" }],
  },
  {
    match: (q) => /mom|dad|call|contact/i.test(q),
    rows: () => [{ q: "mom", r: "call", h: "contacts" }],
  },
  {
    match: (q) => /torch/i.test(q),
    rows: () => [{ q: "torch", r: "toggle", h: "system" }],
  },
  {
    match: (q) => /deep\s*mode/i.test(q),
    rows: () => [{ q: "deep mode", r: "start", h: "focus" }],
  },
  {
    match: (q) => /^wa\s/i.test(q),
    rows: (q) => [{ q, r: "open chat", h: "whatsapp" }],
  },
  {
    match: (q) => /weight|wt\s/i.test(q),
    rows: (q) => [{ q, r: "saved", h: "body log" }],
  },
  {
    match: (q) => /mood|water|journal|^j\s|did\s/i.test(q),
    rows: (q) => [{ q, r: "saved", h: "quick log" }],
  },
  {
    match: (q) => /ask\s*ai/i.test(q),
    rows: () => [{ q: "ask ai", r: "share files", h: "ai apps" }],
  },
  {
    match: (q) => /clipboard/i.test(q),
    rows: () => [{ q: "clipboard", r: "open", h: "history" }],
  },
  {
    match: (q) => /subscription/i.test(q),
    rows: () => [{ q: "subscriptions", r: "browse", h: "finance" }],
  },
  {
    match: (q) => /^\w+\s+\d+(\.\d+)?$/.test(q.trim()),
    rows: (q) => [{ q, r: "logged", h: "money log" }],
  },
];

const FINANCE_SCRIPT = [
  {
    sms: "AXISBK: INR 340.00 spent at SWIGGY on card x4291",
    logged: "₹340 · Swiggy → food ✓",
  },
  {
    sms: "AXISBK: INR 180.00 spent at BLUE TOKAI on card x4291",
    logged: "₹180 · Blue Tokai → coffee ✓",
  },
  {
    sms: "AXISBK: INR 96.00 spent at METRO on card x4291",
    logged: "₹96 · Metro → transit ✓",
  },
];

// ── Nav ──

function initNav() {
  const wrap = $("[data-nav-inner]");
  if (!wrap) return;
  const onScroll = () => {
    if (window.scrollY > 16) wrap.setAttribute("data-scrolled", "");
    else wrap.removeAttribute("data-scrolled");
  };
  onScroll();
  window.addEventListener("scroll", onScroll, { passive: true });
}

// ── Reveal on scroll ──

function initReveal() {
  const items = $$("[data-reveal]");
  if (!items.length) return;

  if (reduced || !("IntersectionObserver" in window)) {
    items.forEach((el) => el.classList.add("is-visible"));
    return;
  }

  const observer = new IntersectionObserver(
    (entries) => {
      entries.forEach((entry) => {
        if (!entry.isIntersecting) return;
        entry.target.classList.add("is-visible");
        observer.unobserve(entry.target);
      });
    },
    { threshold: 0.1, rootMargin: "0px 0px -6% 0px" },
  );

  items.forEach((el) => observer.observe(el));
}

// ── Clock / date on phone (matches app: "EEE, d MMM, battery%") ──

function initClock() {
  const clock = $("[data-clock]");
  const date = $("[data-date]");

  if (clock) {
    const update = () => {
      const d = new Date();
      const h = d.getHours();
      const m = d.getMinutes().toString().padStart(2, "0");
      // 24h like the store screenshots (19:05), still readable
      clock.textContent = `${h.toString().padStart(2, "0")}:${m}`;
    };
    update();
    setInterval(update, 30000);
  }

  if (date) {
    const now = new Date();
    const day = now.toLocaleDateString("en-US", { weekday: "short" });
    const rest = now.toLocaleDateString("en-US", { day: "numeric", month: "short" });
    date.textContent = `${day}, ${rest}, 87%`;
  }
}

// ── Hero phone: home → swipe up → drawer search loop ──

const ALL_APPS = [
  "WA Business",
  "X",
  "Chrome",
  "Google",
  "GPay",
  "Netflix",
  "YouTube",
  "Maps",
  "Spotify",
  "Camera",
  "Notes",
  "Calculator",
  "Phone",
  "Messages",
  "Settings",
];

const PHONE_SCENES = [
  {
    caption: "swipe up · open an app",
    query: "maps",
    results: [
      { title: "Maps", top: true },
      { title: "Messages" },
      { title: "Camera" },
    ],
  },
  {
    caption: "type · call a contact",
    query: "mom",
    results: [
      { title: "Mom", hint: "tap to call", top: true },
      { title: "Mom work", hint: "contact" },
      { title: "Messages" },
    ],
  },
  {
    caption: "type · it calculates",
    query: "12*40",
    results: [
      { title: "480", hint: "calculator", top: true },
    ],
  },
  {
    caption: "ask ai · any AI you already have",
    query: "ask ai",
    results: [
      { title: "Ask AI", hint: "share files you choose", top: true },
      { title: "ChatGPT", hint: "installed app" },
      { title: "Claude", hint: "installed app" },
      { title: "Gemini", hint: "installed app" },
      { title: "Perplexity", hint: "or whatever you use" },
    ],
  },
];

function initPhoneDemo() {
  const root = $("[data-phone-demo]");
  if (!root) return;

  const home = $("[data-phone-home]", root);
  const drawer = $("[data-phone-drawer]", root);
  const settings = $("[data-phone-settings]", root);
  const notif = $("[data-phone-notif]", root);
  const moneylog = $("[data-phone-moneylog]", root);
  const chips = $$("[data-money-chips] [data-chip]", root);
  const saveBtn = $(".ftw-moneylog__save", root);
  const list = $("[data-drawer-list]", root);
  const queryEl = $("[data-drawer-query]", root);
  const finger = $("[data-phone-finger]", root);
  const press = $("[data-phone-press]", root);
  const caption = $("[data-phone-caption]", root);
  const glanceSpend = $("[data-glance-spend]", root);
  const homeApps = $("[data-home-apps]", root);
  const homeHabitChips = $("[data-home-habit-chips]", root);
  const homeHabitRows = $("[data-home-habit-rows]", root);
  const homeDeep = $("[data-home-deep]", root);
  const deepTime = $("[data-deep-time]", root);

  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

  function setCaption(text) {
    if (caption) caption.textContent = text;
  }

  function setHomeMode(mode) {
    // mode: "apps" | "habits" | "deep"
    home.classList.remove("is-deep");
    if (homeApps) homeApps.hidden = mode !== "apps";
    if (homeHabitRows) homeHabitRows.hidden = mode !== "habits";
    if (homeDeep) homeDeep.hidden = mode !== "deep";
    if (homeHabitChips) homeHabitChips.hidden = mode === "deep";
    if (mode === "deep") home.classList.add("is-deep");
  }

  function setPrivacy(on) {
    home.classList.toggle("is-privacy", on);
  }

  function hideAllOverlays() {
    drawer.classList.remove("is-open");
    drawer.setAttribute("aria-hidden", "true");
    settings.classList.remove("is-open");
    settings.setAttribute("aria-hidden", "true");
    notif.classList.remove("is-in");
    notif.setAttribute("aria-hidden", "true");
    moneylog.classList.remove("is-open");
    moneylog.setAttribute("aria-hidden", "true");
    home.classList.remove("is-exit");
    queryEl.textContent = "";
    list.innerHTML = "";
    chips.forEach((c) => c.classList.remove("is-selected"));
    setPrivacy(false);
    setHomeMode("apps");
  }

  function renderList(rows, animate) {
    list.innerHTML = rows
      .map(
        (row, i) =>
          `<li class="${row.top ? "is-top" : "is-muted"}" style="transition-delay:${animate ? i * 50 : 0}ms">
            ${escapeHtml(row.title)}
            ${row.hint ? `<span class="hint">${escapeHtml(row.hint)}</span>` : ""}
          </li>`,
      )
      .join("");

    if (animate) {
      void list.offsetWidth;
      $$("li", list).forEach((li) => li.classList.add("is-in"));
    } else {
      $$("li", list).forEach((li) => li.classList.add("is-in"));
    }
  }

  function showHomeApps() {
    renderList(
      ALL_APPS.slice(0, 8).map((title, i) => ({ title, top: i === 0 })),
      false,
    );
  }

  async function swipeOpen() {
    setCaption("swipe up · search");
    if (finger && !reduced) {
      finger.classList.remove("is-swiping", "is-active");
      void finger.offsetWidth;
      finger.classList.add("is-active", "is-swiping");
      await sleep(280);
    }
    home.classList.add("is-exit");
    drawer.classList.add("is-open");
    drawer.setAttribute("aria-hidden", "false");
    await sleep(reduced ? 0 : 520);
    if (finger) finger.classList.remove("is-swiping", "is-active");
  }

  async function swipeClose() {
    drawer.classList.remove("is-open");
    drawer.setAttribute("aria-hidden", "true");
    home.classList.remove("is-exit");
    queryEl.textContent = "";
    list.innerHTML = "";
    await sleep(reduced ? 0 : 480);
    setCaption("home");
  }

  async function typeAndShow(scene) {
    setCaption(scene.caption);
    queryEl.textContent = "";
    const pool = ALL_APPS.map((title) => ({ title }));

    for (let i = 0; i < scene.query.length; i++) {
      queryEl.textContent = scene.query.slice(0, i + 1);
      const q = scene.query.slice(0, i + 1).toLowerCase();

      // Special progressive hints for non-app queries
      if (scene.query === "mom" && q.length >= 2) {
        renderList(
          [
            { title: "Mom", top: true, hint: "tap to call" },
            { title: "Mom work", hint: "contact" },
          ],
          false,
        );
      } else if (scene.query === "ask ai" && q.length >= 2) {
        renderList(
          [
            { title: "Ask AI", top: true, hint: "share files you choose" },
            { title: "ChatGPT", hint: "installed app" },
            { title: "Claude", hint: "installed app" },
          ],
          false,
        );
      } else {
        const filtered = pool.filter((a) => a.title.toLowerCase().includes(q)).slice(0, 6);
        if (filtered.length) {
          renderList(
            filtered.map((a, idx) => ({ title: a.title, top: idx === 0 })),
            false,
          );
        }
      }
      await sleep(reduced ? 0 : 55 + Math.random() * 40);
    }

    await sleep(reduced ? 0 : 280);
    renderList(scene.results, !reduced);
    // Ask AI beat holds longer so people read the AI apps
    const hold = scene.query === "ask ai" ? 2800 : scene.query === "mom" ? 2200 : 1700;
    await sleep(reduced ? 1000 : hold);
  }

  async function showHabitDots() {
    setHomeMode("habits");
    setCaption("habits · streaks as plain dots");
    await sleep(reduced ? 1200 : 2800);
    setHomeMode("apps");
    setCaption("home");
    await sleep(reduced ? 200 : 500);
  }

  async function showDeepMode() {
    setCaption("deep mode · block social, stay focused");
    setHomeMode("deep");
    // tick timer a bit
    if (deepTime && !reduced) {
      let secs = 1 * 3600 + 24 * 60 + 8;
      for (let i = 0; i < 5; i++) {
        secs += 1;
        const h = String(Math.floor(secs / 3600)).padStart(2, "0");
        const m = String(Math.floor((secs % 3600) / 60)).padStart(2, "0");
        const s = String(secs % 60).padStart(2, "0");
        deepTime.textContent = `${h}:${m}:${s}`;
        await sleep(400);
      }
    } else {
      await sleep(reduced ? 1200 : 2200);
    }
    setHomeMode("apps");
    setCaption("home");
    await sleep(reduced ? 200 : 500);
  }

  async function showPrivacy() {
    setCaption("privacy blur · hide money on screen");
    setPrivacy(true);
    await sleep(reduced ? 1000 : 2200);
    setCaption("your amounts stay private");
    await sleep(reduced ? 600 : 1200);
    setPrivacy(false);
    setCaption("home");
    await sleep(reduced ? 200 : 500);
  }

  async function showSettings() {
    setCaption("long-press · settings");
    if (press && !reduced) {
      press.classList.remove("is-pressing");
      void press.offsetWidth;
      press.classList.add("is-pressing");
      await sleep(650);
      press.classList.remove("is-pressing");
    } else {
      await sleep(200);
    }
    home.classList.add("is-exit");
    settings.classList.add("is-open");
    settings.setAttribute("aria-hidden", "false");
    setCaption("settings · long-press home");
    await sleep(reduced ? 1400 : 2800);
    settings.classList.remove("is-open");
    settings.setAttribute("aria-hidden", "true");
    home.classList.remove("is-exit");
    await sleep(reduced ? 0 : 450);
    setCaption("home");
  }

  async function showMoneyFlow() {
    setCaption("bank SMS · money detected");
    notif.classList.add("is-in");
    notif.setAttribute("aria-hidden", "false");
    await sleep(reduced ? 900 : 1700);

    setCaption("log spend · one tap to file");
    notif.classList.remove("is-in");
    notif.setAttribute("aria-hidden", "true");
    moneylog.classList.add("is-open");
    moneylog.setAttribute("aria-hidden", "false");

    chips.forEach((c) => c.classList.remove("is-selected"));
    await sleep(reduced ? 200 : 650);
    const food = chips.find((c) => c.getAttribute("data-chip") === "food") || chips[0];
    if (food) food.classList.add("is-selected");
    await sleep(reduced ? 400 : 850);

    if (saveBtn) {
      saveBtn.classList.remove("is-pulse");
      void saveBtn.offsetWidth;
      saveBtn.classList.add("is-pulse");
    }
    await sleep(reduced ? 300 : 500);

    moneylog.classList.remove("is-open");
    moneylog.setAttribute("aria-hidden", "true");
    if (saveBtn) saveBtn.classList.remove("is-pulse");
    chips.forEach((c) => c.classList.remove("is-selected"));

    if (glanceSpend) glanceSpend.textContent = "₹2,225";
    setCaption("logged · ₹340 · Swiggy → food");
    await sleep(reduced ? 800 : 1400);
    if (glanceSpend) glanceSpend.textContent = "₹1,885";
    setCaption("home");
  }

  async function runLoop() {
    setHomeMode("apps");
    await sleep(reduced ? 400 : 1400);

    while (true) {
      // Habit dots on home
      await showHabitDots();

      // Search: app, contact, calc, ask ai
      for (let i = 0; i < PHONE_SCENES.length; i++) {
        await swipeOpen();
        showHomeApps();
        await sleep(reduced ? 80 : 280);
        await typeAndShow(PHONE_SCENES[i]);
        await swipeClose();
        await sleep(reduced ? 250 : 700);
      }

      // Deep mode
      await showDeepMode();
      await sleep(reduced ? 250 : 700);

      // Privacy blur
      await showPrivacy();
      await sleep(reduced ? 250 : 700);

      // Settings
      await showSettings();
      await sleep(reduced ? 250 : 700);

      // Money log
      await showMoneyFlow();
      await sleep(reduced ? 400 : 1100);
    }
  }

  if (reduced) {
    hideAllOverlays();
    setHomeMode("habits");
    setCaption("habits · streaks as plain dots");
    return;
  }

  if ("IntersectionObserver" in window) {
    const io = new IntersectionObserver(
      (entries) => {
        if (entries[0]?.isIntersecting) {
          runLoop();
          io.disconnect();
        }
      },
      { threshold: 0.35 },
    );
    io.observe(root);
  } else {
    runLoop();
  }
}

// ── Onboarding-style search typing demo ──

function renderSearchResult(container, step) {
  if (!step) {
    container.innerHTML = `<p class="text-2xl font-light tracking-tight text-fg-25">Search anything…</p>`;
    return;
  }
  const caption = step.caption
    ? `<p class="mt-1 text-sm text-fg-50">${step.caption}</p>`
    : "";
  container.innerHTML = `
    <div class="result-pop">
      <p class="text-2xl font-light tracking-tight">${step.title}</p>
      ${caption}
    </div>`;
}

function initSearchDemo() {
  const root = $("[data-search-demo]");
  if (!root) return;

  const typedEl = $("[data-search-typed]", root);
  const resultEl = $("[data-search-result]", root);
  const labelEl = $("[data-search-label]", root);
  const chips = $$("[data-chip]", root);

  let autoTimer = null;
  let userLocked = false;
  let si = 0;

  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

  async function typeQuery(step) {
    typedEl.textContent = "";
    renderSearchResult(resultEl, null);
    for (let i = 0; i < step.query.length; i++) {
      if (userLocked) return;
      typedEl.textContent = step.query.slice(0, i + 1);
      await sleep(55 + Math.random() * 40);
    }
    if (userLocked) return;
    await sleep(320);
    if (userLocked) return;
    renderSearchResult(resultEl, step);
  }

  async function runAuto() {
    while (!userLocked) {
      const step = SEARCH_SCRIPT[si];
      if (labelEl) labelEl.textContent = "live demo";
      await typeQuery(step);
      if (userLocked) return;
      await sleep(1600);
      if (userLocked) return;
      root.classList.add("is-dim");
      // fade via result container
      resultEl.style.opacity = "0";
      typedEl.style.opacity = "0";
      await sleep(200);
      resultEl.style.opacity = "";
      typedEl.style.opacity = "";
      si = (si + 1) % SEARCH_SCRIPT.length;
    }
  }

  function showStepInstant(step) {
    typedEl.textContent = step.query;
    renderSearchResult(resultEl, step);
  }

  function findStep(query) {
    return SEARCH_SCRIPT.find((s) => s.query === query) || {
      query,
      title: query,
      caption: "result",
    };
  }

  chips.forEach((chip) => {
    chip.addEventListener("click", async () => {
      userLocked = true;
      if (autoTimer) clearTimeout(autoTimer);
      if (labelEl) labelEl.textContent = "you";
      const q = chip.getAttribute("data-chip");
      const step = findStep(q);
      typedEl.style.opacity = "";
      resultEl.style.opacity = "";
      typedEl.textContent = "";
      renderSearchResult(resultEl, null);

      if (reduced) {
        showStepInstant(step);
      } else {
        for (let i = 0; i < step.query.length; i++) {
          typedEl.textContent = step.query.slice(0, i + 1);
          await sleep(40);
        }
        await sleep(200);
        renderSearchResult(resultEl, step);
      }

      // Resume auto after idle
      autoTimer = setTimeout(() => {
        userLocked = false;
        si = (SEARCH_SCRIPT.findIndex((s) => s.query === q) + 1) % SEARCH_SCRIPT.length;
        runAuto();
      }, 5000);
    });
  });

  if (reduced) {
    showStepInstant(SEARCH_SCRIPT[0]);
    return;
  }

  // Start when in view
  const start = () => {
    runAuto();
  };

  if ("IntersectionObserver" in window) {
    const io = new IntersectionObserver(
      (entries) => {
        if (entries[0]?.isIntersecting) {
          start();
          io.disconnect();
        }
      },
      { threshold: 0.25 },
    );
    io.observe(root);
  } else {
    start();
  }
}

// ── Finance SMS demo (mirrors OnboardingDemoFinance) ──

function initFinanceDemo() {
  const root = $("[data-finance-demo]");
  if (!root) return;

  const smsEl = $("[data-finance-sms]", root);
  const logEl = $("[data-finance-log]", root);
  const labelEl = $("[data-finance-label]", root);
  const chips = $$("[data-finance-chip]", root);

  let index = 0;
  let userLocked = false;
  let autoTimer = null;

  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

  function apply(i, animate) {
    const spend = FINANCE_SCRIPT[i];
    index = i;
    if (!animate || reduced) {
      smsEl.textContent = spend.sms;
      logEl.textContent = spend.logged;
      smsEl.classList.remove("is-dim");
      logEl.classList.remove("is-dim");
      smsEl.classList.remove("sms-slide");
      logEl.classList.remove("result-pop");
      return;
    }
    smsEl.classList.add("is-dim");
    logEl.classList.add("is-dim");
    setTimeout(() => {
      smsEl.textContent = spend.sms;
      logEl.textContent = spend.logged;
      smsEl.classList.remove("is-dim");
      smsEl.classList.remove("sms-slide");
      void smsEl.offsetWidth;
      smsEl.classList.add("sms-slide");
      setTimeout(() => {
        logEl.classList.remove("is-dim");
        logEl.classList.remove("result-pop");
        void logEl.offsetWidth;
        logEl.classList.add("result-pop");
      }, 450);
    }, 180);
  }

  async function runAuto() {
    while (!userLocked) {
      if (labelEl) labelEl.textContent = "demo";
      apply(index, true);
      await sleep(2800);
      if (userLocked) return;
      index = (index + 1) % FINANCE_SCRIPT.length;
    }
  }

  chips.forEach((chip) => {
    chip.addEventListener("click", () => {
      userLocked = true;
      if (autoTimer) clearTimeout(autoTimer);
      if (labelEl) labelEl.textContent = "you";
      const i = Number(chip.getAttribute("data-finance-chip")) || 0;
      apply(i, true);
      autoTimer = setTimeout(() => {
        userLocked = false;
        index = (i + 1) % FINANCE_SCRIPT.length;
        runAuto();
      }, 5000);
    });
  });

  if (reduced) {
    apply(0, false);
    return;
  }

  if ("IntersectionObserver" in window) {
    const io = new IntersectionObserver(
      (entries) => {
        if (entries[0]?.isIntersecting) {
          runAuto();
          io.disconnect();
        }
      },
      { threshold: 0.25 },
    );
    io.observe(root);
  } else {
    runAuto();
  }
}

// ── Interactive command bar ──

function resolveResults(raw) {
  const q = raw.trim();
  if (!q) {
    return [
      { q: "12*40", r: "480", h: "calculator" },
      { q: "100 usd inr", r: "8,320", h: "live fx" },
      { q: "coffee 220", r: "logged", h: "money log" },
      { q: "deep mode", r: "start", h: "focus" },
    ];
  }

  for (const item of DEMO_RESULTS) {
    if (item.match(q)) return item.rows(q);
  }
  return [{ q, r: "search web", h: "fallback" }];
}

function renderTerminalRows(list, rows) {
  list.innerHTML = rows
    .map(
      (row, i) => `
      <li class="grid grid-cols-[1fr_auto] items-baseline gap-4 px-5 py-3.5 sm:grid-cols-[1fr_auto_auto] ${
        i === 0 ? "bg-fg-04" : ""
      }">
        <div class="min-w-0 font-mono text-sm">
          <span class="mr-2 text-fg-40">&gt;</span>
          <span class="break-words text-fg">${escapeHtml(row.q)}</span>
        </div>
        <span class="font-mono text-sm text-fg-50">${escapeHtml(row.r)}</span>
        <span class="hidden w-20 text-right font-mono text-xs text-fg-25 sm:inline">${escapeHtml(row.h)}</span>
      </li>`,
    )
    .join("");
}

function escapeHtml(value) {
  return String(value)
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;");
}

function initTerminal() {
  const input = $("#demo-input");
  const list = $("#demo-results");
  if (!input || !list) return;

  const render = () => renderTerminalRows(list, resolveResults(input.value));
  render();
  input.addEventListener("input", render);

  const label = input.closest("label");
  if (label) label.addEventListener("click", () => input.focus());
}

// ── Smooth anchors ──

function initSmoothAnchors() {
  $$('a[href^="#"]').forEach((link) => {
    link.addEventListener("click", (event) => {
      const id = link.getAttribute("href");
      if (!id || id === "#") return;
      const target = document.querySelector(id);
      if (!target) return;
      event.preventDefault();
      const top = target.getBoundingClientRect().top + window.scrollY - 72;
      window.scrollTo({ top, behavior: reduced ? "auto" : "smooth" });
    });
  });
}

document.addEventListener("DOMContentLoaded", () => {
  initNav();
  initReveal();
  initClock();
  initPhoneDemo();
  initSearchDemo();
  initFinanceDemo();
  initTerminal();
  initSmoothAnchors();
});
