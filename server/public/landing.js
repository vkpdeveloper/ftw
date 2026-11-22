// CalmOS landing: slow reveals and the phone replicas.
// Demos only run while their phone is on screen, and never under reduced motion.

const $ = (selector, root = document) => root.querySelector(selector);
const $$ = (selector, root = document) => [...root.querySelectorAll(selector)];
const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;

// ── Timing helpers ──

class Stopped extends Error {}

// Resolves after ms, or rejects once the demo that asked is no longer current.
function wait(ms, alive) {
  return new Promise((resolve, reject) => {
    setTimeout(() => (alive() ? resolve() : reject(new Stopped())), ms);
  });
}

// Runs run(alive) each time el comes into view; leaving the view stops it.
function whileVisible(el, run) {
  let current = 0;
  const observer = new IntersectionObserver(
    ([entry]) => {
      current += 1;
      if (!entry.isIntersecting) return;
      const mine = current;
      run(() => mine === current).catch((error) => {
        if (!(error instanceof Stopped)) throw error;
      });
    },
    { threshold: 0.35 },
  );
  observer.observe(el);
  return () => {
    current += 1;
    observer.disconnect();
  };
}

function initReveal() {
  const observer = new IntersectionObserver(
    (entries) => {
      entries.forEach((entry) => {
        if (!entry.isIntersecting) return;
        entry.target.classList.add("is-in");
        observer.unobserve(entry.target);
      });
    },
    { threshold: 0.12 },
  );
  $$("[data-reveal]").forEach((el) => observer.observe(el));
}

// ── Home dock: the view button opens into the four views ──

function initHeroDock() {
  const dock = $("[data-dock]");
  if (!dock) return;
  $("[data-dock-open]", dock).addEventListener("click", () => dock.classList.add("is-open"));
  $("[data-dock-close]", dock).addEventListener("click", () => dock.classList.remove("is-open"));
  const views = $$(".dock-face--views button", dock);
  views.forEach((button) =>
    button.addEventListener("click", () => views.forEach((b) => b.classList.toggle("is-on", b === button))),
  );
}

// ── Search ──

const APPS = [
  "Files", "Calendar", "YouTube", "Camera", "Chrome", "Clock", "Drive", "Gmail", "Messages", "Phone",
  "Contacts", "Photos", "Maps", "Play Store", "Calculator", "Keep Notes", "Spotify", "WhatsApp",
  "YT Music", "Recorder", "Wallet", "Weather",
];

const OTHERS = [
  { name: "Dr. Mehta Clinic", sub: "+912240001111", icon: "i-phone", rank: 4 },
  { name: "Mom", sub: "+919820012345", icon: "i-phone", rank: 4 },
  { name: "Compose", sub: "Gmail", icon: "i-shortcut", rank: 3 },
  { name: "New event", sub: "Calendar", icon: "i-shortcut", rank: 3 },
  { name: "Cast", icon: "i-cog", rank: 2 },
  { name: "About Phone", icon: "i-cog", rank: 2 },
  { name: "Battery", icon: "i-cog", rank: 2 },
  { name: "Display", icon: "i-cog", rank: 2 },
  { name: "Lock screen", sub: "Lock the device", icon: "i-bolt", rank: 1 },
  { name: "Screenshot", sub: "Take a screenshot", icon: "i-bolt", rank: 1 },
  { name: "Toggle torch", sub: "Turn the flashlight on or off", icon: "i-bolt", rank: 1 },
  { name: "Wi-Fi", sub: "Open Wi-Fi panel", icon: "i-bolt", rank: 1 },
  { name: "Bluetooth", sub: "Open Bluetooth panel", icon: "i-bolt", rank: 1 },
  { name: "Volume", sub: "Show volume controls", icon: "i-bolt", rank: 1 },
  { name: "Enable deep mode", sub: "Do Not Disturb on, social apps blocked", icon: "i-bolt", rank: 1 },
];

