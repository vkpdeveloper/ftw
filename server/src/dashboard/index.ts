import { Hono, type Context } from "hono";
import { deleteCookie, getSignedCookie, setSignedCookie } from "hono/cookie";
import { createHash, timingSafeEqual } from "node:crypto";
import { env, isDev } from "../lib/index.js";
import { getStats, parseRange, statsConfigured } from "./stats.js";
import { dashboardPage, loginPage, notConnectedPage } from "./view.js";

/**
 * Password-protected stats page. Off (404) unless DASHBOARD_PASSWORD and a
 * DASHBOARD_SECRET of at least 32 characters are set. A correct password sets
 * an HMAC-signed session cookie; rotating DASHBOARD_SECRET signs everyone out.
 */

const COOKIE = "ftw_stats";
const SESSION_SECONDS = 30 * 24 * 60 * 60;

const config = () => {
  const password = env.DASHBOARD_PASSWORD;
  const secret = env.DASHBOARD_SECRET;
  return password && secret && secret.length >= 32 ? { password, secret } : null;
};

/** Hashing first gives equal-length buffers, so the compare time never depends on the guess. */
const sameText = (a: string, b: string) =>
  timingSafeEqual(createHash("sha256").update(a).digest(), createHash("sha256").update(b).digest());

const PRIVATE_HEADERS = {
  "Cache-Control": "no-store",
  "X-Robots-Tag": "noindex, nofollow",
  "Referrer-Policy": "no-referrer",
  "X-Frame-Options": "DENY",
  "Content-Security-Policy":
    "default-src 'self'; script-src 'self' https://cdn.jsdelivr.net; style-src 'self' 'unsafe-inline'; img-src 'self' data:; form-action 'self'; frame-ancestors 'none'; base-uri 'none'",
};

const page = (c: Context, html: string, status: 200 | 401 = 200) => c.html(html, status, PRIVATE_HEADERS);

const signedIn = async (c: Context, secret: string) => {
  const value = await getSignedCookie(c, secret, COOKIE);
  return typeof value === "string" && Number(value) > Date.now();
};

export const dashboard = new Hono();

dashboard.get("/", async (c) => {
  const cfg = config();
  if (!cfg) return c.notFound();
  if (!(await signedIn(c, cfg.secret))) return page(c, loginPage());
  if (!statsConfigured()) return page(c, notConnectedPage());
  return page(c, dashboardPage(await getStats(parseRange(c.req.query("range")))));
});

dashboard.post("/", async (c) => {
  const cfg = config();
  if (!cfg) return c.notFound();
  const body = await c.req.parseBody();
  const guess = typeof body.password === "string" ? body.password : "";
  if (!sameText(guess, cfg.password)) return page(c, loginPage("Wrong password"), 401);
  await setSignedCookie(c, COOKIE, String(Date.now() + SESSION_SECONDS * 1000), cfg.secret, {
    path: "/dashboard",
    httpOnly: true,
    // Browsers drop Secure cookies on plain http, which local dev hosts (portless) use.
    secure: !isDev,
    sameSite: "Strict",
    maxAge: SESSION_SECONDS,
  });
  return c.redirect("/dashboard", 303);
});

dashboard.post("/logout", (c) => {
  deleteCookie(c, COOKIE, { path: "/dashboard", secure: !isDev });
  return c.redirect("/dashboard", 303);
});
