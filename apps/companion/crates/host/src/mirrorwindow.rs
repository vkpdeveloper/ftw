//! The phone screen window: its place and shape, its choices, and what Home, the tray and its own menu do to it.

use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use calm_files::names::free_path;
use calm_link::Store;
use calm_logic_host::notices::Notice;
use calm_logic_host::placement::Placed;
use calm_logic_mirror::frame::{self, Size, Turn};
use calm_logic_mirror::menu::{MenuCommand, options_menu};
use calm_logic_mirror::prefs::{PREFS_FILE, PrefChange, changed, read_prefs, with_settings};
use calm_logic_mirror::summary::MirrorChange;
use calm_logic_mirror::window::{Display as Screen, LEAVE_MS, Placement, Settled, WindowFloat, is_shot, needs_layout, shot_name};
use calm_types::action::SettingsPatch;
use calm_types::bridge::{MirrorDo, MirrorHomeDo, MirrorMenuState, MirrorPrefs, OsName};
use calm_types::{Millis, PushEvent, WindowKind};
use serde_json::Value;

use crate::engine::{Engine, Here, lock, now};
use crate::pictures::small_png;
use crate::shell::{Clip, Display, Float, Place, Popup, WindowChange};
use crate::windows::{Window, centered};

/// A picture under the pointer while a screenshot is dragged out, in pixels.
const DRAG_PICTURE: u32 = 96;

pub(crate) struct MirrorWindow {
    prefs: MirrorPrefs,
    placement: Placement,
    float: WindowFloat,
    /// Its page was told to say goodbye.
    leaving: bool,
    /// What the page was last told of being on screen.
    shown: bool,
    /// Counts openings, so a wait from an earlier window does nothing to this one.
    opened: u64,
    /// Screenshots dragged out in this run, each in a folder of its own.
    dragged: u64,
}

impl MirrorWindow {
    pub fn new(store: &Store, os: OsName) -> Self {
        Self {
            prefs: read_prefs(&store.read::<Value>(PREFS_FILE).unwrap_or_default()),
            placement: Placement::default(),
            float: WindowFloat::on(os),
            leaving: false,
            shown: false,
            opened: 0,
            dragged: 0,
        }
    }
}

fn screen(display: Display) -> Screen {
    Screen { id: display.id, area: to_frame(display.area), scale: display.scale }
}

const fn to_frame(rect: calm_logic_host::placement::Rect) -> frame::Rect {
    frame::Rect::new(rect.x, rect.y, rect.width, rect.height)
}

fn shots_folder() -> PathBuf {
    std::env::temp_dir().join(format!("calmos-screens-{}", std::process::id()))
}

fn shot_file() -> String {
    let at = calm_logic::time::local().at(now());
    shot_name(calm_logic_mirror::LocalTime {
        year: at.year().into(),
        month: at.month() as u32,
        day: at.day() as u32,
        hour: at.hour() as u32,
        minute: at.minute() as u32,
        second: at.second() as u32,
    })
}

impl Engine {
    pub fn mirror_prefs(&self) -> MirrorPrefs {
        lock(&self.mirror_window).prefs.clone()
    }

    /// On screen with the keyboard: the tray then offers to hide it.
    pub fn mirror_in_front(&self) -> bool {
        let window = self.window(WindowKind::Mirror);
        window.on_screen() && window.focused
    }

    // ---- opening and closing

    /// Shows the phone's screen here, for a click outside CalmOS's windows too: made, or brought in front.
    pub fn open_mirror(self: &Here) {
        self.shell.come_forward();
        self.front_or_open_mirror();
    }

