//! What follows an action: watching the screen until the result shows, so a tool never claims what it didn't see.

use std::collections::HashSet;
use std::sync::Arc;

use calm_logic::textmatch::{fold, utf16_prefix};
use calm_mcp_dev::apps::PhoneApp;
use calm_types::Millis;
use calm_types::protocol::Feature;

use crate::browser::{ROUTE_WAIT, both, shows_distance};
use crate::plan::{Follow, Plan, app_name};
use crate::screen::{Node, Screen, node_label, row_words, words_after_header};
use crate::text::{Fields, Read, quoted, short, trim, units};
use crate::turn::{Aim, Done, Extra, Turn, with_screen};
use crate::words::patterns;

/// How long `search_in_app` looks for its query on screen, before and after searching in the app itself.
const SEARCH_WAIT: Millis = 2_000;
/// How long `web_search` waits for its results to load and hold still.
const RESULTS_WAIT: Millis = 5_000;
/// Fewest elements with words on a results page that count as loaded: a page still loading shows little past the address bar.
const RESULTS_MIN: usize = 8;
/// Most characters of a step's answer that `do_steps` carries in its line.
const ANSWER_MAX: usize = 1_200;
/// How long `create_note` waits for a notes app to load and keep the note.
const NOTE_WAIT: Millis = 10_000;

patterns! {
    SEARCH_BUTTON = r"^(search|search youtube|search [0-9a-z_]+)$";
    SEARCHES = "search";
    /// A trip time, as Maps writes it: "32 min", "1 hr 5 min", "2 h".
    TRIP_TIME = r"[0-9]+\s?(min|mins|hr|hrs|h)\b";
    /// A notes app still loading or saving.
    NOTE_BUSY = r"^(loading|creating|saving)(…|\.\.\.)?$";
    /// A notes app's control that keeps the note.
    NOTE_SAVE = "^(done|save|save note|create|create page|add|add note|✓)$";
    NOTE_SAVED = r"\b(added to|saved|created)\b";
    /// Apps in front that say nothing about a note app's own screen: the shade, keyboards, the chooser, CalmOS's own overlays.
    NOT_AN_APP = r"^(com\.android\.systemui|android|com\.android\.intentresolver|com\.vkpdeveloper\.ftw)$|inputmethod|keyboard|\.ime$";
}

/// What a check saw: the line to show in place of the action's, and the screen it ended on.
pub(crate) struct Checked {
    pub line: String,
    pub screen: Arc<Screen>,
}

/// The action a check follows.
pub(crate) struct Before<'a> {
    /// Its line, with the full stop.
    pub line: &'a str,
    pub reply: &'a Fields,
    /// The screen it ended on, when it gave one.
    pub shown: Option<Arc<Screen>>,
    /// The app its own screen showed, even one still loading.
    pub landed: Option<String>,
    /// In `do_steps`, only the last screen goes back: the line then carries the step's answer itself.
    pub batch: bool,
}

impl Before<'_> {
    /// Its line, to be carried on.
    pub fn said(&self) -> &str {
        self.line.strip_suffix('.').unwrap_or(self.line)
    }
}

/// An element's words as a line would show them: its own, else its row's.
pub(crate) fn words<'a>(screen: &'a Screen, node: &'a Node) -> &'a str {
    trim(node.words().or_else(|| row_words(&screen.nodes, node.i)).unwrap_or_default())
}

/// Whether `screen` shows `query` as words (not only as a field's hint): the start of it, case and accents ignored.
fn shows(screen: &Screen, query: &str) -> bool {
    let want = fold(query);
    let want = utf16_prefix(&want, 40);
    let says = |node: &Node| node.texts().any(|w| Some(w) != node.hint.as_deref() && fold(w).contains(want));
    !want.is_empty() && screen.nodes.iter().any(|node| !node.pw && says(node))
}

