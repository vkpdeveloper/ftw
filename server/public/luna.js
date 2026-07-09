const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
const $ = (selector, root = document) => root.querySelector(selector);
const $$ = (selector, root = document) => [...root.querySelectorAll(selector)];

function initNav() {
  const nav = $("[data-luna-nav]");
  if (!nav) return;

  const update = () => nav.classList.toggle("is-scrolled", window.scrollY > 16);
  update();
  window.addEventListener("scroll", update, { passive: true });
}

function initReveal() {
  const items = $$(".luna-reveal");
  if (!items.length) return;

  if (reducedMotion || !("IntersectionObserver" in window)) {
    items.forEach((item) => item.classList.add("is-visible"));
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
    { threshold: 0.12, rootMargin: "0px 0px -7% 0px" },
  );

  items.forEach((item) => observer.observe(item));
}

function initPhone() {
  const phone = $("[data-luna-phone]");
  const visual = $("[data-luna-visual]");
  if (!phone || !visual) return;

  const home = $('[data-luna-screen="home"]', phone);
  const search = $('[data-luna-screen="search"]', phone);
  const query = $("[data-luna-query]", phone);
  let showingSearch = false;

  const toggle = () => {
    showingSearch = !showingSearch;
    home.classList.toggle("is-hidden", showingSearch);
    search.classList.toggle("is-visible", showingSearch);
    search.setAttribute("aria-hidden", String(!showingSearch));
  };

  visual.addEventListener("click", toggle);
  visual.addEventListener("keydown", (event) => {
    if (event.key === "Enter" || event.key === " ") {
      event.preventDefault();
      toggle();
    }
  });
  visual.setAttribute("tabindex", "0");
  visual.setAttribute("role", "button");
  visual.setAttribute("aria-label", "Toggle the ftw phone preview");

  if (!reducedMotion) {
    window.setInterval(() => {
      if (document.visibilityState === "visible") toggle();
    }, 4200);
  }

  if (query) query.textContent = "maps";
}

const COMMANDS = {
  "open maps": {
    result: "Maps",
    detail: "launch installed app",
    icon: "↗",
  },
  "coffee 220": {
    result: "₹220 · coffee",
    detail: "save a spend to today",
    icon: "+",
  },
  "deep mode": {
    result: "Deep mode",
    detail: "start a focused session",
    icon: "◷",
  },
  "100 usd inr": {
    result: "₹8,642.00",
    detail: "live currency conversion",
    icon: "=",
  },
};

function initCommands() {
  const buttons = $$("[data-luna-command]");
  const query = $("[data-luna-command-query]");
  const answer = $("[data-luna-command-answer]");
  if (!buttons.length || !query || !answer) return;

  const result = $(".luna-answer__main span", answer);
  const detail = $(".luna-answer__detail", answer);
  const icon = $(".luna-answer__main strong", answer);

  buttons.forEach((button) => {
    button.addEventListener("click", () => {
      const command = button.dataset.lunaCommand;
      const match = COMMANDS[command];
      if (!match) return;

      buttons.forEach((item) => item.classList.toggle("is-active", item === button));
      query.textContent = command;
      result.textContent = match.result;
      detail.textContent = match.detail;
      icon.textContent = match.icon;
      answer.classList.remove("is-refreshing");
      void answer.offsetWidth;
      answer.classList.add("is-refreshing");
    });
  });
}

initNav();
initReveal();
initPhone();
initCommands();