    pub fn front_or_open_mirror(self: &Here) {
        if !self.window(WindowKind::Mirror).open {
            let prefs = {
                let mut mirror = lock(&self.mirror_window);
                (mirror.placement, mirror.leaving, mirror.shown) = (Placement::default(), false, false);
                mirror.opened += 1;
                mirror.prefs.clone()
            };
            let display = self.shell.displays().at_pointer();
            let size = lock(&self.mirror_window).placement.opening_size(&prefs, &screen(display));
            let mut bounds = centered(display.area, (size.width, size.height));
            if let Some(saved) = self.saved_place(Placed::Mirror) {
                (bounds.x, bounds.y) = (saved.x, saved.y);
            }
            self.place(WindowKind::Mirror, Place::at(bounds));
            self.lay_out_mirror(false);
            self.float_as_it_opens(&prefs);
            // The window asks the focused phone for its screen, so that phone owns it.
            let phone_id = self.focused().map(|phone| phone.id.clone());
            self.mirror_changed(MirrorChange::Open { phone_id, sound_choice: prefs.sound });
        }
        self.show(WindowKind::Mirror, true);
        self.mirror_seen();
    }

    fn float_as_it_opens(self: &Here, prefs: &MirrorPrefs) {
        let (float, opened) = {
            let mirror = lock(&self.mirror_window);
            (mirror.float, mirror.opened)
        };
        let all_desktops = float.on_all_desktops(prefs.all_desktops);
        self.shell.float_mirror(Float { on_top: float.opens_above(prefs.on_top), all_desktops });
        let Some(wait) = float.opens_above_for else { return };
        self.after(Duration::from_millis(wait as u64), move |engine| {
            let prefs = engine.mirror_prefs();
            let same = lock(&engine.mirror_window).opened == opened;
            if same && engine.window(WindowKind::Mirror).open && float.drops_after_settle(prefs.on_top) {
                engine.shell.float_mirror(Float { on_top: false, all_desktops: float.on_all_desktops(prefs.all_desktops) });
            }
        });
    }

    /// Closes it, with a moment for its page to fade when it is on screen.
    pub fn close_mirror(self: &Here) {
        let leave = {
            let mut mirror = lock(&self.mirror_window);
            self.window(WindowKind::Mirror).on_screen() && !self.quitting() && !std::mem::replace(&mut mirror.leaving, true)
        };
        if !leave {
            return self.close(WindowKind::Mirror);
        }
        self.push(WindowKind::Mirror, PushEvent::MirrorDo(MirrorDo::Leave));
        let opened = lock(&self.mirror_window).opened;
        self.after(Duration::from_millis(LEAVE_MS as u64), move |engine| {
            if lock(&engine.mirror_window).opened == opened {
                engine.close(WindowKind::Mirror);
            }
        });
    }

    pub fn mirror_window_changed(self: &Here, change: WindowChange, before: Window) {
        match change {
            WindowChange::Moved(_) => {
                lock(&self.mirror_window).placement.moved(now());
                self.timers.place.notify_one();
                self.keep_place(WindowKind::Mirror);
            }
            WindowChange::Resized(_) => {
                lock(&self.mirror_window).placement.resized(now());
                self.timers.place.notify_one();
                self.keep_place(WindowKind::Mirror);
            }
            WindowChange::CloseAsked => self.close_mirror(),
            WindowChange::Closed => {
                if before.open {
                    self.mirror_window_closed();
                }
                self.refresh_menus();
            }
            WindowChange::Shown | WindowChange::Hidden | WindowChange::Minimized | WindowChange::Restored => self.mirror_seen(),
            WindowChange::Focused | WindowChange::Blurred => self.refresh_menus(),
        }
    }

    /// Tells the page when it goes out of sight or comes back, so the picture pauses meanwhile.
    fn mirror_seen(self: &Here) {
        let seen = self.window(WindowKind::Mirror).on_screen();
        let told = std::mem::replace(&mut lock(&self.mirror_window).shown, seen);
        if told != seen {
            self.push(WindowKind::Mirror, PushEvent::MirrorShown(seen));
        }
        self.refresh_menus();
    }

