const reduced = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
const finePointer = window.matchMedia("(hover: hover) and (pointer: fine)").matches;

const DEMO_RESULTS = [
  { match: (q) => /^[\d\s*+\-/.%]+$/.test(q.trim()) && /\d/.test(q), q: "12*40", r: "480", h: "calculator" },
  { match: (q) => /usd|inr|eur|gbp|fx|convert/i.test(q), q: "100 usd inr", r: "8,320", h: "live fx" },
  { match: (q) => /tokyo|bengaluru|timezone|to\s/i.test(q), q: "5pm tokyo to bengaluru", r: "1:30 PM", h: "timezones" },
  { match: (q) => /mom|dad|call|text/i.test(q), q: "call mom", r: "contact", h: "contacts" },
  { match: (q) => /coffee|spent|log/i.test(q) || (/^\w+\s+\d{2,}$/.test(q.trim()) && !/usd|inr|weight/.test(q)), q: "coffee 220", r: "logged", h: "money log" },
  { match: (q) => /weight|wt/i.test(q), q: "weight 72.4", r: "saved", h: "body log" },
  { match: (q) => /deep\s*mode/i.test(q), q: "deep mode", r: "start", h: "focus" },
  { match: (q) => /^wa\s/i.test(q), q: "wa mom", r: "open chat", h: "whatsapp" },
  { match: (q) => /ask\s*ai/i.test(q), q: "ask ai", r: "share files", h: "ai apps" },
];

const HERO_SEQUENCE = [
  { text: "coffee 220", results: [{ q: "coffee 220", r: "logged", h: "money log" }], hold: 2200 },
  { text: "12*40", results: [{ q: "12*40", r: "480", h: "calculator" }], hold: 1800 },
  { text: "wa mom", results: [{ q: "wa mom", r: "open chat", h: "whatsapp" }], hold: 2000 },
  { text: "deep mode", results: [{ q: "deep mode", r: "start", h: "focus" }], hold: 2000 },
];

const $ = (s, r = document) => r.querySelector(s);
const $$ = (s, r = document) => [...r.querySelectorAll(s)];

function initNav() {
  const nav = $("[data-nav]");
  if (!nav) return;
  const onScroll = () => nav.classList.toggle("is-scrolled", window.scrollY > 24);
  onScroll();
  window.addEventListener("scroll", onScroll, { passive: true });
}

function initCustomCursor() {
  if (!finePointer || reduced) return;
  const cursor = $(".cursor");
  if (!cursor) return;
  const dot = $(".cursor__dot", cursor);
  const ring = $(".cursor__ring", cursor);

  let mx = window.innerWidth / 2;
  let my = window.innerHeight / 2;
  let rx = mx;
  let ry = my;
  let raf = null;

  const render = () => {
    rx += (mx - rx) * 0.18;
    ry += (my - ry) * 0.18;
    cursor.style.transform = `translate3d(${mx}px, ${my}px, 0)`;
    if (dot) dot.style.transform = `translate3d(${rx - mx}px, ${ry - my}px, 0)`;
    raf = null;
  };

  const tick = () => {
    rx += (mx - rx) * 0.18;
    ry += (my - ry) * 0.18;
    cursor.style.transform = `translate3d(${mx}px, ${my}px, 0)`;
    ring.style.transform = `translate3d(${rx - mx}px, ${ry - my}px, 0)`;
    requestAnimationFrame(tick);
  };

  const onMove = (e) => {
    mx = e.clientX;
    my = e.clientY;
    if (!raf) raf = requestAnimationFrame(render);
  };

  const onOver = (e) => {
    const t = e.target.closest("a, button, input, [data-magnetic], [data-card]");
    cursor.classList.toggle("is-hover", !!t);
  };

  const onDown = () => cursor.classList.add("is-pressing");
  const onUp = () => cursor.classList.remove("is-pressing");

  window.addEventListener("pointermove", onMove, { passive: true });
  window.addEventListener("pointerover", onOver, { passive: true });
  window.addEventListener("pointerdown", onDown, { passive: true });
  window.addEventListener("pointerup", onUp, { passive: true });
  requestAnimationFrame(tick);
}

