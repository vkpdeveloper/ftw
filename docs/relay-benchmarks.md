# Relay benchmarks

Measured in December 2026 from Bengaluru: an Indian home broadband line, a laptop with an i7-13620H, and a OnePlus Nord on the same Wi-Fi. Each section says how to run it again.

"Before" is the relay as this pull request first had it: devices on `calmos-relay.vaibhavpathak9984.workers.dev`. "Now" is devices on `calmos-relay.pages.dev`, the same Worker behind a Pages front. Before and now were measured with the same benchmark (`apps/relay/scripts/bench.ts`), run alternately in the same minutes against the same Worker code, because the line's speed drifts over a day. The full benchmark needs a relay token, so it ran on a copy of the production Worker (same code, its own secret and KV); the production address was checked to come in at the same data center (`/v1/where` gives `MAA`).

## Short version

| | Before | Now | Floor through a relay from here |
|---|---|---|---|
| Round trip, computer to phone and back, p50 | 319 to 335 ms | **82 to 86 ms** | about 85 ms |
| One-way, a key press, p50 | 160 to 166 ms | **41 to 43 ms** | about 42 ms |
| Extra delay on two quick messages from the phone | 45 to 60 ms p50, 100 to 120 ms p90 | **none** | none |
| Relay connect and handshake, phone waiting for a while | 1094 to 1125 ms | **449 to 557 ms** | about 190 ms |
| When the relay starts, away from home without Tailscale | 1.5 s into the dial | **at once** | |
| One 16 MiB transfer | 10.2 to 12 MiB/s | **3.3 to 5.0 MiB/s** | this line's capacity to Chennai |
| Encrypting a 64 KiB frame | 15 µs | 15 µs | |

So, away from home without Tailscale, a computer reaches its phone in about 0.5 s instead of about 2.6 s, and every tap and key press through the relay is about 4 times quicker. The one thing that got slower is a bulk transfer on this line, which reaches Chennai through a narrower path than Europe (below).

## 100 times faster: which metric

None of the four can be 100 times faster through a relay, and each is now close to what its path allows:

| Metric | Before | 100x would be | Why that cannot happen through a relay | Now |
|---|---|---|---|---|
| Round trip | 320 ms | 3.2 ms | The nearest room is in Singapore (no Cloudflare data center in India hosts Durable Objects). Laptop to Chennai to a room in Singapore and back is 42 to 44 ms (an echo room), and a round trip crosses that path twice. 3.2 ms is the same Wi-Fi's best ping (2.8 ms). | 82 to 86 ms |
| Setup | 1.1 s (plus 1.5 s of waiting) | 11 ms | TCP and TLS take 2 round trips to Chennai (about 18 ms), the WebSocket upgrade one more on to the room in Singapore (42 ms), and the Noise handshake 1.5 round trips through the room (about 128 ms): about 190 ms. | 0.45 to 0.56 s |
| Throughput | 10 to 12 MiB/s | 1 to 1.2 GiB/s (about 10 Gbit/s) | The line: about 37 Mbit/s to Chennai and about 270 Mbit/s to Europe. | 3.3 to 5.0 MiB/s |
| Encryption | 15 µs per 64 KiB frame (34 Gbit/s) | 0.15 µs (3.4 Tbit/s) | Past memory bandwidth, and already hundreds of times faster than any of these networks. | unchanged |

The only way to round trips of a few milliseconds is not to go through Cloudflare at all: a direct connection between the two devices, as Tailscale makes (4.6 ms best ping here) and as WebRTC does. The relay could be where the two devices meet to set one up, and stay the fallback when the networks in between do not allow it (common on Indian mobile networks). That is a new transport in both apps, not a change to the relay, and was not built.

## Encryption cost per frame

`apps/desktop`: `bun bench/noise-bench.ts`. It times the desktop's own Noise code (`src/core/noise.ts`): one transport frame sealed and opened, AES-256-GCM, the same on every route.

| Frame | Seal | Open | Seal throughput |
|---|---|---|---|
| 64 B (a tap, a key) | 0.75 µs | 0.90 µs | 0.7 Gbit/s |
| 1 KiB (a JSON message) | 1.23 µs | 1.13 µs | 6.7 Gbit/s |
| 16 KiB | 7.11 µs | 4.20 µs | 18.4 Gbit/s |
| 64 KiB (largest frame: video, files) | 15.23 µs | 11.90 µs | 34.4 Gbit/s |

