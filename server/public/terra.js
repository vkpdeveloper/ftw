const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
const $ = (selector, root = document) => root.querySelector(selector);
const $$ = (selector, root = document) => [...root.querySelectorAll(selector)];

function initNav() {
  const nav = $("[data-terra-nav]");
  if (!nav) return;

  const update = () => nav.classList.toggle("is-scrolled", window.scrollY > 12);
  update();
  window.addEventListener("scroll", update, { passive: true });
}

function initReveal() {
  const items = $$(".terra-reveal");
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
    { threshold: 0.12, rootMargin: "0px 0px -5% 0px" },
  );

  items.forEach((item) => observer.observe(item));
}

function initPhone() {
  const phone = $("[data-terra-phone]");
  if (!phone) return;

  const buttons = $$('[data-terra-mode]', phone);
  const panels = $$('[data-terra-panel]', phone);
  let current = "home";
  let userSelectedMode = false;

  const show = (mode) => {
    current = mode;
    buttons.forEach((button) => {
      const active = button.dataset.terraMode === mode;
      button.classList.toggle("is-active", active);
      button.setAttribute("aria-selected", String(active));
    });
    panels.forEach((panel) => {
      const active = panel.dataset.terraPanel === mode;
      panel.classList.toggle("is-visible", active);
      panel.setAttribute("aria-hidden", String(!active));
    });
  };

  show("home");

  buttons.forEach((button) =>
    button.addEventListener("click", () => {
      userSelectedMode = true;
      show(button.dataset.terraMode);
    }),
  );

  if (!reducedMotion) {
    const modes = ["home", "search", "focus"];
    window.setInterval(() => {
      if (document.visibilityState !== "visible" || userSelectedMode) return;
      show(modes[(modes.indexOf(current) + 1) % modes.length]);
    }, 4600);
  }
}

const COMMANDS = {
  "open maps": { label: "top result", result: "Maps", detail: "launch installed app", icon: "↗" },
  "call mom": { label: "contact", result: "Mom", detail: "call mobile", icon: "☎" },
  "coffee 220": { label: "money log", result: "₹220 · coffee", detail: "save a spend to today", icon: "+" },
  "100 usd inr": { label: "currency", result: "₹8,642.00", detail: "live conversion", icon: "=" },
};

function initCommands() {
  const buttons = $$("[data-terra-command]");
  const query = $("[data-terra-command-query]");
  const answer = $("[data-terra-command-answer]");
  const label = $("[data-terra-command-label]");
  const result = $("[data-terra-command-result]");
  const detail = $("[data-terra-command-detail]");
  if (!buttons.length || !query || !answer || !label || !result || !detail) return;

  buttons.forEach((button) => {
    button.addEventListener("click", () => {
      const command = button.dataset.terraCommand;
      const match = COMMANDS[command];
      if (!match) return;

      buttons.forEach((item) => item.classList.toggle("is-active", item === button));
      query.textContent = command;
      label.textContent = match.label;
      result.innerHTML = `${match.result} <i>${match.icon}</i>`;
      detail.textContent = match.detail;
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
