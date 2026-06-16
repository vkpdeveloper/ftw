const reduced = window.matchMedia("(prefers-reduced-motion: reduce)").matches;

const DEMO_RESULTS = [
  {
    match: (q) => /^[\d\s*+\-/.%]+$/.test(q.trim()) && /\d/.test(q),
    q: "12*40",
    r: "480",
    h: "calculator",
  },
  {
    match: (q) => /usd|inr|eur|gbp|fx|convert/i.test(q),
    q: "100 usd inr",
    r: "8,320",
    h: "live fx",
  },
  {
    match: (q) => /tokyo|bengaluru|timezone|to\s/i.test(q),
    q: "5pm tokyo to bengaluru",
    r: "1:30 PM",
    h: "timezones",
  },
  {
    match: (q) => /mom|dad|call|text/i.test(q),
    q: "call mom",
    r: "contact",
    h: "contacts",
  },
  {
    match: (q) => /coffee|spent|log/i.test(q) || (/^\w+\s+\d{2,}$/.test(q.trim()) && !/usd|inr|weight/.test(q)),
    q: "coffee 220",
    r: "logged",
    h: "money log",
  },
  {
    match: (q) => /weight|wt/i.test(q),
    q: "weight 72.4",
    r: "saved",
    h: "body log",
  },
  {
    match: (q) => /deep\s*mode/i.test(q),
    q: "deep mode",
    r: "start",
    h: "focus",
  },
  {
    match: (q) => /^wa\s/i.test(q),
    q: "wa mom",
    r: "open chat",
    h: "whatsapp",
  },
  {
    match: (q) => /ask\s*ai/i.test(q),
    q: "ask ai",
    r: "share files",
    h: "ai apps",
  },
];

const HERO_SEQUENCE = [
  {
    text: "coffee 220",
    results: [{ q: "coffee 220", r: "logged", h: "money log" }],
    hold: 2200,
  },
  {
    text: "12*40",
    results: [{ q: "12*40", r: "480", h: "calculator" }],
    hold: 1800,
  },
  {
    text: "wa mom",
    results: [{ q: "wa mom", r: "open chat", h: "whatsapp" }],
    hold: 2000,
  },
  {
    text: "deep mode",
    results: [{ q: "deep mode", r: "start", h: "focus" }],
    hold: 2000,
  },
];

const $ = (selector, root = document) => root.querySelector(selector);
const $$ = (selector, root = document) => [...root.querySelectorAll(selector)];

function initNav() {
  const nav = $("[data-nav]");
  if (!nav) return;

  const onScroll = () => {
    nav.classList.toggle("is-scrolled", window.scrollY > 24);
  };

  onScroll();
  window.addEventListener("scroll", onScroll, { passive: true });
}

function initCursorGlow() {
  const glow = $(".cursor-glow");
  if (!glow || reduced) return;

  let raf = null;
  let x = window.innerWidth / 2;
  let y = window.innerHeight / 2;

  const paint = () => {
    glow.style.setProperty("--glow-x", `${x}px`);
    glow.style.setProperty("--glow-y", `${y}px`);
    raf = null;
  };

  const onMove = (event) => {
    x = event.clientX;
    y = event.clientY;
    if (!raf) raf = requestAnimationFrame(paint);
  };

  document.body.classList.add("is-glow-ready");
  window.addEventListener("pointermove", onMove, { passive: true });
  paint();
}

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
    { threshold: 0.12, rootMargin: "0px 0px -8% 0px" },
  );

  items.forEach((el) => observer.observe(el));
}

function initHeroCounter() {
  const counter = $("[data-counter]");
  if (!counter) return;

  const target = Number(counter.dataset.counter) || 8;
  if (reduced) {
    counter.textContent = String(target);
    return;
  }

  const duration = 1400;
  let start = null;

  const step = (timestamp) => {
    if (!start) start = timestamp;
    const progress = Math.min((timestamp - start) / duration, 1);
    const eased = 1 - Math.pow(1 - progress, 3);
    counter.textContent = String(Math.round(eased * target));
    if (progress < 1) requestAnimationFrame(step);
  };

  const observer = new IntersectionObserver(
    (entries) => {
      if (!entries[0]?.isIntersecting) return;
      requestAnimationFrame(step);
      observer.disconnect();
    },
    { threshold: 0.4 },
  );

  observer.observe(counter);
}

function renderResultRows(list, rows) {
  list.innerHTML = rows
    .map(
      (row, index) =>
        `<li class="${index === 0 ? "is-top" : ""}"><span>&gt; ${row.q}</span><span class="r">${row.r}</span><span class="h">${row.h}</span></li>`,
    )
    .join("");
}

