// The relay's front door on pages.dev. Cloudflare serves pages.dev from
// addresses that reach data centers inside India from Airtel and Jio, while
// workers.dev's go to Europe (docs/relay-benchmarks.md), so devices connect
// here and every request goes on to the relay Worker, in the same data center.

interface Env {
  RELAY: Fetcher
}

export const onRequest: PagesFunction<Env> = ({ request, env }) => env.RELAY.fetch(request)
