const reduced = window.matchMedia("(prefers-reduced-motion: reduce)").matches;

const $ = (s, r = document) => r.querySelector(s);
const $$ = (s, r = document) => [...r.querySelectorAll(s)];

function escapeHtml(value) {
  return String(value)
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;");
}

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
    caption: "type a thought · chat with your AI",
    query: "how much did I spend on food?",
    results: [
      { title: "Start a chat", hint: "AI · send this message", top: true },
      { title: "New Chat", hint: "AI · start a clean conversation" },
      { title: "History", hint: "AI · past conversations" },
    ],
  },
  {
    caption: "ask ai · any AI you already have",
    query: "ask ai",
    results: [
      { title: "Ask AI", hint: "share files you choose", top: true },
      { title: "AI app", hint: "installed app" },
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
            { title: "AI app", hint: "installed app" },
            { title: "Claude", hint: "installed app" },
          ],
          false,
        );
      } else if (scene.query.startsWith("how much") && q.length >= 4) {
        renderList(
          [
            { title: "Start a chat", top: true, hint: "AI · send this message" },
            { title: "New Chat", hint: "AI · start a clean conversation" },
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


// ── Pricing: IN → ₹299, everywhere else → $10 (never both) ──

function detectIsIndia() {
  const code = (document.documentElement.getAttribute("data-country") || "").toUpperCase();
  if (code === "IN") return true;
  // If the edge set a non-empty country, trust it (not India).
  if (code && code.length === 2 && code !== "XX" && code !== "T1") return false;

  // Local / missing-header fallbacks
  try {
    const tz = Intl.DateTimeFormat().resolvedOptions().timeZone || "";
    if (tz === "Asia/Kolkata" || tz === "Asia/Calcutta") return true;
  } catch {
    /* ignore */
  }
  const langs = [...(navigator.languages || []), navigator.language].filter(Boolean);
  if (langs.some((l) => String(l).toLowerCase() === "hi" || String(l).toLowerCase().endsWith("-in"))) {
    return true;
  }
  return false;
}

function applyPricing() {
  const india = detectIsIndia();
  const amount = india ? "₹299" : "$10";
  const region = india ? "India" : "International";

  $$("[data-price-amount]").forEach((el) => {
    el.textContent = amount;
  });
  $$("[data-price-region]").forEach((el) => {
    el.textContent = region;
  });

  document.documentElement.setAttribute("data-pricing", india ? "in" : "intl");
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
  applyPricing();
  initNav();
  initReveal();
  initClock();
  initPhoneDemo();
  initSmoothAnchors();
});