/// The screen's words as a step's answer, from the first line after the one that holds `after`.
fn answer(screen: &Screen, after: &str) -> String {
    let lines = words_after_header(screen, ANSWER_MAX * 2);
    let want = fold(after);
    let from = lines.iter().position(|line| !want.is_empty() && fold(line).contains(utf16_prefix(&want, 40))).map_or(0, |at| at + 1);
    let text = lines[from..].join(" · ");
    match units(&text) {
        0 => "(no words on screen)".into(),
        1..=ANSWER_MAX => text,
        _ => format!("{}…", utf16_prefix(&text, ANSWER_MAX)),
    }
}

/// Only a field that says it is for searching: typing with Enter into any other (a chat's composer) could send the query.
fn search_field(screen: &Screen) -> Option<i64> {
    let says = |node: &Node| [&node.hint, &node.desc, &node.id].into_iter().flatten().any(|w| SEARCHES.is_match(w));
    screen.nodes.iter().find(|node| node.edit && !node.dis && !node.pw && says(node)).map(|node| node.i)
}

impl Turn<'_> {
    /// [`Turn::act`], then the plan's own check when it has one. The check's line replaces the act's first line, and the
    /// screen it ended on is sent whole when the check read the phone again.
    pub async fn act_follow(&self, plan: &Plan, settle: bool) -> Done<String> {
        let acted = self.act(plan, settle, Extra::None).await?;
        let Some(follow) = plan.follow.as_ref().filter(|_| settle && self.state().screen.is_some()) else { return Ok(acted.text()) };
        let before =
            Before { line: &acted.line, reply: &acted.reply, shown: acted.shown.clone(), landed: acted.landed.clone(), batch: false };
        let after = self.follow(follow, before).await?;
        if acted.shown.as_ref().is_some_and(|shown| Arc::ptr_eq(shown, &after.screen)) {
            return Ok(std::iter::once(after.line).chain(acted.after).collect::<Vec<_>>().join("\n"));
        }
        Ok(with_screen(&after.line, &after.screen))
    }

    /// A plan's check. Its line pops a check on the phone when the result held.
    pub async fn follow(&self, follow: &Follow, before: Before<'_>) -> Done<Checked> {
        let checked = match follow {
            Follow::Timer { what, total } => self.check_timer(before, what, *total).await?,
            Follow::Results { query } => self.check_results(before, query).await?,
            Follow::Search { app, query } => self.check_search(before, app, query).await?,
            Follow::Route => self.check_route(before).await?,
            Follow::Note { app, typed } => self.save_note(app, typed, before.landed.as_deref()).await?,
            Follow::ClearSum => {
                let screen = self.read_screen(false).await?;
                self.clear_sum(before.line).await?.unwrap_or(Checked { line: before.line.to_owned(), screen })
            }
        };
        self.cue_checked(&checked.line);
        Ok(checked)
    }

    pub async fn or_read(&self, shown: Option<Arc<Screen>>) -> Done<Arc<Screen>> {
        match shown {
            Some(screen) => Ok(screen),
            None => self.read_screen(false).await,
        }
    }

    /// `web_search`'s wait: the results loaded, meaning the query shows, the page has enough words and two reads in a row
    /// agree. In `do_steps` the line carries the results' words.
    async fn check_results(&self, before: Before<'_>, query: &str) -> Done<Checked> {
        let loaded =
            |screen: &Screen| shows(screen, query) && screen.nodes.iter().filter(|node| node.words().is_some()).count() >= RESULTS_MIN;
        let mut screen = self.or_read(before.shown.clone()).await?;
        let mut look = self.state().look.clone();
        let start = self.now();
        let mut ready = false;
        while !ready && self.now() - start < RESULTS_WAIT {
            screen = self.look_again().await?;
            let now = self.state().look.clone();
            ready = loaded(&screen) && now == look;
            look = now;
        }
        let said = before.said();
        let mut line = if ready {
            format!("{said}; the results have loaded.")
        } else {
            format!("{said}, but the results hadn't finished loading after {} s.", RESULTS_WAIT / 1000)
        };
        if before.batch {
            line = format!("{line} They say: {}", answer(&screen, query));
        }
        Ok(Checked { line, screen })
    }

    /// Looks until `app` shows `query`, for up to `SEARCH_WAIT`.
    async fn watch_search(&self, screen: &mut Arc<Screen>, app: &PhoneApp, query: &str) -> Done<bool> {
        let start = self.now();
        loop {
            if screen.pkg == app.pkg && shows(screen, query) {
                return Ok(true);
            }
            if self.now() - start >= SEARCH_WAIT {
                return Ok(false);
            }
            *screen = self.look_again().await?;
        }
    }

    /// `search_in_app`'s check: the query on screen in the app. Where the app landed elsewhere (YouTube's Home for a
    /// results link), its own search is used: the field, or its Search button then the field, typed with Enter.
    async fn check_search(&self, before: Before<'_>, app: &PhoneApp, query: &str) -> Done<Checked> {
        let mut screen = self.or_read(before.shown.clone()).await?;
        let mut how = "";
        let mut found = self.watch_search(&mut screen, app, query).await?;
        if !found && screen.pkg == app.pkg {
            let mut field = search_field(&screen);
            if field.is_none() {
                let is_button = |node: &&Node| {
                    let named = node.id.as_deref().is_some_and(|id| SEARCHES.is_match(id));
                    node.click && !node.dis && (named || SEARCH_BUTTON.is_match(words(&screen, node)))
                };
                if let Some(button) = screen.nodes.iter().find(is_button).map(|node| node.i) {
                    screen = self.press(button).await?;
                    field = search_field(&screen);
                }
            }
            if let Some(field) = field {
                let typing = crate::text::fields(serde_json::json!({"element": field, "text": query, "submit": true}));
                let acted = self.act(&self.plan_type(&typing)?, true, Extra::None).await?;
                screen = self.or_read(acted.shown).await?;
                found = self.watch_search(&mut screen, app, query).await?;
                how = ", using its own search after it opened on another page";
            }
        }
        let line = if found {
            let says = if before.batch { format!(" The screen says: {}", answer(&screen, query)) } else { String::new() };
            format!("Searched for {} in {}{how}; checked: the query shows.{says}", quoted(&short(query, 80)), app_name(app))
        } else {
            let place = if screen.pkg == app.pkg {
                format!("{} shows another page", app.label)
            } else {
                format!("the phone shows {}", screen.name())
            };
            format!(
                "{}, but the query doesn't show on screen ({place}), so the search isn't confirmed. Read the screen before saying it searched.",
                before.said()
            )
        };
        Ok(Checked { line, screen })
    }

    /// directions' wait: Maps showing a distance. The line gives the distance and time it shows.
    async fn check_route(&self, before: Before<'_>) -> Done<Checked> {
        let mut screen = self.or_read(before.shown.clone()).await?;
        let start = self.now();
        while !screen.nodes.iter().any(shows_distance) && self.now() - start < ROUTE_WAIT {
            screen = self.look_again().await?;
        }
        let said = before.said();
        if !screen.nodes.iter().any(shows_distance) {
            return Ok(Checked { line: format!("{said}. No distance showed within {} s.", ROUTE_WAIT / 1000), screen });
        }
        let mut route: Vec<String> = Vec::new();
        for node in &screen.nodes {
            let both = both(node);
            let words = short(&both, 80);
            if route.len() < 4 && (shows_distance(node) || TRIP_TIME.is_match(&both)) && !route.contains(&words) {
                route.push(words);
            }
        }
        Ok(Checked { line: format!("{said}. Maps shows: {}.", route.join(" · ")), screen })
    }

    /// The save finished in `app` after its note screen opened: Done or Save tapped once it shows (never a text field),
    /// then the note screen leaving is the sign the note was kept. Some apps (Notion) load for a while first, and show
    /// "Creating…" after. A note screen that never came to the front is no sign of anything, so that is said as it is.
    /// "Loading" and the like only count as a wait when they aren't the note's own words (`typed`) or a text field.
    /// `landed` is the app the share's own screen showed: the note app in front then counts as its note screen seen, and
    /// no earlier read does.
    async fn save_note(&self, app: &PhoneApp, typed: &HashSet<String>, landed: Option<&str>) -> Done<Checked> {
        let start = self.now();
        let mut seen = landed == Some(&app.pkg);
        let mut screen = self.read_screen(false).await?;
        let mut tapped: Option<String> = None;
        let name = &app.label;
        // The shade, a keyboard, the chooser or CalmOS's own overlay over the note screen: not the app closing it.
        let covered = loop {
            let front = screen.pkg == app.pkg;
            let covered = !front && seen && NOT_AN_APP.is_match(&screen.pkg);
            if !front && seen && !covered {
                let sign = self.saved_sign(app, start).await.map_or_else(String::new, |sign| format!(", and {sign}"));
                let how = match tapped {
                    Some(tapped) => format!("and saved it: {tapped} was tapped and {name} closed its note screen{sign}."),
                    None => format!("and {name} closed its note screen by itself, which most apps do once the note is kept{sign}."),
                };
                return Ok(Checked { line: note_line(app, &how), screen });
            }
            seen |= front;
            if front && tapped.is_none() {
                let busy = screen.nodes.iter().any(|node| {
                    let own = trim(node.words().unwrap_or_default());
                    !node.edit && NOTE_BUSY.is_match(own) && !typed.contains(&own.to_lowercase())
                });
                // Done can be a row whose word sits on a child (Notion's share sheet): the row is what takes the tap.
                let saves = |node: &&Node| node.click && !node.dis && !node.edit && NOTE_SAVE.is_match(words(&screen, node));
                if let Some(button) = screen.nodes.iter().find(saves).filter(|_| !busy) {
                    tapped = Some(node_label(button, Some(words(&screen, button))));
                    let target = self.target(Aim::at(button.i))?.expect("an element was given");
                    self.act(&Plan::touch(target, false), false, Extra::None).await?;
                }
            }
            if self.now() - start >= NOTE_WAIT {
                break covered;
            }
            screen = self.look_again().await?;
        };
        let wait = NOTE_WAIT / 1000;
        let how = match tapped {
            _ if covered => {
                let was = tapped.map_or_else(String::new, |tapped| format!(" {tapped} was tapped."));
                format!(
                    "but {} stayed over {name}'s note screen for {wait} s, so the save isn't confirmed.{was} Read the screen once it's gone, or open {name} to check.",
                    screen.name()
                )
            }
            _ if !seen => format!(
                "but {name}'s note screen never came to the front within {wait} s (the phone shows {}), so the note may not have been made. Read the screen, or open {name} to check.",
                screen.name()
            ),
            Some(tapped) => format!(
                "and tapped {tapped}, but {name} still shows its note screen after {wait} s, so the save isn't confirmed. Read the screen to see whether it saved."
            ),
            None => format!(
                "but found no Done or Save to tap within {wait} s. If the app keeps notes as they are typed, it is saved; otherwise tap its save control."
            ),
        };
        Ok(Checked { line: note_line(app, &how), screen })
    }

    /// The notes app's own word that the note was kept, from a notification it posted since `since` ("Added to …", "Saved").
    async fn saved_sign(&self, app: &PhoneApp, since: Millis) -> Option<String> {
        if !self.has(Feature::Notifications) {
            return None;
        }
        let items = self.notifications().await.ok()?;
        let own = items.iter().find(|item| {
            let words = format!("{} {}", item.said("title"), item.said("text"));
            item.said("pkg") == app.pkg && item.count("time") >= (since - 30_000) as f64 && NOTE_SAVED.is_match(&words)
        })?;
        let words = [own.said("title"), own.said("text")].into_iter().filter(|w| !w.is_empty()).collect::<Vec<_>>().join(": ");
        Some(format!("{}'s notification says {}", app.label, quoted(&short(&words, 120))))
    }
}

fn note_line(app: &PhoneApp, how: &str) -> String {
    format!("Wrote the note in {} {how}", app_name(app))
}
