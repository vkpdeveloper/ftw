# server

Bun + Hono. Serves the CalmOS landing page (`/`) and a small JSON API
(`/api/hello`, `/health`). Deploys to Vercel using Hono's zero-config Bun
support via the default export from `src/index.ts`.

## Run it locally

Install once:

```bash
bun install
```

In two terminals:

```bash
bun run dev        # Hono on :3000 with file watch
bun run dev:css    # Tailwind CLI in watch mode → ./public/styles.css
```

Or for one-shot:

```bash
bun run build:css
bun run index.ts
```

## Deploy to Vercel

This matches Vercel's Hono + Bun example structure:

- `src/index.ts` is the Hono app entry Vercel detects directly
- `src/dev.ts` owns the local `Bun.serve(...)` boot path
- `vercel.json` only sets `bunVersion` and the Tailwind `buildCommand`
- `public/` is served statically (`/styles.css`, `/landing.js`, icons, …)
- no custom `api/` wrapper or rewrite layer is needed

```bash
# from this directory
vercel        # preview deploy
vercel --prod # production deploy
```

Set the env vars in the Vercel project settings (Dashboard → Settings →
Environment Variables): `NODE_ENV`, `PORT`, `LOG_LEVEL`, `LOGS_DIR`,
`GOOGLE_GENERATIVE_AI_API_KEY`, `GROQ_API_KEY`. The local `.env` is already
gitignored.

## Stats dashboard

`/dashboard` shows the app's anonymous usage stats from PostHog. It returns
404 unless both of these are set:

- `DASHBOARD_PASSWORD`: the login password.
- `DASHBOARD_SECRET`: signs the session cookie, at least 32 characters
  (`openssl rand -hex 32`). Changing it signs everyone out.

The data comes from server-side HogQL queries, cached for 5 minutes:

- `POSTHOG_PERSONAL_API_KEY`: a personal API key with read access to queries.
  It never reaches the browser.
- `POSTHOG_PROJECT_ID`: `720026`.

In production, emulator installs are left out of every number.

`?range=7|30|90` picks the period (default 30). Each number is compared with
the same number of days before it. Charts use Chart.js, loaded from jsDelivr
with a pinned version and SRI hash (allowed by the page's CSP), and drawn by
`public/dashboard.js`.

## Landing page

The homepage is `landing.html` (served at `/`), with interactivity in
`public/landing.js`. CSS is built from `src/styles.css` with
[Tailwind v4](https://tailwindcss.com) (CSS-first config via `@theme`); the
compiled output lives at `public/styles.css`.

`/v2` and `/v3` permanently redirect to `/`.

## Routes

| Path                | Handler                                  |
| ------------------- | ---------------------------------------- |
| `GET /`             | Landing page (`landing.html`)            |
| `GET /privacy`      | Privacy policy                           |
| `GET /dashboard`    | Password-protected app usage stats       |
| `GET /health`       | `{ "status": "ok" }`                     |
| `GET /api/hello`    | `{ "message": "Hello from CalmOS Server!" }`|
| `GET /styles.css`   | Static from `./public/`                  |
| `GET /landing.js`   | Static from `./public/`                  |
| `GET /v2`, `/v3`    | 301 → `/`                                |
