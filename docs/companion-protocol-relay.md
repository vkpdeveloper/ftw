# CalmOS companion protocol: the relay

The relay is the fourth route between a phone and a computer, after the USB cable, the same Wi-Fi and Tailscale. It works anywhere both have internet, with nothing to set up but signing in with Google on both. The overview of every route is [protocol.md](protocol.md); this file is the relay's own detail. The relay itself lives in `apps/relay` (a Cloudflare Worker).

The one rule that makes everything else simple: **the relay carries the same bytes a TCP connection would.** The phone and the computer run the same Noise_XX handshake, the same framing and the same messages as on Wi-Fi ([companion-protocol.md](companion-protocol.md)). The relay only forwards ciphertext between two WebSockets. It cannot read, change or forge a message: it never has a key, and a changed byte fails AES-GCM on the other side, which closes the session.

## What the relay sees and what it does not

| Sees | Never sees |
|---|---|
| A random account id (an HMAC of the Google account id, made with the relay's own secret) | The Google account id itself, after sign-in |
| The email address, once, while signing in (it is handed to the app and not kept) | Any message, file, notification, picture or key |
| A room id (a hash of the two devices' public keys) | The public keys themselves |
| When each side connects, from which IP address, and how many bytes go each way | What the bytes are |

Nothing is stored but one small record per room: the region the phone last listened in (below). No database of accounts, devices or sessions exists.

## Base URL

`https://calmos-relay.pages.dev` (`RELAY_URL` in each app; the desktop also takes `CALMOS_RELAY_URL` from the environment, for testing against `wrangler dev`). It is one address for the whole world: Cloudflare's anycast sends each device to a Cloudflare data center, where the TLS and WebSocket end. Usually that is the nearest one, but not always: see Regions.

The relay is a Worker (`apps/relay`), and this address is a Pages project in front of it (`apps/relay/front`) that hands every request to the Worker in the same data center. The Worker's own address, `https://calmos-relay.vaibhavpathak9984.workers.dev`, answers the same, but Indian networks reach it in Europe (Regions). Google's sign-in comes back to the Worker's address, the one its OAuth client lists.

## Signing in with Google

Both apps sign in the same way, through the relay, with PKCE (RFC 7636). The Google client secret stays on the relay; the apps hold none.

1. The app makes a random `verifier` (32 random bytes, base64url, no padding) and `challenge` = base64url(SHA-256(ASCII verifier)), and a random `state`.
2. It opens the system browser at `GET /v1/auth/start?redirect_uri=<uri>&code_challenge=<challenge>&state=<state>`.
   - `redirect_uri` is `calmos://relay-auth` on the phone, and `http://127.0.0.1:<port>/relay-auth` on the computer, where the app listens on that port for this one sign-in. Nothing else is accepted.
3. The relay seals `{redirect_uri, challenge, state}` for 10 minutes and sends the browser to Google (`scope=openid email`, `prompt=select_account`).
4. Google sends the browser back to `GET /v1/auth/callback`. The relay trades Google's code for an ID token over TLS (OpenID Connect Core 3.1.3.7: an ID token from the token endpoint over TLS needs no signature check), checks `iss`, `aud` and `exp`, and turns the Google `sub` into the account id. It then sends the browser to `redirect_uri?code=<code>&state=<state>`: a redirect for the computer, a page with an **Open CalmOS** button (and an automatic open) for the phone. `code` is sealed, holds the account id, the email and the challenge, and lasts 2 minutes. If the person cancelled at Google, the browser goes to `redirect_uri?error=<error>&state=<state>`.
5. The app checks `state`, then sends `POST /v1/auth/token` with JSON `{"code","verifier"}`. The relay checks the challenge and answers `{"token","expiresAt","account":{"id","email"}}`. `expiresAt` is Unix ms.

A code caught by another app on the way back (a custom scheme can be claimed by anyone) is useless without the verifier, which never left the app.

`token` is the relay's own: `base64url(payload) "." base64url(HMAC-SHA256)`, payload `{"v":1,"a":"<account id>","x":<expiry, unix seconds>}`. It lasts 30 days. An app refreshes it with `POST /v1/auth/refresh` and `Authorization: Bearer <token>` (answer `{"token","expiresAt"}`) once it has less than 10 days left, checked when the app starts and once a day. A `401` from any call means sign in again. Signing out just forgets the token.

The token is a secret: the phone keeps it out of backups, the computer keeps it encrypted with `safeStorage`. It only lets a device into its own account's rooms; it does not open anything, since every byte in a room is end-to-end encrypted.

Test vector (RFC 7636): verifier `dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk` gives challenge `E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM`.

**Both devices must sign in with the same Google account.** Rooms are per account, so a phone and a computer on two different accounts never meet. Each says its account id in `hello` (`relay`, below), so the other can tell the person.

## Rooms

A room is one paired phone and one paired computer. Both work out its id from the two static public keys they swapped when pairing, so they need nothing else to find each other:

```
room = lowercase hex( SHA-256( ASCII "calmos-relay-room-v1" || phone static public key || computer static public key )[0..16] )
```

Test vector: phone key = bytes `00 01 ... 1f`, computer key = bytes `20 21 ... 3f` gives room `37188e4b8c1a4041eee79d6010b1ab43`.

A phone paired with three computers has three rooms. Pairing never happens over the relay: the room id needs both keys, which only exist after pairing (on the same Wi-Fi, by code or QR).

## Connecting

```
GET /v1/connect?room=<32 hex>&role=phone|computer
Upgrade: websocket
Authorization: Bearer <token>
```

| Answer | Meaning |
|---|---|
| `101` | In the room. |
| `400` | `room` or `role` is not valid. |
| `401` | No token, a bad one, or an expired one. Refresh or sign in again. |
| `426` | Not a WebSocket upgrade. |
| `503` | The relay is not set up (no secret). |

Each room holds at most one `phone` and one `computer` connection. A new connection replaces the one already there in its role, which is closed with `4001`.

### Messages

- **Binary messages** are the companion byte stream, exactly as on TCP: 2-byte length, Noise message, again and again. A binary message may hold several frames or part of one; boundaries mean nothing, and the receiver joins them in order. The relay forwards every binary message to the other side, unchanged and in order. Keep each under 64 KiB so the relay can pass it on while the next arrives; the relay accepts up to 1 MiB and closes with `1009` above that.
- **Text messages** are JSON.
  - From the relay, `{"t":"wait"}`: in the room, the other side is not.
  - From the relay, `{"t":"peer"}`: the other side is here. The session starts now. The computer sends Noise msg 1; the phone waits for it.
  - From the other device, `{"t":"ack","n":<bytes>}` (below). The relay passes a device's text on unchanged, up to 256 characters, and drops anything longer.
  Anything sent before `peer` is dropped.
- **Keepalive** is WebSocket ping frames. Cloudflare answers them without waking the room, so a waiting connection costs nothing.

### Acks: at most 4 MiB in flight

TCP's back-pressure ends at the relay, and the relay cannot tell how fast the other side reads, so each side paces itself:

- Each side counts the bytes of binary messages it has received since `peer`. Whenever that count is at least 128 KiB (131072) past the last ack it sent, it sends `{"t":"ack","n":<count>}`. A side may count only what its app has read so far (the phone does), which also holds the sender back while the app is busy.
- Each side keeps at most **4 MiB** (4194304 bytes) sent and not yet acked, and holds the rest until an ack comes. Held bytes count as the connection's unsent bytes, exactly as a full TCP socket buffer would, so what the apps already do when a socket backs up (the screen share skipping frames, a file waiting) works unchanged.

So no more than 4 MiB ever waits for a slow reader. The window caps the speed at one window per round trip: about 40 MB/s at the 85 ms a relay round trip takes from India, about 13 MB/s at 300 ms (a phone and a computer on different continents). A smaller window starves a long path (on one of 300 to 550 ms, 1 MiB moved 1.4 MiB/s and 4 MiB moved 5 to 7 MiB/s; see [relay-benchmarks.md](relay-benchmarks.md)), and a tap or a key press is not held back by it: the apps' own pacing (`fineAck` for streams, `liveAck` for the screen share) keeps far less than a window in flight on a busy link, as on TCP, whose buffers are about as big.

### Closing

One WebSocket is one session, like one TCP connection.

| Code | From | Meaning |
|---|---|---|
| `1000` | either device | Done (unpair, a move to a better route, Computers turned off). |
| `4000` | relay | The other side's connection ended, so this session is over. |
| `4001` | relay | A newer connection took this role in the room. |
| `1009` | relay | A message over 1 MiB. |

When either side's connection ends for any reason, the relay closes the other with `4000`. A replaced connection ends its session too (its Noise keys go with it), so its partner gets `4000` and dials again.

## What each side does

### Phone: listens

The phone listens in a room while **all** of these hold: Settings > Computers is on, the relay is signed in, and that computer has no session right now (by any route). So a phone on the same Wi-Fi as its computer holds no relay connection at all.

- One connection per such computer, with `role=phone`. On `peer`, it runs the Noise responder on it exactly as for an accepted TCP connection (same 15 s handshake limit, same pair-or-connect gate; pairing is refused over the relay). It closes the session if the computer's key is not the one the room belongs to.
- When the connection closes: if that computer now has a session another way, it stops; otherwise it opens a new one at once when the last one reached `peer` or lasted at least a minute, and after a backoff otherwise (2 s, doubling, at most 5 minutes). It opens again at once when the phone's network changes.
- When a session with that computer starts on another route, an idle listener (still at `wait`) is closed.
- It pings every 3 minutes while waiting, so a mobile network's NAT keeps the connection, and counts the connection as gone if no pong comes back by the next ping.
- The session shows as **Relay** wherever the phone shows the route.

### Computer: dials and waits

- **Last route.** In the dial race (see Paths in [companion-protocol.md](companion-protocol.md)) the relay starts 1.5 s after Tailscale does (2.5 s into the race at home; 1.5 s away from home, where Tailscale starts at once), or at once when every other route failed, or away from home with no Tailscale address to try. It opens the WebSocket (6 s to connect, since TLS to a far data center can take over a second) and waits up to 6 s for `peer`, since the phone may be just reopening its listener. Then it runs the Noise initiator as on any address, and the first route whose handshake claims the session wins, as always.
- **Waiting in the room.** After a dial that found nothing, while signed in, the computer keeps one connection waiting in the phone's room. When the phone comes online and listens, both get `peer` at once, so the phone is back within a round trip, with no polling. The waiting connection is closed when a dial starts (the dial opens its own), and opened again every 10 minutes (to follow a phone that moved to another region), on a change of network, and after it closes (backoff 2 s, doubling, at most 5 minutes, on failures). It pings every 30 s.
- **Moves.** A relay session moves to the USB cable, the same Wi-Fi or Tailscale as soon as the phone is found there, under the same rules as a Tailscale session moving to the same Wi-Fi (a busy session waits; see Paths). The relay is never a move's target.
- The session shows as **Relay** wherever the computer shows the route.

### In `hello`

Both sides add `relay: "<account id>"` to `hello` while signed in to the relay (left out otherwise). A computer whose phone says a different account id shows **Your phone is signed in to the relay with another Google account**. Older peers ignore it.

## What works over the relay

Everything works as over Tailscale, with one exception kept on purpose: **Unlock with phone** answers only over the USB cable or the same Wi-Fi ([companion-protocol-unlock.md](companion-protocol-unlock.md)), so the phone refuses `unlock.ask` over the relay and the computer never sends it there. The relay adds tens of milliseconds each way (from India about 85 ms a round trip, since the nearest room is in Singapore: see Speed and cost below), so the screen share and the phone as a mic or headset work but feel slower than on Wi-Fi; the screen share's own back-pressure (`fineAck`, `liveAck`, `adaptiveBitrate`) keeps it smooth on a slower link, as on Tailscale.

## Regions: how the nearest relay is picked

There are two hops: device to Cloudflare, and Cloudflare to the room.

1. **Device to Cloudflare** is chosen by anycast and the device's network. Nothing to pick but the address: Cloudflare serves `workers.dev` and `pages.dev` from different address pools, and in December 2026 Airtel and Jio reached `workers.dev`'s in Paris or Madrid and `calmos-relay.pages.dev`'s in Chennai (`MAA`) or another Indian data center, which is why devices use the `pages.dev` address. Which pool a Pages project gets is Cloudflare's choice and not documented: another project made the same way got `workers.dev`-like addresses. `curl https://calmos-relay.pages.dev/v1/where` shows where a device comes in.
2. **The room** is a Durable Object, which lives in one data center. Only some of Cloudflare's data centers host Durable Objects (none in India today; Singapore is the nearest). The relay puts each room in the **region of the data center the phone's connection came in at** (`request.cf.colo`, looked up in `apps/relay/src/colos.ts`, made from Cloudflare's list of data centers), as one of Cloudflare's location hints: `wnam`, `enam`, `sam`, `weur`, `eeur`, `apac-ne`, `apac-se`, `oc`, `afr`, `me`. Chennai, Bengaluru, Mumbai and Southeast Asia are `apac-se`, which today means Singapore; Paris is `weur`. A data center missing from the list falls back to where the phone is (`continent`, `country`, `longitude`).
   - The phone's listen records its region for the room (one small record in Workers KV, written only when it changes).
   - The computer's dial reads that record and goes to the same room. With no record yet, it uses its own region.
   - A phone that travels to another region listens in a new room there and updates the record. The computer finds it on its next dial, or within 10 minutes while waiting in the old room. KV can take up to a minute to show the change everywhere; a dial in that minute finds an empty room and retries.

Why the phone's data center: the room should be on the path the bytes already take, and the data center a connection comes in at is where its path enters Cloudflare, wherever the device is. Near either end is as good as it gets, and the phone is the one that moves. When both come in at the same region (the usual case), the room is close to both.

## Speed and cost

- The relay never parses or copies what it forwards: each message goes straight from one WebSocket to the other.
- Both apps send each message as it is written (TCP_NODELAY), so a quick reply and the event after it are not held for a round trip to Cloudflare.
- Acks are one short text message per 128 KiB, under 0.1% of the traffic.
- A waiting room sleeps (Durable Object hibernation): no CPU, no charge, and pings are answered without waking it.
- Encryption costs nothing next to the network: see [protocol.md](protocol.md#encryption).

Measured from Bengaluru (Indian broadband, December 2026). The details, the speed-ups and how to run them again are in [relay-benchmarks.md](relay-benchmarks.md).

| | |
|---|---|
| Device to its Cloudflare data center | `MAA` (Chennai): 8 to 10 ms round trip |
| On to a room in `apac-se` (Singapore) and back | 42 to 44 ms in all |
| Computer to phone and back through the relay, 64-byte messages | p50 82 to 86 ms |
| Computer dials until the session is ready | 0.45 to 0.56 s |
| One transfer through the relay | 3.3 to 5 MiB/s (this line's path to Chennai) |
| The same Wi-Fi, for comparison | best 3 to 6 ms |
| Tailscale (direct), for comparison | best 5 to 7 ms |

A round trip crosses the device to Singapore path twice, so about 85 ms is as quick as a relay can be from India while no Indian data center hosts Durable Objects. The same relay through `workers.dev` took 320 to 335 ms.

## Testing

`apps/relay`: `bun test` for the pure parts (tokens, sealing, PKCE, regions, room ids), `bun run dev` for a local relay (`wrangler dev`), `bun run smoke -- <url>` to run a phone and a computer through a relay: every rule above that the relay enforces, then round trips and throughput (`--windows` compares ack window sizes), and `bun run bench -- <url>` to time setup, round trips, typing and a transfer, for comparing two relays.