    fn mirror_window_closed(self: &Here) {
        let (peer, stream, phone_id) = {
            let mut mirror = lock(&self.mirror);
            mirror.resume.cancel();
            mirror.delay.clear();
            (mirror.peer.clone(), mirror.stream, mirror.summary.phone_id.clone())
        };
        // The phone that shares, so its share and control end with the window.
        let owner = phone_id.and_then(|id| self.phone(&id));
        let to = peer.clone().or_else(|| owner.or_else(|| self.focused())?.peer());
        self.drop_mirror_sound();
        if let Some(peer) = &peer {
            peer.set_live(false);
        }
        if let Some(to) = to {
            if let Some(stream) = stream {
                to.cancel_incoming(stream);
            }
            to.send("screen.stop", ());
        }
        {
            let mut mirror = lock(&self.mirror);
            (mirror.peer, mirror.stream) = (None, None);
        }
        lock(&self.sinks).remove(&WindowKind::Mirror);
        // A recording the page could not end in time is kept up to its last part.
        lock(&self.parts().recording).end(true, true);
        self.mirror_changed(MirrorChange::Closed);
    }

    // ---- from Home, the tray and the shortcuts

    pub fn mirror_do(self: &Here, what: MirrorHomeDo) {
        if !self.window(WindowKind::Mirror).open {
            return;
        }
        match what {
            MirrorHomeDo::Front => self.front_or_open_mirror(),
            MirrorHomeDo::Stop => self.close_mirror(),
            MirrorHomeDo::Sound => {
                let on = self.mirror_prefs().sound;
                self.set_mirror_pref(PrefChange::Sound(!on));
            }
            MirrorHomeDo::Record => self.push(WindowKind::Mirror, PushEvent::MirrorDo(MirrorDo::Record)),
            MirrorHomeDo::Control => self.push(WindowKind::Mirror, PushEvent::MirrorDo(MirrorDo::Stop)),
        }
    }

    pub fn toggle_mirror(self: &Here) {
        if self.mirror_in_front() {
            self.hide(WindowKind::Mirror);
            self.mirror_seen();
        } else if self.window(WindowKind::Mirror).open || self.focused_peer().is_some() {
            self.open_mirror();
        } else {
            self.phone_away();
        }
    }

    // ---- its choices

    pub fn set_mirror_pref(self: &Here, change: PrefChange) {
        let next = changed(&self.mirror_prefs(), change);
        self.keep_mirror_prefs(next);
    }

    pub fn set_mirror_prefs(self: &Here, patch: &SettingsPatch) -> MirrorPrefs {
        let next = with_settings(&self.mirror_prefs(), patch);
        self.keep_mirror_prefs(next.clone());
        next
    }

    fn keep_mirror_prefs(self: &Here, next: MirrorPrefs) {
        let (before, float) = {
            let mut mirror = lock(&self.mirror_window);
            (std::mem::replace(&mut mirror.prefs, next.clone()), mirror.float)
        };
        if before == next {
            return;
        }
        self.write(PREFS_FILE, &next);
        if before.sound != next.sound {
            self.mirror_changed(MirrorChange::SoundChoice(next.sound));
        }
        if self.window(WindowKind::Mirror).open {
            if (before.on_top, before.all_desktops) != (next.on_top, next.all_desktops) {
                self.shell.float_mirror(Float { on_top: next.on_top, all_desktops: float.on_all_desktops(next.all_desktops) });
            }
            self.push(WindowKind::Mirror, PushEvent::MirrorPrefs(next.clone()));
            if needs_layout(&before, &next) {
                self.lay_out_mirror(true);
            }
        }
        self.push(WindowKind::Main, PushEvent::MirrorPrefs(next));
    }

    // ---- its shape

    pub fn set_mirror_frame(&self, frame: Option<(u32, u32)>, turn: u16) {
        let Some(turn) = Turn::from_degrees(turn) else { return };
        let frame = frame.map(|(width, height)| Size::new(width.into(), height.into()));
        let again = lock(&self.mirror_window).placement.set_frame(frame, turn);
        if let Some(animate) = again {
            self.lay_out_mirror(animate);
        }
    }

    fn lay_out_mirror(&self, animate: bool) {
        let Some(bounds) = self.window(WindowKind::Mirror).bounds else { return };
        let display = screen(self.shell.displays().of(bounds));
        let layout = {
            let mut mirror = lock(&self.mirror_window);
            let prefs = mirror.prefs.clone();
            mirror.placement.lay_out(&prefs, to_frame(bounds), &display, animate, now())
        };
        let frame::Rect { x, y, width, height } = layout.bounds;
        self.place(
            WindowKind::Mirror,
            Place {
                bounds: calm_logic_host::placement::Rect::new(x, y, width, height),
                min: Some((layout.min.width, layout.min.height)),
                aspect: Some((layout.aspect, (layout.extra.width, layout.extra.height))),
                animate,
            },
        );
    }

