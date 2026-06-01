# server

Bun + Hono. Serves the FTW landing page (`/`) and the existing JSON API
(`/api/hello`, `/health`). Deploys to Vercel using Hono's zero-config Bun
support via the default export from `src/app.ts`.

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

- `index.ts` re-exports the Hono app for Vercel's zero-config entry detection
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

## Landing page

The landing page is rendered directly from `src/app.ts` as plain HTML, which
keeps the Vercel deployment path simple and avoids `.tsx` module-resolution
issues in the server bundle. CSS is built from `src/styles.css` with
[Tailwind v4](https://tailwindcss.com) (CSS-first config via `@theme`); the
compiled output lives at `public/styles.css` and is served at `/styles.css`.

## Routes

| Path                | Handler                                  |
| ------------------- | ---------------------------------------- |
| `GET /`             | Landing page (Hono JSX)                  |
| `GET /health`       | `{ "status": "ok" }`                     |
| `GET /api/hello`    | `{ "message": "Hello from FTW Server!" }`|
| `GET /styles.css`   | Static from `./public/`                  |