function initMagnetic() {
  if (!finePointer || reduced) return;
  $$("[data-magnetic]").forEach((el) => {
    const strength = 0.35;
    let raf = null;
    let tx = 0;
    let ty = 0;
    let cx = 0;
    let cy = 0;

    const onMove = (e) => {
      const rect = el.getBoundingClientRect();
      const x = e.clientX - (rect.left + rect.width / 2);
      const y = e.clientY - (rect.top + rect.height / 2);
      tx = x * strength;
      ty = y * strength;
      if (!raf) raf = requestAnimationFrame(animate);
    };

    const animate = () => {
      cx += (tx - cx) * 0.18;
      cy += (ty - cy) * 0.18;
      el.style.transform = `translate3d(${cx}px, ${cy}px, 0)`;
      if (Math.abs(tx - cx) > 0.05 || Math.abs(ty - cy) > 0.05) {
        raf = requestAnimationFrame(animate);
      } else {
        raf = null;
      }
    };

    const onLeave = () => {
      tx = 0;
      ty = 0;
      if (!raf) raf = requestAnimationFrame(animate);
    };

    el.addEventListener("pointermove", onMove, { passive: true });
    el.addEventListener("pointerleave", onLeave, { passive: true });
  });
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

function initSplitWords() {
  $$("[data-split-words]").forEach((group) => {
    if (reduced) {
      group.classList.add("is-visible");
      return;
    }
    const words = $$(".word", group);
    words.forEach((w, i) => {
      w.style.transitionDelay = `${i * 80}ms`;
    });

    const observer = new IntersectionObserver(
      (entries) => {
        entries.forEach((entry) => {
          if (!entry.isIntersecting) return;
          entry.target.classList.add("is-visible");
          observer.unobserve(entry.target);
        });
      },
      { threshold: 0.3 },
    );
    observer.observe(group);
  });
}

function initHeroCounter() {
  const counter = $("[data-counter]");
  if (!counter) return;
  const target = Number(counter.dataset.counter) || 8;
  if (reduced) {
    counter.textContent = String(target);
    return;
  }
  const duration = 1500;
  let start = null;
  const step = (t) => {
    if (!start) start = t;
    const p = Math.min((t - start) / duration, 1);
    const eased = 1 - Math.pow(1 - p, 3);
    counter.textContent = String(Math.round(eased * target));
    if (p < 1) requestAnimationFrame(step);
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

function initClock() {
  const el = $("[data-clock]");
  if (!el) return;
  const update = () => {
    const d = new Date();
    const h = d.getHours();
    const m = d.getMinutes().toString().padStart(2, "0");
    const display = h > 12 ? `${h - 12}:${m}` : `${h}:${m}`;
    el.textContent = display;
  };
  update();
  setInterval(update, 30000);
}

function renderResultRows(list, rows) {
  list.innerHTML = rows
    .map(
      (row, i) =>
        `<li class="${i === 0 ? "is-top" : ""}" style="animation-delay:${i * 60}ms"><span>&gt; ${row.q}</span><span class="r">${row.r}</span><span class="h">${row.h}</span></li>`,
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

  let si = 0;
  let ci = 0;
  let deleting = false;
  let timer = null;

  const run = () => {
    const current = HERO_SEQUENCE[si];
    const full = current.text;

    if (!deleting) {
      ci += 1;
      input.textContent = full.slice(0, ci);
      if (ci === full.length) {
        renderResultRows(list, current.results);
        timer = setTimeout(() => {
          deleting = true;
          run();
        }, current.hold);
        return;
      }
      timer = setTimeout(run, 55 + Math.random() * 35);
      return;
    }

    ci -= 1;
    input.textContent = full.slice(0, ci);
    if (ci <= 0) {
      deleting = false;
      list.innerHTML = "";
      si = (si + 1) % HERO_SEQUENCE.length;
      timer = setTimeout(run, 500);
      return;
    }
    timer = setTimeout(run, 28);
  };

  timer = setTimeout(run, 1100);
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

    if (raw && !rows.length) rows = [{ q: raw, r: "search web", h: "fallback" }];
    renderResultRows(list, rows);
  };

  render();
  input.addEventListener("input", render);

  const row = $(".terminal__input-row");
  if (row) row.addEventListener("click", () => input.focus());
}

function initPhoneTilt() {
  if (!finePointer || reduced) return;
  const phone = $("[data-phone-tilt]");
  if (!phone) return;

  const wrap = phone.parentElement;
  let raf = null;
  let tx = 0;
  let ty = 0;
  let cx = 0;
  let cy = 0;

  const animate = () => {
    cx += (tx - cx) * 0.08;
    cy += (ty - cy) * 0.08;
    phone.style.transform = `rotateY(${cx}deg) rotateX(${-cy}deg) translateZ(0)`;
    if (Math.abs(tx - cx) > 0.05 || Math.abs(ty - cy) > 0.05) {
      raf = requestAnimationFrame(animate);
    } else {
      raf = null;
    }
  };

  const onMove = (e) => {
    const rect = wrap.getBoundingClientRect();
    const x = (e.clientX - rect.left) / rect.width - 0.5;
    const y = (e.clientY - rect.top) / rect.height - 0.5;
    tx = x * 14;
    ty = y * 14;
    if (!raf) raf = requestAnimationFrame(animate);
  };

  const onLeave = () => {
    tx = 0;
    ty = 0;
    if (!raf) raf = requestAnimationFrame(animate);
  };

  wrap.addEventListener("pointermove", onMove, { passive: true });
  wrap.addEventListener("pointerleave", onLeave, { passive: true });
}

function initFeatureCardParallax() {
  if (!finePointer || reduced) return;
  $$("[data-card]").forEach((card) => {
    let raf = null;
    const onMove = (e) => {
      const rect = card.getBoundingClientRect();
      const x = (e.clientX - rect.left) / rect.width - 0.5;
      const y = (e.clientY - rect.top) / rect.height - 0.5;
      const index = $(".feature-card__index", card);
      if (!raf) {
        raf = requestAnimationFrame(() => {
          card.style.background = `radial-gradient(circle at ${(x + 0.5) * 100}% ${(y + 0.5) * 100}%, rgba(200,184,154,0.08), rgba(244,241,234,0.02) 60%)`;
          if (index) index.style.transform = `translate(${x * 6}px, ${y * 6}px)`;
          raf = null;
        });
      }
    };
    const onLeave = () => {
      card.style.background = "";
      const index = $(".feature-card__index", card);
      if (index) index.style.transform = "";
    };
    card.addEventListener("pointermove", onMove, { passive: true });
    card.addEventListener("pointerleave", onLeave, { passive: true });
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
      const navOffset = parseFloat(getComputedStyle(document.documentElement).getPropertyValue("--nav-h")) || 72;
      const top = target.getBoundingClientRect().top + window.scrollY - navOffset;
      window.scrollTo({ top, behavior: reduced ? "auto" : "smooth" });
    });
  });
}

document.addEventListener("DOMContentLoaded", () => {
  initNav();
  initCustomCursor();
  initMagnetic();
  initReveal();
  initSplitWords();
  initHeroCounter();
  initClock();
  initHeroTyping();
  initTerminal();
  initPhoneTilt();
  initFeatureCardParallax();
  initSmoothAnchors();
});
