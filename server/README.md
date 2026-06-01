# server

Bun + Hono. Serves the FTW landing page (`/`) and the existing JSON API
(`/api/hello`, `/health`).

## Run it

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

## Landing page

`src/views/landing.tsx` is rendered with [Hono JSX](https://hono.dev/docs/guides/jsx).
The `Layout` shell in `src/views/layout.tsx` provides the document, meta, and
shared section primitives. CSS is built from `src/styles.css` with
[Tailwind v4](https://tailwindcss.com) (CSS-first config via `@theme`); the
compiled output lives at `public/styles.css` and is served at
`/static/styles.css` by `serveStatic` from `hono/bun`.

## Routes

| Path                | Handler                                  |
| ------------------- | ---------------------------------------- |
| `GET /`             | Landing page (Hono JSX)                  |
| `GET /health`       | `{ "status": "ok" }`                     |
| `GET /api/hello`    | `{ "message": "Hello from FTW Server!" }`|
| `GET /static/*`     | Static assets from `./public/`           |
