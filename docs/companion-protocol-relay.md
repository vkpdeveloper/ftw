# CalmOS companion protocol: the relay

The relay is the fourth route between a phone and a computer, after the USB cable, the same Wi-Fi and Tailscale. It works anywhere both have internet, with nothing to set up but signing in with Google on both. The overview of every route is [protocol.md](protocol.md); this file is the relay's own detail. The relay itself lives in `apps/relay` (a Cloudflare Worker).

The one rule that makes everything else simple: **the relay carries the same bytes a TCP connection would.** The phone and the computer run the same Noise_XX handshake, the same framing and the same messages as on Wi-Fi ([companion-protocol.md](companion-protocol.md)). The relay only forwards ciphertext between two WebSockets. It cannot read, change or forge a message: it never has a key, and a changed byte fails AES-GCM on the other side, which closes the session.

## What the relay sees and what it does not

| Sees | Never sees |
|---|---|
| A random account id (an HMAC of the Google account id, made with the relay's own secret) | The Google account id itself, after sign-in |
| The email address, once, while signing in (it is handed to the app and not kept) | Any message, file, notification or picture |
| Each signed-in device's name, kind (phone or computer), platform and static public key, while it is connected | Any private key or session key |
| A room id (a hash of the two devices' public keys) | What the bytes in a room are |
| When each side connects, from which IP address, and how many bytes go each way | |

Nothing is stored. The list of a person's devices is their open account connections (Your devices, below), held only while they are open.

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

## Your devices: the account connection

Every signed-in device keeps **one** connection to its account on the relay, whatever the number of devices it is paired with. Through it each device sees every other device signed in with the same Google account, and the relay passes two short signals between them: a computer's **call** (come to our room) and a phone's **pair** (pair with me). It is how a computer reaches its phone over the relay, and how two devices pair from anywhere ([Pairing over the relay](#pairing-over-the-relay)).

```
GET /v1/account?key=<64 hex>&role=phone|computer&platform=<platform>&name=<name>
Upgrade: websocket
Authorization: Bearer <token>
```

- `key` is the device's static public key, lowercase hex. It is the device's identity on every route: a device is the same device on the USB cable, the same Wi-Fi, Tailscale and the relay because each connection proves this key in the Noise handshake.
- `platform` is `android`, `macos`, `linux` or `windows` (lowercase letters, at most 16). `name` is the device's name as it shows it (percent-encoded; control characters are dropped and it is cut to 64 characters).

| Answer | Meaning |
|---|---|
| `101` | Connected. |
| `400` | A parameter is missing or not valid. |
| `401` | No token, a bad one, or an expired one. |
| `426` | Not a WebSocket upgrade. |
| `429` | 32 devices on this account are connected already. |
| `503` | The relay is not set up. |

A new connection with the same `key` replaces the one already there, which is closed with `4001`.

**From the relay** (text, JSON):

- `{"t":"devices","devices":[{"key","name","platform","role","since"}]}`: every device on the account connected now, this one included. Sent when the connection opens, and to every device whenever one connects, reconnects or leaves. `since` is when that device's connection opened (Unix ms), so a device whose `since` changed has just come back (a new network, a wake).
- `{"t":"call","from":"<computer key>","region":"<region>","pair":true}` (to a phone; `pair` only when pairing): that computer is in the pair's room in `region` and waits for this phone.
- `{"t":"pair","from":"<phone key>"}` (to a computer): that phone asks to pair.

**To the relay:**

- `{"t":"call","to":"<phone key>","region":"<region>"}`, or with `"pair":true`, from a computer only.
- `{"t":"pair","to":"<computer key>"}`, from a phone only.

The relay hands each signal to the connection on the account with that key, if its role is the other one, with `to` replaced by `from` (the sender's key as it connected). Anything else (another `t`, a call from a phone, a pair from a computer, a key or region that is not valid, a text over 256 characters, binary) is dropped. Signals are not kept: one sent to a device that is not connected is lost.

**Keepalive and reconnecting.** WebSocket pings: the phone every 3 minutes (so a mobile network's NAT keeps the connection), the computer every 30 s. No pong by the next ping counts the connection as gone. A device reconnects at once on a change of network or a wake, and when the connection had lasted a minute; after a failure it waits 2 s, doubling, at most 5 minutes. A device that left without closing (it lost its network, or slept) can stay in the list until it reconnects or Cloudflare notices; a call or pair sent to it then goes unanswered.

**When.** The phone holds it while Settings > Computers is on and the relay is signed in, paired computers or not. The computer holds it while signed in.

## Rooms

A room is one phone and one computer. Both work out its id from the two static public keys, so they need nothing else to find each other:

```
room = lowercase hex( SHA-256( ASCII "calmos-relay-room-v1" || phone static public key || computer static public key )[0..16] )
```

Test vector: phone key = bytes `00 01 ... 1f`, computer key = bytes `20 21 ... 3f` gives room `37188e4b8c1a4041eee79d6010b1ab43`.

A phone paired with three computers has three rooms. Two devices that are not paired yet meet in the same room to pair: each knows the other's key from the account's device list.

## Connecting

```
GET /v1/connect?room=<32 hex>&role=phone|computer&region=<region>
Upgrade: websocket
Authorization: Bearer <token>
```

The computer always opens the room first, without `region`, and the room goes in its own region (Regions, below). The relay says which in its first message, `{"t":"wait","region":"apac-se"}`, and the computer sends that region to the phone in its `call`. The phone then connects with `role=phone&region=<that region>`, so both reach the same room. A connection without `region` goes in its own device's region (as apps before the account connection did).

| Answer | Meaning |
|---|---|
| `101` | In the room. |
| `400` | `room`, `role` or `region` is not valid. |
| `401` | No token, a bad one, or an expired one. Refresh or sign in again. |
| `426` | Not a WebSocket upgrade. |
| `503` | The relay is not set up (no secret). |

Each room holds at most one `phone` and one `computer` connection. A new connection replaces the one already there in its role, which is closed with `4001`.

### Messages

- **Binary messages** are the companion byte stream, exactly as on TCP: 2-byte length, Noise message, again and again. A binary message may hold several frames or part of one; boundaries mean nothing, and the receiver joins them in order. The relay forwards every binary message to the other side, unchanged and in order. Keep each under 64 KiB so the relay can pass it on while the next arrives; the relay accepts up to 1 MiB and closes with `1009` above that.
- **Text messages** are JSON.
  - From the relay, `{"t":"wait","region":"<region>"}`: in the room, the other side is not.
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

Each device holds one account connection and nothing else while idle. A room connection exists only while a computer is reaching its phone, and for the session that follows.

### Computer: calls

- **Last route.** In the dial race (see Paths in [companion-protocol.md](companion-protocol.md)) the relay is tried only while the phone is in the account's device list. It starts 1.5 s after Tailscale does (2.5 s into the race at home; 1.5 s away from home, where Tailscale starts at once), or at once when every other route failed, or away from home with no Tailscale address to try. The computer opens the room (6 s to connect, since TLS to a far data center can take over a second), sends `call` with the region from `wait` on its account connection, and waits up to 8 s for `peer` while the phone connects. Then it runs the Noise initiator as on any address, and the first route whose handshake claims the session wins, as always.
- **When the phone comes online.** A paired phone with no session that appears in the device list, or whose `since` changes, is dialed at once (every route, as after a change of network). So a phone that comes back is reached within a dial, with no connection waiting for it.
- **Moves.** A relay session moves to the USB cable, the same Wi-Fi or Tailscale as soon as the phone is found there, under the same rules as a Tailscale session moving to the same Wi-Fi (a busy session waits; see Paths). The relay is never a move's target.
- The session shows as **Relay** wherever the computer shows the route.

### Phone: answers

- On a `call` from a paired computer, the phone connects to that room with `role=phone` and the call's `region`, once: a call while it is still connecting for that computer is ignored. On `peer`, it runs the Noise responder exactly as for an accepted TCP connection (same 15 s handshake limit, same pair-or-connect gate). It closes the session if the computer's key is not the one the room belongs to, and leaves a room that shows no `peer` within 15 s.
- A call from a computer it is not paired with is ignored unless it carries `pair` (below).
- A call for a computer it has a session with is answered too: the computer calls only when it has no session, so the phone's is already dead.
- The session shows as **Relay** wherever the phone shows the route.

### In `hello`

Both sides add `relay: "<account id>"` to `hello` while signed in to the relay (left out otherwise). A computer whose phone says a different account id shows **Your phone is signed in to the relay with another Google account**. Older peers ignore it.

## Pairing over the relay

Two devices signed in with the same Google account pair from anywhere, with no page open on either: the person taps Pair on one, and the other asks.

**From the computer.** Add a phone lists every phone in the account's device list (with its other routes, if found there too). Pair opens the pair's room and sends `call` with `pair: true`.

1. The phone opens a pairing window for that computer alone (2 minutes) and connects to the room.
2. Its msg 2 says `"pairing": true`. The computer sends `mode:"pair"`, and both compute the 6-digit code as in code pairing ([companion-protocol.md](companion-protocol.md)).
3. The phone asks "Pair with <computer>?" with the code, over whatever is on screen: straight away where Android lets a background app open a screen, otherwise as a notification to tap. A locked phone asks to be unlocked first.
4. Pair sends `pair.ok` exactly as in code pairing; Deny sends `pair.no`. The computer shows the code and waits, as in code pairing.

**From the phone.** Settings > Computers lists every computer in the account's device list it is not paired with. Pair sends `pair` to that computer.

1. The phone opens a pairing window for that computer alone (2 minutes), with the computer confirming.
2. The computer opens the room and sends `call` with `pair: true`; the phone connects.
3. The phone's msg 2 says `"pairing": true, "confirm": "computer"`. The computer brings CalmOS forward (with a system notification while its window is hidden) and asks "Pair with <phone>?" with the code.
4. The computer confirms as in QR pairing: its `pair.ok` first, then the phone stores the computer and answers with its own `pair.ok`. The phone shows the code and waits, with no Pair button of its own.

Rules:

- The phone's msg 2 decides who confirms: `"confirm": "computer"` means the computer asks the person; without it, the phone does. A computer pairing on its own (it sent `call` with `pair`) and finding `confirm: "computer"` (the phone asked at the same moment) asks the person too.
- The phone takes `mode:"pair"` over the relay only from the computer its window is for (the room is theirs, and the key in the handshake must match), and only while that window is open. Over the cable, the Wi-Fi or Tailscale, pairing still needs Pair a computer open on the phone.
- The computer pairs only phones in the account's device list, and the handshake must prove that phone's key.
- A computer that is already pairing ignores another phone's `pair`; that phone's window runs out.
- The code is what shows that the two screens talk to each other and not to someone in between: the keys came from the relay's list. As with code pairing on the Wi-Fi, six digits make that very hard to fake, not impossible, so pair only when you started it.

Once paired, the two are the same pair on every route: the computer dials the phone on the cable, the Wi-Fi, Tailscale and the relay alike, and keeps the fastest that answers.

## What works over the relay

Everything works as over Tailscale, pairing included (above), with one exception kept on purpose: **Unlock with phone** answers only over the USB cable or the same Wi-Fi ([companion-protocol-unlock.md](companion-protocol-unlock.md)), so the phone refuses `unlock.ask` over the relay and the computer never sends it there. The relay adds tens of milliseconds each way (from India about 85 ms a round trip, since the nearest room is in Singapore: see Speed and cost below), so the screen share and the phone as a mic or headset work but feel slower than on Wi-Fi; the screen share's own back-pressure (`fineAck`, `liveAck`, `adaptiveBitrate`) keeps it smooth on a slower link, as on Tailscale.

## Regions: how the nearest relay is picked

There are two hops: device to Cloudflare, and Cloudflare to the room.

1. **Device to Cloudflare** is chosen by anycast and the device's network. Nothing to pick but the address: Cloudflare serves `workers.dev` and `pages.dev` from different address pools, and in December 2026 Airtel and Jio reached `workers.dev`'s in Paris or Madrid and `calmos-relay.pages.dev`'s in Chennai (`MAA`) or another Indian data center, which is why devices use the `pages.dev` address. Which pool a Pages project gets is Cloudflare's choice and not documented: another project made the same way got `workers.dev`-like addresses. `curl https://calmos-relay.pages.dev/v1/where` shows where a device comes in.
2. **The room** is a Durable Object, which lives in one data center. Only some of Cloudflare's data centers host Durable Objects (none in India today; Singapore is the nearest). The relay puts each room in the **region of the data center the computer's connection came in at** (`request.cf.colo`, looked up in `apps/relay/src/colos.ts`, made from Cloudflare's list of data centers), as one of Cloudflare's location hints: `wnam`, `enam`, `sam`, `weur`, `eeur`, `apac-ne`, `apac-se`, `oc`, `afr`, `me`. Chennai, Bengaluru, Mumbai and Southeast Asia are `apac-se`, which today means Singapore; Paris is `weur`. A data center missing from the list falls back to where the computer is (`continent`, `country`, `longitude`). The phone follows: the computer's `call` names the region.

Why the computer's data center: the room should be on the path the bytes already take, and the data center a connection comes in at is where its path enters Cloudflare. Near either end is as good as it gets, the computer always opens the room first, and naming the region in the call means nothing has to be stored. When both come in at the same region (the usual case), the room is close to both.

The account's own object (Your devices) goes wherever Cloudflare first creates it, usually near the first device that signed in; it only carries the short signals, never a session's bytes.

## Speed and cost

- The relay never parses or copies what it forwards: each message goes straight from one WebSocket to the other.
- Both apps send each message as it is written (TCP_NODELAY), so a quick reply and the event after it are not held for a round trip to Cloudflare.
- Acks are one short text message per 128 KiB, under 0.1% of the traffic.
- An idle connection costs nothing: rooms and accounts sleep (Durable Object hibernation), pings are answered without waking them, and the relay's own messages to devices are free. What Cloudflare bills is a connection opening and a message arriving.
- Each device holds one account connection while idle, whatever the number of devices it is paired with, and nothing waits in a room.
- Encryption costs nothing next to the network: see [protocol.md](protocol.md#encryption).

Measured from Bengaluru (Indian broadband, December 2026). The details, the speed-ups and how to run them again are in [relay-benchmarks.md](relay-benchmarks.md).

| | |
|---|---|
| Device to its Cloudflare data center | `MAA` (Chennai): 8 to 10 ms round trip |
| On to a room in `apac-se` (Singapore) and back | 42 to 44 ms in all |
| Computer to phone and back through the relay, 64-byte messages | p50 82 to 86 ms |
| Computer dials until the session is ready: opens the room, calls the phone, the phone joins, handshake | 0.61 to 0.71 s |
| One transfer through the relay | 3.3 to 5 MiB/s (this line's path to Chennai) |
| The same Wi-Fi, for comparison | best 3 to 6 ms |
| Tailscale (direct), for comparison | best 5 to 7 ms |

A round trip crosses the device to Singapore path twice, so about 85 ms is as quick as a relay can be from India while no Indian data center hosts Durable Objects. The same relay through `workers.dev` took 320 to 335 ms.

## Testing

`apps/relay`: `bun test` for the pure parts (tokens, sealing, PKCE, regions, room ids), `bun run dev` for a local relay (`wrangler dev`), `bun run smoke -- <url>` to run a phone and a computer through a relay: every rule above that the relay enforces (the account connection and its signals included), then round trips and throughput (`--windows` compares ack window sizes), and `bun run bench -- <url>` to time setup, round trips, typing and a transfer, for comparing two relays.