function initHeroTyping() {
  const input = $("[data-hero-type]");
  const list = $("[data-hero-results]");
  if (!input || !list) return;

  if (reduced) {
    const first = HERO_SEQUENCE[0];
    input.textContent = first.text;
    renderResultRows(list, first.results);
    return;
  }

  let sequenceIndex = 0;
  let charIndex = 0;
  let deleting = false;
  let timer = null;

  const run = () => {
    const current = HERO_SEQUENCE[sequenceIndex];
    const full = current.text;

    if (!deleting) {
      charIndex += 1;
      input.textContent = full.slice(0, charIndex);

      if (charIndex === full.length) {
        renderResultRows(list, current.results);
        timer = window.setTimeout(() => {
          deleting = true;
          run();
        }, current.hold);
        return;
      }

      timer = window.setTimeout(run, 55 + Math.random() * 35);
      return;
    }

    charIndex -= 1;
    input.textContent = full.slice(0, charIndex);

    if (charIndex <= 0) {
      deleting = false;
      list.innerHTML = "";
      sequenceIndex = (sequenceIndex + 1) % HERO_SEQUENCE.length;
      timer = window.setTimeout(run, 500);
      return;
    }

    timer = window.setTimeout(run, 28);
  };

  timer = window.setTimeout(run, 900);

  return () => {
    if (timer) window.clearTimeout(timer);
  };
}

function initTerminal() {
  const input = $("#demo-input");
  const list = $("#demo-results");
  if (!input || !list) return;

  const render = () => {
    const raw = input.value.trim();
    let rows = raw
      ? DEMO_RESULTS.filter((item) => item.match(raw.toLowerCase())).map((item) => ({
          q: item.q,
          r: item.r,
          h: item.h,
        }))
      : DEMO_RESULTS.slice(0, 4).map((item) => ({ q: item.q, r: item.r, h: item.h }));

    if (raw && !rows.length) {
      rows = [{ q: raw, r: "search web", h: "fallback" }];
    }

    renderResultRows(list, rows);
  };

  render();
  input.addEventListener("input", render);
}

function animatePanelHeight(panel, to, duration, done) {
  const from = panel.getBoundingClientRect().height;
  if (from === to) {
    done?.();
    return;
  }

  panel.style.overflow = "hidden";
  panel.style.height = `${from}px`;

  let start = null;

  const step = (timestamp) => {
    if (!start) start = timestamp;
    const progress = Math.min((timestamp - start) / duration, 1);
    const eased = 1 - Math.pow(1 - progress, 3);
    panel.style.height = `${from + (to - from) * eased}px`;

    if (progress < 1) {
      requestAnimationFrame(step);
    } else {
      done?.();
    }
  };

  requestAnimationFrame(step);
}

function setFaqA11y(item, open) {
  const trigger = $(".faq__trigger", item);
  const panel = $(".faq__panel", item);
  trigger?.setAttribute("aria-expanded", String(open));
  panel?.setAttribute("aria-hidden", String(!open));
}

function openFaqItem(item) {
  const panel = $(".faq__panel", item);
  const inner = $(".faq__panel-inner", item);
  if (!panel || !inner) return;

  item.classList.add("is-open");
  setFaqA11y(item, true);

  if (reduced) {
    panel.style.height = "auto";
    return;
  }

  panel.style.height = "0px";
  panel.style.overflow = "hidden";
  const target = inner.scrollHeight;

  animatePanelHeight(panel, target, 320, () => {
    panel.style.height = "auto";
    panel.style.overflow = "";
  });
}

function closeFaqItem(item) {
  const panel = $(".faq__panel", item);
  if (!panel) return;

  if (reduced) {
    item.classList.remove("is-open");
    setFaqA11y(item, false);
    panel.style.height = "";
    return;
  }

  const current = panel.getBoundingClientRect().height;
  panel.style.height = `${current}px`;
  panel.style.overflow = "hidden";

  animatePanelHeight(panel, 0, 260, () => {
    item.classList.remove("is-open");
    setFaqA11y(item, false);
    panel.style.height = "";
    panel.style.overflow = "";
  });
}

function initFaq() {
  $$("[data-faq-item]").forEach((item) => {
    const trigger = $(".faq__trigger", item);
    const panel = $(".faq__panel", item);
    if (!trigger || !panel) return;

    panel.style.height = "0px";
    setFaqA11y(item, false);

    trigger.addEventListener("click", () => {
      const isOpen = item.classList.contains("is-open");

      if (isOpen) {
        closeFaqItem(item);
        return;
      }

      $$("[data-faq-item]").forEach((other) => {
        if (other !== item && other.classList.contains("is-open")) {
          closeFaqItem(other);
        }
      });

      openFaqItem(item);
    });
  });
}

function initSmoothAnchors() {
  $$('a[href^="#"]').forEach((link) => {
    link.addEventListener("click", (event) => {
      const id = link.getAttribute("href");
      if (!id || id === "#") return;

      const target = document.querySelector(id);
      if (!target) return;

      event.preventDefault();
      const navOffset = parseFloat(getComputedStyle(document.documentElement).getPropertyValue("--nav-h")) || 68;
      const top = target.getBoundingClientRect().top + window.scrollY - navOffset;

      window.scrollTo({
        top,
        behavior: reduced ? "auto" : "smooth",
      });
    });
  });
}

document.addEventListener("DOMContentLoaded", () => {
  initNav();
  initCursorGlow();
  initReveal();
  initHeroCounter();
  initHeroTyping();
  initTerminal();
  initFaq();
  initSmoothAnchors();
});