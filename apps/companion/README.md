# CalmOS for the computer, native

The CalmOS companion as one Rust program, drawn by [Rune](https://github.com/anomalyco/rune) instead of Electron.
The look is new. The features, words and saved files are those of `apps/desktop`: when the two do something
different, `apps/desktop` is right.

## Run

```sh
cargo run -p calm-app
```

A run from a checkout is called CalmOS Dev and keeps a profile of its own. `CALMOS_USER_DATA=<folder>` picks another.
Built with `CALMOS_VERSION` set, it is the installed app and opens the Electron app's profile.

Without a phone, start the fake one and connect to it:

```sh
cd ../desktop && bun scripts/fake-phone.ts --host 127.0.0.1
CALMOS_EXTRA_PHONES="Fake Pixel@127.0.0.1:47811" cargo run -p calm-app
```

`scripts/package.sh <version>` packs a release for the computer it runs on. `.github/workflows/companion-package.yml`
does that for all three, with installers and update files that replace the Electron app in place.

## Test

```sh
cargo fmt --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
cargo test --workspace -- --ignored
```

The last line runs the native app against the TypeScript one, and writes pictures to look at. It needs bun, and
`bun install` in `apps/desktop`. Tests of the phone screen's video skip themselves without ffmpeg.

## Pictures

```sh
calmos --shot home home.png light narrow      # a page or window with sample data, drawn without a screen
calmos --live mirror                          # the same data in a real window, until stopped
scripts/photograph-glass.sh <folder>          # the system's glass, on a Mac
```

`--shot` takes `light`, `liquid`, `narrow`, `away` (the phone is not connected), `none` (no phone), `click=<key>` and
`menu=<key>`. Pages and windows go by their names in the code, such as `messages`, `settings`, `bar`, `call`. A release
is built without either.

## Speed

`CALMOS_BENCH=1` prints the steps of the start and each page change as JSON lines. `CALMOS_BENCH=walk` also goes through
every page three times, then prints `walk_done`.

## Crates

| Crate | What it holds |
| --- | --- |
| `types` | What the phone, the engine and the windows say to each other |
| `logic`, `logic-host`, `logic-bar`, `logic-mirror`, `logic-input` | Rules, with no files, network or clock |
| `core` | The phone protocol: encryption, framing, the relay |
| `link` | Finding phones, pairing, staying connected |
| `files` | Transfers, thumbnails, history, what is kept on disk |
| `devices` | The phone as mic, headset and camera, global shortcuts, updates |
| `system` | This computer: unlock, nearby, deep mode, screen time, the saved key |
| `mcp`, `mcp-dev` | The server for AI agents, and its tools for app developers |
| `host` | The engine that joins these, on a thread of its own |
| `media` | Video and sound: playing and recording |
| `ui` | The look, the shared window state and the parts pages use |
| `page-day`, `page-talk`, `page-files`, `page-setup` | The main window's pages |
| `windows`, `mirror` | Search or ask, banners, calls and the camera, and the phone screen |
| `app` | The program: starts the engine, opens the windows, the tray and the menus |

The engine runs on one thread, so its tasks never run at the same time. A lock is never held across `.await`. The
windows share one `calm_ui::Ui`: a view only reads it, asks the engine with `ui.act` and `ui.ask`, and never waits for a
file, the network or a picture.

## Rules for this code

- Saved files, wire names and the profile folder stay as the Electron app has them, so it opens an old profile.
- Words people read are copied from `apps/desktop`. No em dashes, in code or in copy.
- Rules are plain functions with the time passed in, and have the tests.
- Comments say why.
- A dependency goes in with its reason. Every Rune line has the same `rev`.
- Fonts, icons and code taken along have their licence in `licenses`.

## What differs from the Electron app

- One process and one program file, with no browser in it.
- Wayland desktops do not let a window place itself, so notifications are the system's there and menus open inside the
  window.
- PDFs have no preview in Phone files, and videos no picture in picture. Rune has neither.
- Phone videos on Linux need GStreamer's `gstreamer1.0-libav`, which the .deb asks for.
- On a Mac, the phone screen's menu has no help line under Mute phone: Rune's menus cannot show one.
- `CALMOS_BENCH`, `--shot` and `--live` are new.
