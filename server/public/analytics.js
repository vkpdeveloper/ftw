/**
 * Shared GA4 helpers for ftw web pages.
 * Expects gtag + window.__FTW_GA_ID from the head snippet.
 */
(function () {
  const GA_ID = window.__FTW_GA_ID || "G-DTR18Z0LW9";

  function ready(fn) {
    if (document.readyState === "loading") {
      document.addEventListener("DOMContentLoaded", fn, { once: true });
    } else {
      fn();
    }
  }

  function gtag() {
    if (typeof window.gtag === "function") {
      window.gtag.apply(window, arguments);
    } else {
      window.dataLayer = window.dataLayer || [];
      window.dataLayer.push(arguments);
    }
  }

  /** Named virtual page views (hash sections + privacy). */
  function trackPage(pageTitle, pagePath) {
    gtag("event", "page_view", {
      page_title: pageTitle,
      page_path: pagePath,
      page_location: window.location.origin + pagePath + (window.location.hash || ""),
      send_to: GA_ID,
    });
  }

  function trackEvent(name, params) {
    gtag("event", name, Object.assign({ send_to: GA_ID }, params || {}));
  }

  const SECTION_NAMES = {
    top: "Home — hero",
    idea: "Home — idea",
    why: "Home — why",
    folder: "Home — folder",
    privacy: "Home — privacy section",
    devices: "Home — devices",
    pricing: "Home — pricing",
    faq: "Home — FAQ",
    "cta-title": "Home — CTA",
  };

  function pathForHash(hash) {
    const id = (hash || "").replace(/^#/, "");
    if (!id || id === "top") return "/";
    return "/#" + id;
  }

  function titleForHash(hash) {
    const id = (hash || "").replace(/^#/, "");
    if (!id || id === "top") return "Home — ftw";
    return SECTION_NAMES[id] || "Home — " + id;
  }

  function initOutboundClicks() {
    document.addEventListener(
      "click",
      function (event) {
        const a = event.target && event.target.closest ? event.target.closest("a") : null;
        if (!a || !a.href) return;

        const url = a.href;
        const isPlay =
          url.indexOf("play.google.com/store/apps/details") !== -1 ||
          url.indexOf("com.vkpdeveloper.ftw") !== -1;
        const isExternal =
          a.hostname && a.hostname !== window.location.hostname && !url.startsWith("mailto:");

        if (isPlay) {
          trackEvent("select_content", {
            content_type: "cta",
            content_id: "play_store",
            link_url: url,
            link_text: (a.textContent || "").trim().slice(0, 80),
          });
          trackEvent("generate_lead", {
            currency: document.documentElement.getAttribute("data-pricing") === "in" ? "INR" : "USD",
            value: document.documentElement.getAttribute("data-pricing") === "in" ? 299 : 10,
            method: "play_store",
          });
          return;
        }

        if (isExternal) {
          trackEvent("click", {
            event_category: "outbound",
            link_url: url,
            link_domain: a.hostname,
            outbound: true,
          });
        }
      },
      true,
    );
  }

  function initHashTracking() {
    let last = "";
    function onHash() {
      const hash = window.location.hash || "#top";
      if (hash === last) return;
      last = hash;
      // Don't re-fire the initial "/" page_view for empty/top on first load
      if (hash === "#top" || hash === "") return;
      trackPage(titleForHash(hash), pathForHash(hash));
    }
    window.addEventListener("hashchange", onHash);
  }

  function initSectionViews() {
    if (!("IntersectionObserver" in window)) return;
    const seen = {};
    const observer = new IntersectionObserver(
      function (entries) {
        entries.forEach(function (entry) {
          if (!entry.isIntersecting) return;
          const id = entry.target.id;
          if (!id || seen[id]) return;
          seen[id] = true;
          trackEvent("section_view", {
            section_id: id,
            section_name: SECTION_NAMES[id] || id,
          });
        });
      },
      { threshold: 0.35 },
    );

    ["why", "folder", "privacy", "pricing", "faq", "devices", "idea"].forEach(function (id) {
      const el = document.getElementById(id);
      if (el) observer.observe(el);
    });
  }

  function initInternalNav() {
    // Track primary nav clicks by destination
    document.querySelectorAll('a[href^="#"]').forEach(function (link) {
      link.addEventListener("click", function () {
        const id = (link.getAttribute("href") || "").replace(/^#/, "");
        if (!id) return;
        trackEvent("nav_click", {
          nav_target: id,
          nav_label: (link.textContent || "").trim().slice(0, 40),
        });
      });
    });
  }

  ready(function () {
    const page = document.body && document.body.getAttribute("data-page");
    if (page === "privacy") {
      // Initial config already sent privacy page_view from head.
    } else if (page === "home" || !page) {
      // Initial config sent Home — ftw from head.
      initHashTracking();
      initSectionViews();
      initInternalNav();
    }
    initOutboundClicks();
  });

  // Expose for optional manual use
  window.ftwAnalytics = {
    trackPage: trackPage,
    trackEvent: trackEvent,
  };
})();