A whole `Noise_XX` handshake, both sides in one process: 227 µs, so about 113 µs a side (X25519 is about 21 µs per Diffie-Hellman, three per side). It runs once per session.

The phone was not measured. ARMv8 phones have AES instructions and typically seal 1 to 2 GB/s, so a 64 KiB frame takes tens of microseconds there: still nothing next to an 85 ms round trip.

## Round trip: Wi-Fi, Tailscale and the relay

| Route | Round trip | Measured with |
|---|---|---|
| Same Wi-Fi | ping best 2.8 ms, average 21.9 ms; TCP connect to port 47811 best 5.5 ms, p50 46.4 ms | `ping`, timed TCP connects |
| Tailscale, direct | ping best 4.6 ms, average 37.8 ms; TCP connect best 6.5 ms, p50 16.1 ms | the same, to the phone's Tailscale address |
| Tailscale through DERP | 26.9 ms to the nearest DERP server (Mumbai), 41.1 ms to Singapore's | `tailscale netcheck` |
| The relay, before (`workers.dev`) | p50 319 to 335 ms | `bun run bench` |
| The relay, now (`pages.dev`) | p50 82 to 86 ms | the same |

Averages on the Wi-Fi are high because the phone's Wi-Fi dozes between packets; the best case is the link itself.

## Cloudflare from India

Cloudflare has many data centers in India (Bengaluru `BLR`, Mumbai `BOM`, Chennai `MAA`, Delhi `DEL`, Hyderabad `HYD` and more), but none hosts Durable Objects; Singapore is the nearest that does. Which data center a device reaches depends on the address it connects to, not the host name: Cloudflare announces its address pools differently, and Indian networks reach some pools in India and others in Europe.

- `workers.dev` is served from 104.21.x and 172.67.x. From this line it comes in at Paris (`CDG`), Madrid (`MAD`) or London (`LHR`).
- `calmos-relay.pages.dev` is served from 172.66.x, which comes in at Chennai (`MAA`) from this line.
- Not every Pages project gets that pool. A second test project made the same way got 104.21.x and came in at Madrid. Cloudflare picks it per project and does not document it, so `curl https://calmos-relay.pages.dev/v1/where` is worth checking after any change to the project.

