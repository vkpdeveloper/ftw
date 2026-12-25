# calm-ui: notes for page authors

Working samples of everything below are in `tests/common/mod.rs` (pages) and `tests/window.rs` (tests).

## A page

```rust
#[derive(Default)]
pub struct Calls { words: TextEdit, open: Option<String> }
impl Page for Calls {}            // on_push and on_state when the page listens itself

pub const PAGE: PageSpec = PageSpec::new(View::Calls, view).find(focus_find);

fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    let page = ui.page::<Calls>();
    let body = match ui.query(&CalllogList { .. }) {
        Load::Loading => look.skeleton(Skeleton::Rows, 6),
        Load::Failed(why) => look.empty("Could not load calls", &why.msg, None),
        Load::Ready(data) => rows(ui, look, &data),
    };
    look.page("Calls", None, [body])
}
```

`ui.install(Calls::default())` once before the first frame, `PAGE` into `Shell::new([..])`. A separate window (search,
bar, viewer) is a plain view function that wraps its root in `ui.frame(cx, WindowKind::X, |look, cx| ..)`: that gives it
the fonts, colours, menus, toasts, sheets and queries.

A view only reads. Handlers are `|ui: &mut Ui, tx: &mut Tx|` and get at the page with `ui.page_mut::<Calls>()`.
Fields and closures that must find state again later take a `fn(&mut Ui) -> &mut T`.

## Data

| Need | Call |
| --- | --- |
| Something from the phone, kept and refreshed | `ui.query(&R {..}) -> Load<R::Answer>` in the view |
| Ask again, ask early, change in place | `ui.reload(&r)`, `ui.warm(&r)`, `ui.write_query(&r, \|old\| new)` |
| One request, past the cache | `ui.request(R {..}, \|ui, tx, result\| ..)`; `request_tagged` for a streamed one |
| Something from this computer | `ui.ask(window, \|reply\| Action::X { reply }, \|ui, tx, value\| ..)`, `ui.act(window, Action::Y)` |
| A reply or text that may wait for the phone | `ui.send_or_hold(window, HeldSend::.., then)`, `ui.held(\|send\| ..)`, `look.held_reply(ui, held)` |
| A picture | `look.phone_image(ui, &id, radius)`, or `ui.image(&id) -> Option<Picture>` with `kit::media::shown` |
| Text threads, read marks | `ui.threads()`, `ui.mark_thread_read(tx, &thread)` |
| Contacts as you type | `ContactSearch::look(ui, tx, words, of)` |
| A delay | `ui.after(tx, delay, \|ui, tx\| ..) -> TimerId`, `ui.cancel(id)` |
| "3 min ago" | `now(cx, Some(every))`: draws again every `every`; `None` lets the window sleep |
| Kept between starts (was `localStorage`) | `ui.prefs.get(key)`, `ui.prefs.set(key, value)` |
| A failed request | `ui.fail(tx, &why, Some(R::T))` |

- A query is fetched after the commit that first read it, by an element `ui.frame` adds. Rows built later (inside
  `virtual_rows`, `virtual_grid`) are not covered by it: wrap such a row in `kit::settles(..)` if it calls `ui.query` or
  `ui.image`. `look.phone_image` does it already.
- Pictures are decoded elsewhere, kept in a cache with a limit, and fade in once. Never keep a `Picture` in page state.
- Texts, calls, notifications and focus refresh are merged by `push.rs`. A page needs `on_push` only for its own things
  (chat deltas, shares).

## Parts

All on `Look`: `pill, pill_on, icon_pill, solid_button, small_solid_button, ghost_button, round_button, switch,
segmented, slider, keys`; `row(title).detail().leading().trailing().dim().on_press().el()`, `group(label, rows)`, `card`;
`pill_field(..)`, `field_input`, `composer`; `page, wide_page, page_title, empty, skeleton, away_note`;
`avatar, app_icon, phone_image, picture_tile, progress`; `sheet(key, close).title(..).el(body)`; `markdown`;
`notif_avatar, conversation, notif_buttons, notif_progress`; `work_block, attachments, file_chip`.

- Text: `look.text(size, ..)` is one line, `look.words(size, ..)` wraps, `look.display(size, ..)` is the light title face.
  Colours: `look.ink`, `look.muted`, `look.ink_at(0.6)`. Surfaces: `card, control, panel`; they know the liquid look.
- Icons: `icons::NAME` with `look.icon(&NAME, size)`. Every one the Electron renderer used is there.
- `.when(on, |el| ..)`, `.maybe(Option<El>)` and `.press_if(on, handler)` come from the `Parts` trait.
- A sheet is drawn from the page (`.maybe(page.open.then(|| look.sheet(..)))`) but lands over the page and dock; `.top()`
  puts it over everything.
- Menus: `.on_secondary_press(|ui, at, tx| ui.open_menu(window, tx, at, |ui| vec![MenuItem::new("Copy")..]))`, or
  `ui.open_menu_under(window, tx, "button-key", ..)`. Phone files: `ItemMenu::new(&item).items(ui)`.
