import type { Child } from "hono/jsx";

export const SITE = {
  name: "ftw",
  tagline: "A launcher for using your phone, not the other way round.",
  description:
    "ftw is a minimalist, ad-free Android launcher. Text-only home screen, gesture-driven, on-device. For the win.",
  url: "https://ftw.vkpdeveloper.com",
  repo: "https://github.com/vkpdeveloper/ftw",
  license: "AGPL-3.0",
} as const;

export function Layout({ children }: { children: Child }) {
  return (
    <html lang="en">
      <head>
        <meta charset="utf-8" />
        <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover" />
        <meta name="color-scheme" content="dark" />
        <meta name="theme-color" content="#000000" />
        <title>ftw — for the win</title>
        <meta name="description" content={SITE.description} />
        <meta property="og:title" content="ftw" />
        <meta property="og:description" content={SITE.description} />
        <meta property="og:type" content="website" />
        <meta property="og:url" content={SITE.url} />
        <link rel="stylesheet" href="/static/styles.css" />
        <link rel="icon" href="data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 100 100'%3E%3Crect width='100' height='100' fill='%23000'/%3E%3Ctext x='50' y='66' font-family='system-ui,sans-serif' font-size='56' font-weight='300' text-anchor='middle' fill='white'%3Ef%3C/text%3E%3C/svg%3E" />
      </head>
      <body class="bg-bg text-fg font-sans antialiased">{children}</body>
    </html>
  );
}

export function Container({ children }: { children: Child }) {
  return (
    <div class="mx-auto w-full max-w-2xl px-6 sm:px-8">{children}</div>
  );
}

export function Divider() {
  return <hr class="my-24 border-0 h-px bg-fg-10" />;
}

export function SectionLabel({ children }: { children: Child }) {
  return (
    <div class="mb-10 text-xs uppercase tracking-[0.2em] text-fg-40">
      {children}
    </div>
  );
}

export function SectionTitle({ children }: { children: Child }) {
  return (
    <h2 class="mb-3 text-2xl font-light leading-tight sm:text-3xl">
      {children}
    </h2>
  );
}

export function SectionLead({ children }: { children: Child }) {
  return (
    <p class="mb-10 max-w-xl text-fg-50 leading-relaxed">{children}</p>
  );
}

export function Footer() {
  return (
    <footer class="mt-32 border-t border-fg-10 py-12">
      <Container>
        <div class="flex flex-col gap-4 text-sm text-fg-50 sm:flex-row sm:items-center sm:justify-between">
          <div class="flex items-center gap-3">
            <span class="font-light tracking-tight">ftw</span>
            <span class="text-fg-25">·</span>
            <span>{SITE.license}</span>
          </div>
          <div class="flex items-center gap-6">
            <a class="text-fg hover:text-fg" href={SITE.repo}>
              github
            </a>
            <a class="text-fg hover:text-fg" href={`${SITE.repo}#readme`}>
              readme
            </a>
            <a class="text-fg hover:text-fg" href={`${SITE.repo}/releases`}>
              releases
            </a>
          </div>
        </div>
      </Container>
    </footer>
  );
}