Ping from probes in India to each address ([Globalping](https://globalping.io), best of several, December 2026):

| Probe | `calmos-relay.pages.dev` (172.66.x) | `workers.dev` (104.21.x) |
|---|---|---|
| Mumbai, Airtel | 5.5 ms | 101.7 ms |
| Bengaluru, Airtel | 13.3 ms | 151.5 ms |
| Thane, Jio | 8.3 ms | 62.5 ms |
| Rohtak, Jio | 7.9 ms | 84 ms |
| Chennai, Jio | 53 ms | 109 ms |
| Bengaluru, Rackvolt | 8.1 ms | 146.3 ms |
| Bengaluru, ACT | 0.8 ms | 7.1 ms |
| Hyderabad, Oracle | 13.7 ms | 18.8 ms |
| Mumbai, Oracle | 1.1 ms | 0.9 ms |
| Mumbai, Akamai | 0.4 ms | 0.4 ms |
| Shillong, BSNL | 60.3 ms | 42.2 ms |

Airtel and Jio, most of India, gain 50 to 140 ms on every trip to Cloudflare. Networks that already reached `workers.dev` in India (ACT, data centers) stay about the same. BSNL in Shillong was the one probe that did worse.

## Speed-ups

### 1. The room where the phone comes in, not where it is

The first version put each room in the region of the phone's country: India meant `apac-se` (Singapore). But with the device coming in at Paris, every byte went Paris to Singapore and back. Now the room goes in the region of the data center the phone's connection came in at (`apps/relay/src/colos.ts`). On `workers.dev` that is Paris; through `pages.dev` it is Chennai, so `apac-se` again, now on the path the bytes take.

Two runs each, the same relay redeployed with each rule, `bun run smoke`, on `workers.dev`:

| | By country (room in Singapore) | By data center (room in Paris) |
|---|---|---|
| Worker to room and back | 167 to 190 ms | 28 to 43 ms |
| Round trip through the relay, p50 | 880 ms, 871 ms | 556 ms, 537 ms |
| Round trip, best | 836 ms, 795 ms | 489 ms, 482 ms |
| 16 MiB transfer | 2.99 MiB/s, 2.95 MiB/s | 4.76 MiB/s, 5.32 MiB/s |

### 2. A 4 MiB ack window instead of 1 MiB

A side keeps at most one window of bytes sent and not acked, so a transfer cannot go faster than one window per round trip. `bun run smoke -- <url> --windows` moves 8 MiB in 64 KiB messages with each window size, each in a fresh room, on `workers.dev` (about 300 to 550 ms round trips then):

| Window | Throughput | A byte takes, p50 |
|---|---|---|
| 256 KiB | 0.35, 0.33, 0.32 MiB/s | 283, 357, 293 ms |
| 1 MiB (before) | 1.37, 1.36, 0.93 MiB/s | 295, 359, 538 ms |
| 2 MiB | 2.55, 2.69 MiB/s | 480, 282 ms |
| **4 MiB (now)** | **7.08, 5.32, 6.15 MiB/s** | **272, 586, 342 ms** |
| No window | 8.71, 3.56, 10.23 MiB/s | 310, 1078, 298 ms |

`bun run bench -- <url> --window 8` and `--window 16` on `workers.dev` went on to 19.5 and 32.1 MiB/s, so that path is limited by the window, not the line.

On the Chennai path the round trip is a quarter as long, so a smaller window already fills the line, and a full 4 MiB queues in front of everything else. `bun run bench` through `pages.dev`, two runs each, alternating:

| Window | Throughput | A round trip during the transfer, p50 |
|---|---|---|
| 1 MiB | 3.73, 4.99 MiB/s | 223, 197 ms |
| 4 MiB | 3.32, 5.00 MiB/s | 890, 809 ms |

The window stays 4 MiB: it is a cap, and pairs far apart (a phone in India and a computer in Europe, 300 ms) need it. In the apps it is rarely what binds: a file stream keeps about two round trips' worth of its own rate in flight (`fineAck`) and the screen share about 0.4 s of video (`liveAck`), so on this line a tap during a file should wait about 0.25 s, not 0.9 (an estimate from those rules, not measured).

### 3. Devices connect through `pages.dev`

`apps/relay/front` is a Pages project whose one Function hands every request to the relay Worker through a service binding, in the same data center, with the device's `request.cf` intact. Devices connect to it instead of `workers.dev` and come in at Chennai (above). Sign-in still sends Google back to the `workers.dev` address, the one its OAuth client lists (`SIGN_IN_ORIGIN`).

`bun run bench`, the same Worker code behind each address, alternating, two rounds each. Setup times in ms, round trips at p50:

| | `workers.dev` (Paris, Madrid) | `pages.dev` (Chennai) |
|---|---|---|
| Phone open (TLS, WebSocket, `wait`) | 713, 746, 738, 750 | 399, 395, 375, 428 |
| Computer open to `peer` | 531, 618 | 107, 138 |
| The same after the phone waited 70 s | 630, 595 | 323, 352 |
| Handshake, 1.5 round trips | 490, 500, 495, 499 | 123, 128, 126, 204 |
| Session ready (computer open, then handshake) | 1021, 1119 | 233, 271 |
| The same after the phone waited 70 s | 1125, 1094 | 449, 557 |
| Round trip, 64 B | 319, 324, 335, 334 | 82, 86, 85, 86 |
| One-way, 100 B key presses | 160, 166, 165 | 41, 43, 42, 42 |
| 16 MiB transfer, 4 MiB window | 10.2, 10.4, 10.4 MiB/s | 4.6, 4.8, 4.8, 4.8 MiB/s |

The pieces of the new path, each measured alone: laptop to the Worker in Chennai and back 7.9 to 9.5 ms (an echo Worker), to a room in Singapore and back 42 to 44 ms (an echo room), and a round trip between two sockets in an otherwise empty room 85 to 87 ms. The relay adds nothing measurable on top.

Throughput is lower because this line's path to Chennai is narrower: Cloudflare's own speed test, which runs at Chennai, gets 4.5 to 5 MB/s with one connection or four, while the same line carried 32 MiB/s (about 270 Mbit/s) to Europe with a 16 MiB window. Another network may well do better. Even the slowest run, 3.3 MiB/s, is more than twice the screen share's top bit rate (12 Mbit/s).

### 4. The phone sends at once (no Nagle)

OkHttp, the phone's HTTP and WebSocket library, never turns off Nagle's algorithm, so after one small message the next waited until Cloudflare acked the first: a full round trip to the data center. The desktop's `ws` library already turns it off. Now the phone's relay client makes its sockets with TCP_NODELAY (`LinkRelay.http`).

A JVM test (not kept) sent 30 bursts of four 100-byte messages, 60 ms apart, from an OkHttp "phone" to an OkHttp "computer" through the relay, and timed each message's one-way delay. Three runs each, alternating, ms:

| | Nagle on (before) | TCP_NODELAY | `LinkRelay.http` (now) |
|---|---|---|---|
| `pages.dev`, p50 | 51.8, 52.9, 51.9 | 44.2, 44.4, 46.7 | 45.0, 44.7, 46.2 |
| `pages.dev`, p90 | 54.7, 55.0, 54.1 | 45.8, 46.0, 47.9 | 46.0, 45.4, 47.1 |
| `workers.dev`, p50 | 228.1, 231.1, 250.3 | 165.8, 174.5, 205.3 | 169.7, 164.4, 158.5 |
| `workers.dev`, p90 | 290.1, 292.1, 310.9 | 168.0, 177.6, 207.9 | 170.8, 165.9, 161.3 |

The cost was up to one round trip to the data center for the later messages of a burst: about 8 ms through Chennai, 45 to 120 ms through Europe.

### 5. The relay starts at once away from home

A dial tries the USB cable, then the same Wi-Fi, then Tailscale, then the relay, each a little after the one before (`RACE_TIMING` in `apps/desktop/src/main/link.ts`). Away from home, where no saved Wi-Fi address can be the phone, Tailscale already started at once; the relay still waited 1.5 s. Now it also starts at once when there is no Tailscale address to go first. With one, it still gives Tailscale its 1.5 s, since a direct Tailscale path is faster than any relay.

## The call replaced the room record

The computer's dial used to read the phone's region from Workers KV before it could pick the room: 1 to 3 ms while the data center had the record cached, 176 to 266 ms after that, so a typical dial took 449 to 557 ms to the end of the handshake, about 200 ms of it that read. There is no record now. The computer opens the room in its own region, the room's `wait` names the region, and the computer calls the phone there on its account connection ([companion-protocol-relay.md](companion-protocol-relay.md), "Your devices"). Nothing waits in a room any more, so the phone's join is part of every dial.

Five runs of `bench.ts` through a copy of the relay behind its own `pages.dev` front, from the same Bengaluru line, both devices already on their account connections, ms:

| | Median | Range |
|---|---|---|
| Computer opens the room, gets `wait` | 366 | 354 to 408 |
| Until both have `peer` (the call and the phone's join included) | 537 | 483 to 567 |
| Handshake | 136 | 130 to 161 |
| Session ready | 698 | 613 to 714 |

About 150 ms slower than the old typical dial, in exchange for one connection per device instead of one per paired computer and a parked one on each computer. A computer that keeps the room's connection open between dials would cut the 366 ms, but would bring back a connection per pair.

## Running it again

| What | Where | Command |
|---|---|---|
| Encryption | `apps/desktop` | `bun bench/noise-bench.ts` |
| Setup, round trips, typing, throughput | `apps/relay` | `RELAY_SECRET=... bun run bench -- <relay url> [--runs 3] [--window 4]` (or `RELAY_TOKEN=<a signed-in token>`) |
| The relay's rules, then round trips and throughput | `apps/relay` | `RELAY_SECRET=... bun run smoke -- <relay url>`, with `--windows` to compare window sizes |
| Which data center you reach | anywhere | `curl <relay url>/v1/where` |
