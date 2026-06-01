# server

Bun + Hono. Serves the FTW landing page (`/`) and the existing JSON API
(`/api/hello`, `/health`). Deploys to Vercel as a single Bun function.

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

The `vercel.json` at the repo root of `server/` configures everything:

- `installCommand: bun install`
- `buildCommand: bun run build:css` (Tailwind → `public/styles.css`)
- `functions.api/index.ts.runtime: bun1.x`
- `rewrites: /(.*) → /api` so every non-static path lands in the Hono app
- `public/styles.css` is served at `/styles.css` by Vercel's native static
  handler, ahead of the function

`api/index.ts` is a one-liner that exports the Hono app as the function's
default fetch handler.

```bash
# from this directory
vercel        # preview deploy
vercel --prod # production deploy
```

Set the env vars in the Vercel project settings (Dashboard → Settings →
Environment Variables): `NODE_ENV`, `PORT`, `LOG_LEVEL`, `LOGS_DIR`,
`GOOGLE_GENERATIVE_AI_API_KEY`, `GROQ_API_KEY`. The local `.env` is already
gitignored.

## Landing page

`src/views/landing.tsx` is rendered with [Hono JSX](https://hono.dev/docs/guides/jsx).
The `Layout` shell in `src/views/layout.tsx` provides the document, meta, and
shared section primitives. CSS is built from `src/styles.css` with
[Tailwind v4](https://tailwindcss.com) (CSS-first config via `@theme`); the
compiled output lives at `public/styles.css` and is served at `/styles.css`.

## Routes

| Path                | Handler                                  |
| ------------------- | ---------------------------------------- |
| `GET /`             | Landing page (Hono JSX)                  |
| `GET /health`       | `{ "status": "ok" }`                     |
| `GET /api/hello`    | `{ "message": "Hello from FTW Server!" }`|
| `GET /styles.css`   | Static from `./public/`                  |
