const reduceMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;

const pad = (value) => String(value).padStart(2, "0");

const updateClock = () => {
  const now = new Date();
  const value = `${pad(now.getHours())}:${pad(now.getMinutes())}`;
  document.querySelectorAll("[data-sol-time]").forEach((node) => {
    node.textContent = value;
  });
};

updateClock();
window.setInterval(updateClock, 30_000);

const nav = document.querySelector("[data-sol-nav]");
const menuButton = document.querySelector("[data-sol-menu-button]");
const menu = document.querySelector("[data-sol-menu]");

const closeMenu = () => {
  menuButton?.setAttribute("aria-expanded", "false");
  menuButton?.setAttribute("aria-label", "Open navigation");
  menu?.classList.remove("is-open");
};

menuButton?.addEventListener("click", () => {
  const open = menuButton.getAttribute("aria-expanded") === "true";
  menuButton.setAttribute("aria-expanded", String(!open));
  menuButton.setAttribute("aria-label", open ? "Open navigation" : "Close navigation");
  menu?.classList.toggle("is-open", !open);
});

menu?.querySelectorAll("a").forEach((link) => link.addEventListener("click", closeMenu));

window.addEventListener(
  "scroll",
  () => nav?.classList.toggle("is-scrolled", window.scrollY > 24),
  { passive: true },
);

const revealItems = document.querySelectorAll(".reveal");

if (reduceMotion || !("IntersectionObserver" in window)) {
  revealItems.forEach((item) => item.classList.add("is-visible"));
} else {
  const observer = new IntersectionObserver(
    (entries) => {
      entries.forEach((entry) => {
        if (!entry.isIntersecting) return;
        entry.target.classList.add("is-visible");
        observer.unobserve(entry.target);
      });
    },
    { threshold: 0.14, rootMargin: "0px 0px -7%" },
  );
  revealItems.forEach((item) => observer.observe(item));
}

const home = document.querySelector("[data-sol-home]");
const command = document.querySelector("[data-sol-command]");
const demoToggle = document.querySelector("[data-sol-demo-toggle]");
const demoLabel = document.querySelector("[data-sol-demo-label]");

const setPhoneCommandOpen = (open) => {
  home?.classList.toggle("is-hidden", open);
  command?.classList.toggle("is-visible", open);
  demoToggle?.classList.toggle("is-active", open);
  if (demoLabel) demoLabel.textContent = open ? "return home" : "open command bar";
};

demoToggle?.addEventListener("click", () => {
  setPhoneCommandOpen(!command?.classList.contains("is-visible"));
});

const examples = {
  calculate: { query: "12 × 40", marker: "=", result: "480", meta: "tap to copy" },
  convert: { query: "100 usd inr", marker: "₹", result: "₹8,603.45", meta: "live exchange rate" },
  contact: { query: "call ma", marker: "↗", result: "Maa", meta: "mobile · call" },
  focus: { query: "deep 45", marker: "◷", result: "Start deep mode · 45 min", meta: "blocks chosen social apps" },
  spend: { query: "coffee 220", marker: "+", result: "Log ₹220 at coffee", meta: "finance · today" },
};

const labQuery = document.querySelector("[data-sol-lab-query]");
const labMarker = document.querySelector("[data-sol-lab-marker]");
const labResult = document.querySelector("[data-sol-lab-result]");
const labMeta = document.querySelector("[data-sol-lab-meta]");

document.querySelectorAll("[data-sol-example]").forEach((button) => {
  button.addEventListener("click", () => {
    const example = examples[button.dataset.solExample];
    if (!example) return;

    document.querySelectorAll("[data-sol-example]").forEach((item) => item.classList.remove("is-active"));
    button.classList.add("is-active");

    const answer = document.querySelector(".sol-command-lab__answer");
    answer?.classList.remove("is-changing");
    void answer?.offsetWidth;
    answer?.classList.add("is-changing");

    if (labQuery) labQuery.textContent = example.query;
    if (labMarker) labMarker.textContent = example.marker;
    if (labResult) labResult.textContent = example.result;
    if (labMeta) labMeta.textContent = example.meta;
  });
});

document.querySelectorAll("[data-sol-year]").forEach((node) => {
  node.textContent = String(new Date().getFullYear());
});
