# Relay benchmarks

Measured in December 2026 from Bengaluru: an Indian home broadband line, a laptop with an i7-13620H, and a OnePlus Nord on the same Wi-Fi. The relay is the deployed one (`workers.dev`, Cloudflare's free plan). Each section says how to run it again.

## Short version

| | Result |
|---|---|
| Encrypting a frame | 0.75 µs (a tap) to 15 µs (a full 64 KiB frame) on the laptop |
| A whole handshake | about 0.11 ms of CPU a side |
| Round trip over the same Wi-Fi | best 3 to 6 ms |
| Round trip over Tailscale (direct) | best 5 to 7 ms |
| Round trip through the relay | p50 about 550 ms, best 440 to 490 ms |
| One transfer through the relay | 5 to 6 MiB/s |

Encryption is thousands of times cheaper than the network. The relay's time is almost all the free plan's way into Cloudflare from India, which goes through Paris (below).

## Encryption cost per frame

`apps/desktop`: `bun bench/noise-bench.ts`. It times the desktop's own Noise code (`src/core/noise.ts`): one transport frame sealed and opened, AES-256-GCM, the same on every route.

| Frame | Seal | Open | Seal throughput |
|---|---|---|---|
| 64 B (a tap, a key) | 0.75 µs | 0.90 µs | 0.7 Gbit/s |
| 1 KiB (a JSON message) | 1.23 µs | 1.13 µs | 6.7 Gbit/s |
| 16 KiB | 7.11 µs | 4.20 µs | 18.4 Gbit/s |
| 64 KiB (largest frame: video, files) | 15.23 µs | 11.90 µs | 34.4 Gbit/s |

A whole `Noise_XX` handshake, both sides in one process: 227 µs, so about 113 µs a side (X25519 is about 21 µs per Diffie-Hellman, three per side). It runs once per session.

The phone was not measured. ARMv8 phones have AES instructions and typically seal 1 to 2 GB/s, so a 64 KiB frame takes tens of microseconds there: still nothing next to a 500 ms round trip.

## Round trip: Wi-Fi, Tailscale and the relay

| Route | Round trip | Measured with |
|---|---|---|
| Same Wi-Fi | ping best 2.8 ms, average 21.9 ms; TCP connect to port 47811 best 5.5 ms, p50 46.4 ms | `ping`, timed TCP connects |
| Tailscale, direct | ping best 4.6 ms, average 37.8 ms; TCP connect best 6.5 ms, p50 16.1 ms | the same, to the phone's Tailscale address |
| Tailscale through DERP | 26.9 ms to the nearest DERP server (Mumbai), 41.1 ms to Singapore's | `tailscale netcheck` |
| The relay | p50 537 to 556 ms, best 439 to 489 ms (four runs) | `bun run smoke`, below |

Averages on the Wi-Fi are high because the phone's Wi-Fi dozes between packets; the best case is the link itself.

The relay's round trip is computer to Cloudflare, to the room, to the phone, and all the way back: four trips between a device and Cloudflare. Here each of those goes to Paris and back.

## Cloudflare from India

Cloudflare has many data centers in India (Bengaluru `BLR`, Mumbai `BOM`, Chennai `MAA`, Delhi `DEL`, Hyderabad `HYD` and more), but none hosts Durable Objects; Singapore is the nearest that does. Which data center a device reaches is up to Cloudflare's routing, and from India that depends on the plan and the network:

- `workers.dev` (free plan) is served from addresses like 104.21.x and 172.67.x.
- `www.cloudflare.com` is served from addresses like 104.16.x, which reach Indian data centers from most Indian networks.

This laptop reaches `workers.dev` at `CDG` (Paris, TCP connect 160 ms) and `www.cloudflare.com` at `MAA` (Chennai, 12 to 47 ms). It is the address that decides, not the host name: `www.cloudflare.com` on a free-plan address also comes in at `CDG`, and the relay's host name on a 104.16 address is refused (Cloudflare error 1034).

Ping to each kind of address from probes in India ([Globalping](https://globalping.io), December 2026):

| Probe | Free plan (104.21.x) | `www.cloudflare.com` (104.16.x) |
|---|---|---|
| Bengaluru, Airtel | 118 ms | 11.5 ms |
| Bengaluru, Rackvolt | 118 ms | 8 ms |
| Bengaluru, DigitalOcean | 14 ms | 13 ms |
| Bengaluru, ACT | 7 ms | 7.7 ms |
| Mumbai, Airtel | 100 ms | 4.9 ms |
| Mumbai, AWS | 30 to 60 ms | 18 ms |
| Mumbai, data centers (Oracle, Akamai, Hostdzire) | under 1 ms | |
| Chennai, Airtel | 51 ms | 5.5 ms |
| Chennai, Jio | 77 ms | 40 ms |
| Thane, Jio | 64 ms | 6.6 ms |
| Rohtak, Jio | 84 ms | 8 ms |
| Delhi, Airtel | 166 ms | |
| Delhi, E2E | 75 ms | 2.6 ms |
| Hyderabad | 60 ms | 15 ms |

So on the free plan, Airtel and Jio users (most of India) reach the relay through Europe or a far Indian data center, while some networks (ACT, data centers) stay local. Bengaluru to Mumbai on the better addresses is a few milliseconds either way. A device that came in at an Indian data center would reach a room in Singapore in roughly 35 ms, so a round trip through the relay would be roughly 150 to 200 ms instead of 550 (an estimate: not measured, since the relay cannot get those addresses on the free plan).

## Speed-ups tried

### 1. The room where the phone comes in, not where it is

The first version put each room in the region of the phone's country: India meant `apac-se` (Singapore). But with the device coming in at Paris, every byte went Paris to Singapore and back. Now the room goes in the region of the data center the phone's connection came in at (`apps/relay/src/colos.ts`), which is Paris here, and stays Singapore for a device that comes in at an Indian data center.

Two runs each, the same relay redeployed with each rule, `bun run smoke`:

| | By country (room in Singapore) | By data center (room in Paris) |
|---|---|---|
| Worker to room and back | 167 to 190 ms | 28 to 43 ms |
| Round trip through the relay, p50 | 880 ms, 871 ms | 556 ms, 537 ms |
| Round trip, best | 836 ms, 795 ms | 489 ms, 482 ms |
| 16 MiB transfer | 2.99 MiB/s, 2.95 MiB/s | 4.76 MiB/s, 5.32 MiB/s |

About 330 ms off every round trip, and almost twice the throughput.

### 2. A 4 MiB ack window instead of 1 MiB

A side keeps at most one window of bytes sent and not acked. A transfer cannot go faster than one window per round trip, so at 500 ms a 1 MiB window allows at most 2 MiB/s, and measured 0.9 to 1.4 MiB/s: not enough for a screen share at its top bit rate (12 Mbit/s, about 1.4 MiB/s) with anything else going on. `bun run smoke -- <url> --windows` moves 8 MiB in 64 KiB messages with each window size, each in a fresh room, and stamps each message to time how long a byte takes to arrive (what a tap sent during the transfer would wait). Three runs:

| Window | Throughput | A byte takes, p50 |
|---|---|---|
| 256 KiB | 0.35, 0.33, 0.32 MiB/s | 283, 357, 293 ms |
| 1 MiB (before) | 1.37, 1.36, 0.93 MiB/s | 295, 359, 538 ms |
| 2 MiB | 2.55, 2.69 MiB/s | 480, 282 ms |
| **4 MiB (now)** | **7.08, 5.32, 6.15 MiB/s** | **272, 586, 342 ms** |
| No window | 8.71, 3.56, 10.23 MiB/s | 310, 1078, 298 ms |

The 16 MiB transfer in `bun run smoke` went from 1.04 MiB/s to 4.8 to 5.4 MiB/s. A bigger window did not make a byte wait longer in a steady way; with no window at all, one run backed up to a second. 4 MiB gets most of the speed and still bounds what can pile up for a slow reader. The apps' own pacing (`fineAck`, `liveAck`) keeps much less than that in flight during a screen share or a file, as it does over TCP.

### Not tried

- A custom domain on a paid Cloudflare plan. Whether a paid zone gets the Indian addresses is not verified, and nothing paid was set up.

## Running it again

| What | Where | Command |
|---|---|---|
| Encryption | `apps/desktop` | `bun bench/noise-bench.ts` |
| Relay checks, round trips, throughput | `apps/relay` | `RELAY_SECRET=... bun run smoke -- <relay url>` (or `RELAY_TOKEN=<a signed-in token>`) |
| Window sizes | `apps/relay` | the same, with `--windows` at the end |
| Which data center you reach | anywhere | `curl <relay url>/v1/where` |
