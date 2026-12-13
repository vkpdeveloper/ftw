# AI agents

CalmOS on the computer runs a small MCP server, so an AI agent on that computer can use the paired phone: read its screen, tap, type, scroll and open apps, and work with notifications, texts, calls, contacts, files, photos, music, volume, Do not disturb, the clipboard and links.

It is off until you turn it on, on both sides, and every agent gets its own key.

## Turn it on

1. On the computer: Settings > AI agents > Let AI agents use your phone.
2. On the phone (full build of CalmOS): Settings > Computers > (this computer) > AI agents, and Control from computers.
3. On the computer: Settings > AI agents > Add an agent. Give it a name; the phone shows that name while the agent works and when it asks for your OK. CalmOS makes a key and shows the setup below once. Only a hash of the key is kept, so copy it then.

The server listens at `http://127.0.0.1:47813/mcp` on this computer only.

## Setup

Replace `<TOKEN>` with the key from Add an agent.

Claude Code:

```sh
claude mcp add --transport http calmos http://127.0.0.1:47813/mcp --header "Authorization: Bearer <TOKEN>"
```

Codex, in `~/.codex/config.toml`:

```toml
[mcp_servers.calmos]
url = "http://127.0.0.1:47813/mcp"
http_headers = { "Authorization" = "Bearer <TOKEN>" }
```

Any MCP client that speaks Streamable HTTP (JSON):

```json
{"mcpServers":{"calmos":{"type":"http","url":"http://127.0.0.1:47813/mcp","headers":{"Authorization":"Bearer <TOKEN>"}}}}
```

## Tools

The screen loop, which is what most tasks use:

| Tool | What it does |
| --- | --- |
| `read_screen` | Lists the screen, one element per line: `[12] Button "Send" id=send_btn @540,2210 click`. The number is how the agent points at it, `@x,y` its center in screen pixels. Indented by nesting. |
| `tap`, `long_press` | By element number (best), by text, or by x and y. |
| `type_text`, `clear_text` | Into the focused field or an element; `submit` presses the keyboard's action key. |
| `scroll`, `swipe` | Scroll a list by direction, or drag between two points. |
| `press_key`, `navigate` | Keys in the focused field; back, home, recents, notifications, quick settings. |
| `open_app` | By name or package name. |
| `wait`, `find` | Wait for something to load (optionally until some text shows); list only the elements that hold some words. |
| `screenshot` | A JPEG of the screen, for games, maps, pictures and canvases where the element list says little. `tap` and `swipe` take `coords: "screenshot"` to use its pixels. |

Every action waits for the screen to settle and returns the new screen, so the agent reads, acts and reads again in one round trip.

Everything else: `phone_status`, `list_apps`, `list_notifications`, `open_notification`, `dismiss_notification`, `reply_notification`, `notification_action`, `list_text_threads`, `read_text_thread`, `send_text`, `call`, `answer_call`, `decline_call`, `call_log`, `search_contacts`, `list_files`, `search_files`, `recent_photos`, `get_photo`, `media_control`, `set_volume`, `set_dnd`, `ring_phone`, `set_clipboard`, `open_link`. Each needs the matching switch for this computer under Settings > Computers on the phone; when one is off, the tool says which.

## Safety

- Off by default: the switch on the computer, AI agents for this computer on the phone, and a key per agent. Removing an agent in Settings stops its key at once.
- The server listens on 127.0.0.1 only, answers only requests addressed to 127.0.0.1 or localhost, and turns away any request that comes from a web page.
- While an agent works, the phone shows a notification naming it, with Stop. Stop cuts that computer's agents off; they get back in only if you allow it on the phone.
- Sending, posting, buying, paying and the like wait for your OK on the phone, for up to a minute; no answer means no. Sending a text, calling, replying to a notification and pressing a notification's buttons ask the same way.
- Payment and banking apps, and apps behind App lock, are off-limits: no reading, no screenshots, no actions. Password fields are never read or typed.
- A locked phone or a screen that is off is refused until you unlock it.

## Protocol

JSON-RPC 2.0 over `POST /mcp` with JSON replies (no server-sent events): `initialize`, `ping`, `tools/list`, `tools/call`, notifications and batches. The desktop turns each tool into the phone's `agent.*` requests (`agent.start`, `agent.screen`, `agent.act`, `agent.open`, `agent.screenshot`, `agent.ask`, `agent.end`) or into the link's existing requests. The code is in `apps/desktop/src/main/mcp`.