- Toasts: `ui.toast(tx, "Copied")`, `ui.show_toast(tx, Toast::new("Deleted").action("Undo", ..))`.

## Motion

Use `motion.rs` and nothing else. Do not write a spring or a duration in a page.

| When | Use |
| --- | --- |
| A row or card that joins, leaves or is reordered | `motion::row(el.key(id), index)`; `index` staggers an opening list, 0 for one that joins later |
| Something that settles in place (empty state, a section that opens) | `motion::rise(el, 6.0)` |
| One thing replaces another | `motion::fade(el)` with a key that changes |
| What the person just sent | `motion::sent` |
| A check or a warning | `motion::pop` |
| A panel from its button | `motion::popover(el, x, y)`, the corner it grows from |
| Your own pressable surface | `motion::pressable`; kit buttons have it |
| A selection that glides, a size or place that changes | `.motion(motion::quick())` or `soft()` on the keyed element |

- An entrance plays only when input in the window caused the commit. For a push or an answer that should be seen to
  arrive, call `tx.animated()`. For typing and search results do nothing: they should land at once.
- `tx.instant()` stops all motion in a commit, `tx.live_only()` says that nothing drawn changed.
- Colours animate by themselves when they change. Do not add a fade for a hover or a selected state.
- `mount_whole()` also stops the entrance of the element it is on. Put it on a child of what moves.
- Only the outermost element that leaves plays its exit. Two things that leave differently need parents that stay (see
  `kit/sheet.rs`, where shade and sheet are separate portals).
- A plain wrapper has a default fade. Around something that must stay solid while it travels it shows as see-through.
- No loops. A waiting state is still (skeletons do not shimmer); an idle window must draw no frames.
- Reduce Motion needs nothing from a page as long as motion comes from here.

## Layout traps

- Nothing shrinks by default. A long title in a row needs `.min_w(0.0).shrink()` and `.truncate()`, or it pushes its
  neighbours out.
- `.grow(1.0)` starts from a size of 0. `.scroll(..)` needs a bounded ancestor and `.min_h(0.0)`.
- `.items_*` is the cross axis, `.justify_*` the main one, `.center()` both. The default stretches across.
- `.pin(left, top, right, bottom)`: not the CSS order.
- `.wrap()` wraps text, `.flex_wrap()` wraps children.
- Borders take no room. CSS sizes with a border count it, so add it to the padding when copying.
- An empty wrapper still takes the parent's `gap`: return `Option<El>` and use `.maybe(..)`.
- `.alpha(a)` sets alpha, it does not multiply. `hover_fill` replaces the fill, so give it the whole colour.
- `.align_y(Align::Center)` centres words in a taller text or input; `.center_y()` does not.
- A bare key is looked up in the whole window. Put the page or an id in it (`thread-12`), and give every row of a list one.
- Long lists: `virtual_rows` or `virtual_grid` inside the page's scroll.
- `group_focus_within` lights only for keyboard focus. Use `TextEdit::focused` for a field that was clicked.
- Dock and toasts lie over the page: `look.page` leaves 128 at the bottom, a page with its own scrolling must too.
- Test at 720x520 as well as 1080x740.

## Accessibility

- Anything with `on_press` is a Tab stop, and Return and Space press it. The focus ring is there already.
- A row is named by its words. Add `.label(..)` only to what has none (icon buttons take it as an argument); a label
  that leaves out the visible words fails the audit.
- Hit boxes are at least 24x24. `.disabled(true)` does not remove a handler: use `.press_if(..)`.
- `live.a11y_audit()` in a test lists what is wrong with the open page.

## Tests and pictures

```toml
[dev-dependencies]
calm-ui = { workspace = true, features = ["testing"] }
```

```rust
let mut live = Stage::page(PAGE).with(|ui| ui.install(Calls::default())).open();
live.press("call-3");                          // by key, then waits until everything rests
live.write("hello");                           // into the focused field
assert!(live.shows("Calling Mom"));
assert_eq!(live.host.asked::<CallDial>().len(), 1);
live.push(WindowKind::Main, &PushEvent::..);   // also live.state(|snap| ..), live.wait(duration)
```

- `Stage` has `.snap(|snap| ..)`, `.no_phone()`, `.away()`, `.light()`, `.liquid()`, `.narrow()`, `.size(w, h)`, and `host`
  with `answer::<R>(..)`, `answer_json(..)`, `refuse::<R>(..)`, `hold::<R>()` and `release::<R>()`, `did("ActionName")`.
  Set answers up on `stage.host` before `open()`.
- `Stage::..png("calls")` writes a picture, `png_after("calls-menu", &[json!({"type": "secondary-click", "key": "call-3"})])`
  one after some input (`click`, `secondary-click`, `move`, `type`, `key`, with names like `Tab`). They go to
  `$CALMOS_SHOTS`, else the temporary folder. Never into the repository.
- Look at your page in dark, light, liquid and narrow before calling it done:
  `CALMOS_SHOTS=/tmp/shots cargo test -p calm-ui --test gallery -- --ignored` shows how the kit's own are made.
