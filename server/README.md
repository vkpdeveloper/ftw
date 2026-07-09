# server

Bun + Hono. Serves the FTW landing page (`/`) and the existing JSON API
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

This now matches Vercel's Hono + Bun example structure more closely:

- `src/index.ts` is the Hono app entry Vercel detects directly
- `src/dev.ts` owns the local `Bun.serve(...)` boot path
- `vercel.json` only sets `bunVersion` and the Tailwind `buildCommand`
- `public/styles.css` is served at `/styles.css` by Vercel's native static
  handler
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

## Landing pages

| Path | Source |
| ---- | ------ |
| `GET /` | v1 — inline HTML in `src/index.ts`, Tailwind via `public/styles.css` |
| `GET /v2` | `v2.html` + hand-written `v2.css` / `v2.js` |
| `GET /v3` | `v3.html` + Tailwind-built `v3.css` / interactive `v3.js` |

v1 CSS is built from `src/styles.css` → `public/styles.css`.
v3 CSS is built from `src/v3.css` → `./v3.css` (served at `/v3.css`).

```bash
bun run build:css      # v1
bun run build:v3       # v3
bun run build:all-css  # both (also the Vercel buildCommand)
bun run dev:v3         # watch-rebuild v3 while designing
```

## Routes

| Path                | Handler                                  |
| ------------------- | ---------------------------------------- |
| `GET /`             | Landing page v1                          |
| `GET /v2`           | Landing page v2                          |
| `GET /v3`           | Landing page v3 (current redesign)       |
| `GET /privacy`      | Privacy policy                           |
| `GET /health`       | `{ "status": "ok" }`                     |
| `GET /api/hello`    | `{ "message": "Hello from FTW Server!" }`|
| `GET /styles.css`   | Static from `./public/`                  |
| `GET /v3.css`       | Built Tailwind for v3                    |