// A tiny calculator for queries like "12*45" or "(3+4)/2". Returns null for anything else.
function calculate(query) {
  const text = query.replace(/\s+/g, "").replace(/[x×]/g, "*").replace(/÷/g, "/");
  if (!/^[\d.+\-*/()%]+$/.test(text) || !/\d[+\-*/%]+[\d(.]/.test(text)) return null;
  let at = 0;
  const peek = () => text[at];
  function number() {
    if (peek() === "(") {
      at += 1;
      const value = sum();
      if (peek() !== ")") throw new Error("paren");
      at += 1;
      return value;
    }
    if (peek() === "-") {
      at += 1;
      return -number();
    }
    const match = /^\d*\.?\d+/.exec(text.slice(at));
    if (!match) throw new Error("number");
    at += match[0].length;
    return Number(match[0]);
  }
  function product() {
    let value = number();
    while (peek() === "*" || peek() === "/" || peek() === "%") {
      const op = text[at++];
      const right = number();
      value = op === "*" ? value * right : op === "/" ? value / right : value % right;
    }
    return value;
  }
  function sum() {
    let value = product();
    while (peek() === "+" || peek() === "-") {
      const op = text[at++];
      value = op === "+" ? value + product() : value - product();
    }
    return value;
  }
  try {
    const value = sum();
    if (at !== text.length || !Number.isFinite(value)) return null;
    return Number.isInteger(value) ? String(value) : String(Number(value.toPrecision(10)));
  } catch {
    return null;
  }
}

function search(raw) {
  const query = raw.trim().toLowerCase();
  if (!query) return APPS.slice(0, 13).map((name) => ({ name }));
  const sum = calculate(query);
  if (sum !== null) return [{ name: `= ${sum}` }];
  const words = new RegExp(`(^|[\\s.\\-])${query.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}`);
  const scored = [];
  [...APPS.map((name) => ({ name, rank: 0 })), ...OTHERS].forEach((item) => {
    const name = item.name.toLowerCase();
    let tier = -1;
    if (name.startsWith(query)) tier = item.rank === 0 ? 0 : 1;
    else if (words.test(name)) tier = 2;
    else if (name.includes(query)) tier = 3;
    if (tier >= 0) scored.push({ ...item, tier });
  });
  scored.sort((a, b) => a.tier - b.tier || a.rank - b.rank || a.name.localeCompare(b.name));
  return scored.slice(0, 12);
}

function initSearch() {
  const screen = $("[data-search]");
  if (!screen) return;
  const list = $("[data-results]", screen);
  const input = $("[data-query]", screen);
  const view = $("[data-query-view]", screen);
  const shown = $("[data-query-text]", screen);
  const round = $("[data-round]", screen);

  function show(query) {
    shown.textContent = query;
    view.classList.toggle("has-text", query.length > 0);
    const results = search(query);
    round.classList.toggle("is-send", query.trim().length > 0 && results.length === 0);
    list.replaceChildren(
      ...results.map((result) => {
        const row = document.createElement("li");
        const name = document.createElement("span");
        name.className = "r-name";
        if (result.icon) {
          name.insertAdjacentHTML("beforeend", `<svg aria-hidden="true"><use href="#${result.icon}"/></svg>`);
        }
        name.append(result.name);
        row.append(name);
        if (result.sub) {
          const sub = document.createElement("span");
          sub.className = "r-sub";
          sub.textContent = result.sub;
          row.append(sub);
        }
        return row;
      }),
    );
  }

  let stopDemo = () => {};
  const takeOver = () => {
    stopDemo();
    stopDemo = () => {};
  };
  input.addEventListener("focus", () => {
    takeOver();
    input.value = shown.textContent;
  });
  input.addEventListener("input", () => show(input.value));
  input.addEventListener("keydown", (event) => {
    if (event.key !== "Escape") return;
    input.value = "";
    show("");
  });
  round.addEventListener("click", () => {
    takeOver();
    input.value = "";
    show("");
  });

  if (reducedMotion) {
    show("c");
    return;
  }
  show("");
  stopDemo = whileVisible(screen, async (alive) => {
    show("");
    await wait(1200, alive);
    while (true) {
      for (const query of ["c", "ph", "12*45", "deep"]) {
        for (let i = 1; i <= query.length; i += 1) {
          show(query.slice(0, i));
          await wait(190, alive);
        }
        await wait(2800, alive);
        show("");
        await wait(1300, alive);
      }
    }
  });
}

// ── Assistant ──

function initAssistant() {
  const screen = $("[data-assistant]");
  if (!screen) return;
  const text = $("[data-bar-text]", screen);
  const spark = $("[data-spark]", screen);
  const question = "How much did I spend this month?";
  $(".answer-heard", screen).textContent = question;
  $("[data-answer-text]", screen).textContent = "You've spent ₹18,420 this month, about ₹9,500 under your target.";

  const PLACEHOLDER = "Type a question";
  let turn = 0;
  function words(value) {
    text.textContent = value || PLACEHOLDER;
    text.classList.toggle("has-text", Boolean(value));
  }
  const states = ["is-open", "is-typing", "is-send", "is-thinking", "is-answer"];
  const set = (...on) => states.forEach((state) => screen.classList.toggle(state, on.includes(state)));

  if (reducedMotion) {
    set("is-open", "is-answer");
    return;
  }
  whileVisible(screen, async (alive) => {
    set();
    words("");
    while (true) {
      await wait(1400, alive);
      set("is-open");
      await wait(900, alive);
      set("is-open", "is-typing");
      await wait(700, alive);
      for (let i = 1; i <= question.length; i += 1) {
        words(question.slice(0, i));
        set("is-open", "is-typing", "is-send");
        await wait(70, alive);
      }
      await wait(700, alive);
      set("is-open", "is-thinking");
      for (let i = 0; i < 4; i += 1) {
        turn += 90;
        spark.style.transform = `rotate(${turn}deg)`;
        await wait(700, alive);
      }
      words("");
      set("is-open", "is-answer");
      await wait(7000, alive);
      set("is-open");
      await wait(800, alive);
      set();
      await wait(2400, alive);
    }
  });
}

// ── Tasks and habits ──

function initToday() {
  const screen = $("[data-today]");
  if (!screen) return;
  const now = new Date();
  $("[data-date]", screen).textContent =
    `${now.toLocaleDateString("en-GB", { weekday: "long" })}, ${now.getDate()} ${now.toLocaleDateString("en-GB", { month: "short" })}`;

  const tasks = $$(".task", screen);
  // The first open task is the one to do now; it gets the highlight.
  const mark = () => {
    const next = tasks.find((task) => task.getAttribute("aria-pressed") !== "true");
    tasks.forEach((task) => task.classList.toggle("is-now", task === next));
  };
  const toggle = (button) =>
    button.setAttribute("aria-pressed", String(button.getAttribute("aria-pressed") !== "true"));
  tasks.forEach((task) =>
    task.addEventListener("click", () => {
      toggle(task);
      mark();
    }),
  );
  $$(".habit", screen).forEach((habit) => habit.addEventListener("click", () => toggle(habit)));
  mark();
}

// ── Spends ──

const CATEGORIES = [
  "Food", "Shopping", "Travel", "Bills", "Health", "Home", "Subscriptions", "Cash", "Investment", "Savings",
  "Self", "Other",
];

function initSpends() {
  const screen = $("[data-spends]");
  if (!screen) return;
  const card = $("[data-spend]", screen);
  const scrim = $("[data-scrim]", screen);
  const toast = $("[data-toast]", screen);
  const chips = $("[data-chips]", screen);

  let timers = [];
  const later = (ms, fn) => timers.push(setTimeout(fn, ms));
  const clear = () => {
    timers.forEach(clearTimeout);
    timers = [];
  };

  function pick(chosen) {
    $$(".chip", chips).forEach((chip) => chip.classList.toggle("is-on", chip.textContent === chosen));
  }
  function showCard() {
    clear();
    pick("Food");
    toast.classList.remove("is-in");
    card.classList.remove("is-gone");
    scrim.classList.remove("is-gone");
  }

  CATEGORIES.forEach((name) => {
    const chip = document.createElement("button");
    chip.type = "button";
    chip.className = "chip";
    chip.textContent = name;
    chip.addEventListener("click", () => {
      clear();
      pick(name);
      $("[data-toast-cat]", toast).textContent = name;
      later(140, () => {
        card.classList.add("is-gone");
        scrim.classList.add("is-gone");
        toast.classList.add("is-in");
      });
      later(4400, () => toast.classList.remove("is-in"));
      // Bring the card back so it can be tried again.
      later(6200, showCard);
    });
    chips.append(chip);
  });
  $("[data-undo]", toast).addEventListener("click", showCard);
  pick("Food");
}

// ── Deep mode: hold the timer to end ──

function initDeep() {
  const screen = $("[data-deep]");
  if (!screen) return;
  const timer = $("[data-timer]", screen);
  const card = $("[data-end]", screen);
  const scrim = $("[data-deep-scrim]", screen);
  const open = (show) => {
    card.classList.toggle("is-gone", !show);
    scrim.classList.toggle("is-gone", !show);
  };
  open(false);

  let hold = 0;
  const cancel = () => clearTimeout(hold);
  timer.addEventListener("pointerdown", () => {
    cancel();
    hold = setTimeout(() => open(true), 550);
  });
  ["pointerup", "pointerleave", "pointercancel"].forEach((type) => timer.addEventListener(type, cancel));
  timer.addEventListener("contextmenu", (event) => event.preventDefault());
  // Keyboard users get the card straight away.
  timer.addEventListener("click", (event) => {
    if (event.detail === 0) open(true);
  });
  $("[data-keep]", card).addEventListener("click", () => open(false));
}

document.addEventListener("DOMContentLoaded", () => {
  initReveal();
  initHeroDock();
  initSearch();
  initAssistant();
  initToday();
  initSpends();
  initDeep();
});