    /// A resize or move by hand that settled: the size becomes a choice, and another display lays it out again.
    pub fn mirror_settled(self: &Here) -> Option<Millis> {
        loop {
            let settled = lock(&self.mirror_window).placement.settled(now());
            let window = self.window(WindowKind::Mirror);
            let (Some(settled), Some(bounds), true) = (settled, window.bounds, window.open) else { break };
            let display = screen(self.shell.displays().of(bounds));
            match settled {
                Settled::Resized => {
                    let next = {
                        let mirror = lock(&self.mirror_window);
                        let change = mirror.placement.after_resize(Size::new(bounds.width, bounds.height), &mirror.prefs, &display);
                        changed(&mirror.prefs, change)
                    };
                    lock(&self.mirror_window).prefs = next.clone();
                    self.write(PREFS_FILE, &next);
                    self.push(WindowKind::Mirror, PushEvent::MirrorPrefs(next.clone()));
                    self.push(WindowKind::Main, PushEvent::MirrorPrefs(next));
                    self.lay_out_mirror(false);
                }
                Settled::Moved => {
                    if lock(&self.mirror_window).placement.on_new_display(&display) {
                        self.lay_out_mirror(false);
                    }
                }
            }
        }
        lock(&self.mirror_window).placement.due()
    }

    // ---- its menu

    pub fn mirror_menu(&self, state: &MirrorMenuState, at: Option<(f32, f32)>) {
        let (prefs, float) = {
            let mirror = lock(&self.mirror_window);
            (mirror.prefs.clone(), mirror.float)
        };
        self.shell.popup(Popup::Mirror { items: options_menu(state, &prefs, float.all_desktops), at });
    }

    pub fn mirror_menu_picked(self: &Here, command: MenuCommand) {
        match command {
            MenuCommand::Set(change) => self.set_mirror_pref(change),
            MenuCommand::Do(what) => self.push(WindowKind::Mirror, PushEvent::MirrorDo(what)),
            MenuCommand::Close => self.close_mirror(),
        }
    }

    // ---- screenshots

    pub async fn mirror_shot(self: &Here, png: Vec<u8>, copy: bool) -> bool {
        if !is_shot(&png) {
            return false;
        }
        if copy {
            let copied = self.shell.set_clip(Clip::Image(png)).await;
            if copied {
                self.notice(Notice::new("Screenshot copied", "Paste it anywhere."));
            }
            return copied;
        }
        let to = self.parts().save_folder.make();
        let file = free_path(to.path.as_ref(), &shot_file());
        if tokio::fs::write(&file, png).await.is_err() {
            return false;
        }
        self.saved_notice("Screenshot saved", &format!("In {}", to.label), file);
        true
    }

    /// Drags a screenshot out as a file. The files of this run go when CalmOS quits.
    pub async fn drag_shot(self: &Here, png: Arc<Vec<u8>>) -> bool {
        if !is_shot(&png) {
            return false;
        }
        let count = {
            let mut mirror = lock(&self.mirror_window);
            mirror.dragged += 1;
            mirror.dragged
        };
        let folder = shots_folder().join(count.to_string());
        let file = folder.join(shot_file());
        let of = png.clone();
        let picture = tokio::task::spawn_blocking(move || small_png(&of, DRAG_PICTURE)).await.ok().flatten();
        let wrote = tokio::fs::create_dir_all(&folder).await.is_ok() && tokio::fs::write(&file, &*png).await.is_ok();
        match picture {
            Some(picture) if wrote => self.shell.drag_out(WindowKind::Mirror, file, picture).await,
            _ => false,
        }
    }
}

pub(crate) fn clear_dragged_shots() {
    let _ = std::fs::remove_dir_all(shots_folder());
}
