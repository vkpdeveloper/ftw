//! The keyboard on the phone: what each key does, typing gathered into `control.input`, and the
//! hidden field an input method types into.

use calm_types::protocol::{ControlNav, InputBy, InputKey, InputOp};

use crate::pace::{FRAME_MS, Pace};

/// The longest text one part carries (the phone's limit for `control.text`). Text lengths here are
/// in UTF-16 units, as the phone counts them.
pub const MAX_TEXT: usize = 4000;
/// A held key's presses gathered into one part, at most (the phone's limit).
pub const MAX_COUNT: u32 = 100;
/// Characters before the cursor one part may take back, at most (the phone's limit).
pub const MAX_REPLACE: u32 = 64;
/// One message carries at most this many parts, and this much text.
pub const MAX_OPS: usize = 150;
pub const MAX_SEND_TEXT: usize = 16_000;

fn units(text: &str) -> usize {
    text.chars().map(char::len_utf16).sum()
}

/// `text` without its last `n` UTF-16 units; a character's two halves go together.
fn cut_end(text: &str, n: usize) -> &str {
    let mut taken = 0;
    let mut end = text.len();
    for (at, c) in text.char_indices().rev() {
        if taken >= n {
            break;
        }
        taken += c.len_utf16();
        end = at;
    }
    &text[..end]
}

// ---- keys ------------------------------------------------------------------------

/// A key as the window sees it.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Key {
    /// What the key types, with Shift, Option and AltGr applied; also the letter of a shortcut.
    Text(String),
    /// Backspace, Delete, Enter, Tab, the arrows, Home, End and the page keys.
    Named(InputKey),
    Escape,
    F6,
    /// A key that only holds a modifier down (Shift, Ctrl, Alt, AltGr, Command, Caps Lock, Fn).
    Modifier,
    /// Anything else, dead keys and keys the input method takes included.
    Other,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Mods {
    pub ctrl: bool,
    /// Command on a Mac, the Windows key elsewhere.
    pub meta: bool,
    /// Option on a Mac.
    pub alt: bool,
    pub shift: bool,
}

/// A key part of `control.input`.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct KeyOp {
    pub key: InputKey,
    pub shift: bool,
    pub by: Option<InputBy>,
}

impl KeyOp {
    pub const fn new(key: InputKey) -> Self {
        Self { key, shift: false, by: None }
    }
}

impl From<KeyOp> for InputOp {
    fn from(op: KeyOp) -> Self {
        InputOp::Key { key: op.key, shift: op.shift.then_some(true), by: op.by, count: None }
    }
}

/// What a key pressed in the mirror window does on the phone.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum TypingAction {
    Key(KeyOp),
    Nav(ControlNav),
    Text(String),
    /// The computer's clipboard goes in as text.
    Paste,
}

/// What a key pressed in the mirror window does on the phone, or `None` to leave it to the computer
/// (its own shortcuts, and keys the input method composes with). On a Mac, Command is the shortcut
/// key, Option moves and deletes by word, and Command with the arrows goes to the ends of the line
/// and of the text; elsewhere Ctrl is the shortcut key and moves and deletes by word. Shift with a
/// moving key selects.
pub fn typing_key(key: &Key, mods: Mods, mac: bool) -> Option<TypingAction> {
    use InputKey::*;
    let shift = mods.shift;
    // Ctrl+Alt is AltGr on Windows and Linux keyboards, which types characters.
    let alt_gr = !mac && mods.ctrl && mods.alt;
    let command = if mac { mods.meta } else { mods.ctrl && !alt_gr };
    let press = |key, by| Some(TypingAction::Key(KeyOp { key, shift, by }));
    let once = |key| Some(TypingAction::Key(KeyOp::new(key)));

    if command {
        // Command with Control or Option on a Mac is the system's (the emoji picker, window moves).
        if mac && (mods.ctrl || mods.alt) {
            return None;
        }
        return match key {
            Key::Text(letter) => match (letter.to_lowercase().as_str(), shift) {
                ("a", false) => once(SelectAll),
                ("c", false) => once(Copy),
                ("x", false) => once(Cut),
                ("v", _) => Some(TypingAction::Paste),
                ("z", false) => once(Undo),
                ("z", true) => once(Redo),
                ("y", false) if !mac => once(Redo),
                _ => None,
            },
            Key::Named(named) if mac => match named {
                Left => press(Home, None),
                Right => press(End, None),
                Up => press(Home, Some(InputBy::Doc)),
                Down => press(End, Some(InputBy::Doc)),
                Backspace | Delete => press(*named, Some(InputBy::Line)),
                _ => None,
            },
            Key::Named(named) => match named {
                Left | Right | Backspace | Delete => press(*named, Some(InputBy::Word)),
                Home | End => press(*named, Some(InputBy::Doc)),
                _ => None,
            },
            _ => None,
        };
    }
    // Ctrl on a Mac and the Windows key elsewhere are the computer's, and Alt alone off a Mac opens its menus.
    if (mods.ctrl && !alt_gr) || mods.meta || (mods.alt && !alt_gr && !mac) {
        return None;
    }
    match key {
        Key::Named(named @ (Left | Right | Backspace | Delete)) if mods.alt && mac => press(*named, Some(InputBy::Word)),
        Key::Named(named) => press(*named, None),
        Key::Escape => (!shift && !mods.alt).then_some(TypingAction::Nav(ControlNav::Back)),
        Key::Text(text) if !text.is_empty() => Some(TypingAction::Text(text.clone())),
        _ => None,
    }
}

/// Whether a held key's repeats go to the phone: typing and moving do, a shortcut done once (copy,
/// back) does not.
pub fn repeats(action: &TypingAction) -> bool {
    match action {
        TypingAction::Text(_) => true,
        TypingAction::Key(op) => counts(op.key),
        TypingAction::Nav(_) | TypingAction::Paste => false,
    }
}

fn counts(key: InputKey) -> bool {
    !matches!(key, InputKey::SelectAll | InputKey::Copy | InputKey::Cut)
}

// ---- gathering --------------------------------------------------------------------

/// `text` in pieces of at most `max` UTF-16 units, never splitting a character.
pub fn text_pieces(text: &str, max: usize) -> Vec<&str> {
    let mut out = Vec::new();
    let (mut from, mut size) = (0, 0);
    for (at, c) in text.char_indices() {
        if size + c.len_utf16() > max && at > from {
            out.push(&text[from..at]);
            (from, size) = (at, 0);
        }
        size += c.len_utf16();
    }
    if from < text.len() {
        out.push(&text[from..]);
    }
    out
}

/// Adds `next` to the parts waiting to go: text joins the text before it (a take back of text not
/// sent yet is done here), and a key pressed again counts on the part before it, so a burst of
/// typing or a held key goes as one part.
pub fn add_op(ops: &mut Vec<InputOp>, next: InputOp) {
    match (ops.last_mut(), &next) {
        (Some(InputOp::Text { text: last, replace: before }), InputOp::Text { text, replace }) => {
            let back = replace.unwrap_or(0) as usize;
            let size = units(last);
            if back <= size && size - back + units(text) <= MAX_TEXT {
                last.truncate(cut_end(last, back).len());
                last.push_str(text);
                if last.is_empty() && before.is_none() {
                    ops.pop();
                }
                return;
            }
        }
        (Some(InputOp::Key { key: last, shift: last_shift, by: last_by, count: last_count }), InputOp::Key { key, shift, by, count })
            if last == key && last_shift.unwrap_or(false) == shift.unwrap_or(false) && last_by == by && counts(*key) =>
        {
            let total = last_count.unwrap_or(1) + count.unwrap_or(1);
            if total <= MAX_COUNT {
                *last_count = Some(total);
                return;
            }
        }
        _ => {}
    }
    match next {
        InputOp::Text { text, replace } => {
            let replace = replace.filter(|&n| n > 0);
            if !text.is_empty() || replace.is_some() {
                ops.push(InputOp::Text { text, replace });
            }
        }
        key => ops.push(key),
    }
}

/// The keyboard's input gathered for the phone. The first key goes at once; what is typed within
/// the frame after goes in one message, and what is typed while a message is on its way joins the
/// next one, so typing fast never queues up behind the phone.
///
/// [`Self::text`], [`Self::key`], [`Self::flush`] and [`Self::tick`] say `true` when the caller must
/// queue one send now, behind the requests before it. When that send's turn comes it takes what has
/// gathered with [`Self::take`].
#[derive(Debug)]
pub struct InputBatch {
    ops: Vec<InputOp>,
    due: Option<f64>,
    queued: bool,
    pace: Pace,
}

impl Default for InputBatch {
    fn default() -> Self {
        Self { ops: Vec::new(), due: None, queued: false, pace: Pace::new(FRAME_MS) }
    }
}

impl InputBatch {
    /// The display's frame, in ms: messages go no more often.
    pub fn set_frame(&mut self, ms: f64) {
        self.pace.every = ms;
    }

    /// `replace`: UTF-16 units before the cursor the text takes the place of.
    #[must_use]
    pub fn text(&mut self, text: &str, replace: u32, now: f64) -> bool {
        if text.is_empty() && replace == 0 {
            return false;
        }
        let mut replace = (replace > 0).then_some(replace);
        if text.is_empty() {
            add_op(&mut self.ops, InputOp::Text { text: String::new(), replace });
        }
        for piece in text_pieces(text, MAX_TEXT) {
            add_op(&mut self.ops, InputOp::Text { text: piece.into(), replace: replace.take() });
        }
        self.soon(now)
    }

    #[must_use]
    pub fn key(&mut self, op: KeyOp, now: f64) -> bool {
        add_op(&mut self.ops, op.into());
        self.soon(now)
    }

    /// Queues what has gathered now, ahead of a tap or a phone button that must come after it.
    #[must_use]
    pub fn flush(&mut self) -> bool {
        if self.queued || self.ops.is_empty() {
            return false;
        }
        self.due = None;
        self.queued = true;
        true
    }

    /// Drops what has gathered and not gone (control ended).
    pub fn clear(&mut self) {
        self.ops.clear();
        self.due = None;
    }

    pub fn due(&self) -> Option<f64> {
        self.due
    }

    #[must_use]
    pub fn tick(&mut self, now: f64) -> bool {
        self.due.is_some_and(|due| now >= due) && self.flush()
    }

    /// The queued send's turn came: what it carries. Empty when it was cleared meanwhile. What does
    /// not fit in one message goes with the next, at [`Self::due`].
    pub fn take(&mut self, now: f64) -> Vec<InputOp> {
        self.queued = false;
        self.pace.went(now);
        let mut size = 0;
        let mut fits = 0;
        for op in self.ops.iter().take(MAX_OPS) {
            size += if let InputOp::Text { text, .. } = op { units(text) } else { 0 };
            if fits > 0 && size > MAX_SEND_TEXT {
                break;
            }
            fits += 1;
        }
        let rest = self.ops.split_off(fits);
        self.due = (!rest.is_empty()).then(|| self.pace.next());
        std::mem::replace(&mut self.ops, rest)
    }

    fn soon(&mut self, now: f64) -> bool {
        if self.queued || self.ops.is_empty() {
            return false;
        }
        if self.pace.free(now) {
            return self.flush();
        }
        self.due = Some(self.pace.next());
        false
    }
}

// ---- the hidden field -------------------------------------------------------------

/// What changed in the hidden field since what was sent: UTF-16 units taken back from the end, and
/// the text added after.
pub fn field_change<'a>(sent: &str, value: &'a str) -> (u32, &'a str) {
    let same: usize = sent.chars().zip(value.chars()).take_while(|(a, b)| a == b).map(|(a, _)| a.len_utf8()).sum();
    (units(&sent[same..]) as u32, &value[same..])
}

/// The field holds no more than this; past it, only its last [`KEEP`] units stay.
pub const FIELD_MAX: usize = 200;
pub const KEEP: usize = 16;

/// The hidden field the keyboard types into, as the phone has it. The field gets what the computer's
/// input method makes (a composed word, an accent held, a picked emoji); [`Self::change`] says what
/// to send for its new value. The phone's cursor sits at the field's end, so after anything that
/// moves it (a key, a tap, a paste) the field starts again empty.
#[derive(Clone, Debug, Default)]
pub struct FieldText {
    sent: String,
    /// The input method is composing: nothing goes until it ends.
    pub composing: bool,
}

impl FieldText {
    /// The text and what it takes back for the field's new value, or `None` when there is nothing
    /// new or a composition is open.
    pub fn change(&mut self, value: &str) -> Option<(String, u32)> {
        if self.composing {
            return None;
        }
        let (replace, text) = field_change(&self.sent, value);
        let change = (replace > 0 || !text.is_empty()).then(|| (text.to_owned(), replace.min(MAX_REPLACE)));
        self.sent = value.to_owned();
        change
    }

    /// The phone's cursor moved: the field starts again empty. True when it held anything.
    pub fn reset(&mut self) -> bool {
        !std::mem::take(&mut self.sent).is_empty()
    }

    /// A shorter value for a long field, keeping its end so an accent can still replace the letter
    /// before it; `None` to keep it.
    pub fn keep(&mut self, value: &str) -> Option<String> {
        if self.composing || units(value) <= FIELD_MAX {
            return None;
        }
        self.sent = value[cut_end(value, KEEP).len()..].to_owned();
        Some(self.sent.clone())
    }
}

// ---- older phones -----------------------------------------------------------------

/// One older request for a part (phones that don't list `typing`).
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum LegacyStep {
    /// `control.text`
    Text(String),
    /// `control.key`
    Key(InputKey),
}

/// The parts as phones without typing take them: text as `control.text`, keys one press at a time as
/// `control.key`. Those phones can't select with Shift, move by word, undo or redo, so such keys go
/// plain or not at all, as before.
pub fn legacy_steps(ops: &[InputOp]) -> Vec<LegacyStep> {
    use InputKey::{PageDown, PageUp, Redo, Undo};
    let mut out: Vec<LegacyStep> = Vec::new();
    let press = |out: &mut Vec<LegacyStep>, key, n| out.extend((0..n).map(|_| LegacyStep::Key(key)));
    for op in ops {
        match op {
            InputOp::Text { text, replace } => {
                press(&mut out, InputKey::Backspace, replace.unwrap_or(0));
                match out.last_mut() {
                    _ if text.is_empty() => {}
                    Some(LegacyStep::Text(last)) if units(last) + units(text) <= MAX_TEXT => last.push_str(text),
                    _ => out.push(LegacyStep::Text(text.clone())),
                }
            }
            InputOp::Key { by: Some(_), .. } | InputOp::Key { key: Undo | Redo | PageUp | PageDown, .. } => {}
            InputOp::Key { key, count, .. } => press(&mut out, *key, count.unwrap_or(1)),
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use InputKey::*;

    const NONE: Mods = Mods { ctrl: false, meta: false, alt: false, shift: false };
    const SHIFT: Mods = Mods { shift: true, ..NONE };
    const CTRL: Mods = Mods { ctrl: true, ..NONE };
    const CMD: Mods = Mods { meta: true, ..NONE };
    const ALT: Mods = Mods { alt: true, ..NONE };

    const fn shifted(mods: Mods) -> Mods {
        Mods { shift: true, ..mods }
    }
    fn t(text: &str) -> Key {
        Key::Text(text.into())
    }
    fn types(text: &str) -> Option<TypingAction> {
        Some(TypingAction::Text(text.into()))
    }
    fn does(key: InputKey, shift: bool, by: Option<InputBy>) -> Option<TypingAction> {
        Some(TypingAction::Key(KeyOp { key, shift, by }))
    }
    fn plain(key: InputKey) -> Option<TypingAction> {
        does(key, false, None)
    }

    fn check(mac: bool, rows: Vec<(Key, Mods, Option<TypingAction>)>) {
        for (key, mods, want) in rows {
            assert_eq!(typing_key(&key, mods, mac), want, "{key:?} {mods:?} mac {mac}");
        }
    }

    #[test]
    fn characters_are_text_named_keys_are_keys_escape_is_back() {
        for mac in [true, false] {
            check(
                mac,
                vec![
                    (t("a"), NONE, types("a")),
                    (t("A"), SHIFT, types("A")),
                    (t("😀"), NONE, types("😀")),
                    (Key::Named(Backspace), NONE, plain(Backspace)),
                    (Key::Named(Enter), SHIFT, does(Enter, true, None)),
                    (Key::Named(PageDown), NONE, plain(PageDown)),
                    (Key::Named(Left), SHIFT, does(Left, true, None)),
                    (Key::Escape, NONE, Some(TypingAction::Nav(ControlNav::Back))),
                    (Key::Escape, SHIFT, None),
                    (Key::Other, NONE, None),
                    (Key::Modifier, SHIFT, None),
                ],
            );
        }
    }

    #[test]
    fn on_a_mac_command_is_the_shortcut_key_and_option_moves_by_word() {
        use InputBy::*;
        check(
            true,
            vec![
                (t("a"), CMD, plain(SelectAll)),
                (t("c"), CMD, plain(Copy)),
                (t("x"), CMD, plain(Cut)),
                (t("v"), CMD, Some(TypingAction::Paste)),
                (t("z"), CMD, plain(Undo)),
                (t("Z"), shifted(CMD), plain(Redo)),
                (t("y"), CMD, None),
                (Key::Named(Left), CMD, plain(Home)),
                (Key::Named(Right), shifted(CMD), does(End, true, None)),
                (Key::Named(Up), CMD, does(Home, false, Some(Doc))),
                (Key::Named(Down), shifted(CMD), does(End, true, Some(Doc))),
                (Key::Named(Backspace), CMD, does(Backspace, false, Some(Line))),
                (Key::Named(Left), ALT, does(Left, false, Some(Word))),
                (Key::Named(Right), shifted(ALT), does(Right, true, Some(Word))),
                (Key::Named(Backspace), ALT, does(Backspace, false, Some(Word))),
                // Option with a letter types a character.
                (t("∂"), ALT, types("∂")),
                // Ctrl is not the shortcut key on a Mac.
                (t("a"), CTRL, None),
                // The emoji picker.
                (t(" "), Mods { ctrl: true, ..CMD }, None),
            ],
        );
    }

    #[test]
    fn elsewhere_ctrl_is_the_shortcut_key_and_moves_by_word() {
        use InputBy::*;
        check(
            false,
            vec![
                (t("a"), CTRL, plain(SelectAll)),
                (t("v"), CTRL, Some(TypingAction::Paste)),
                (t("z"), CTRL, plain(Undo)),
                (t("y"), CTRL, plain(Redo)),
                (t("Z"), shifted(CTRL), plain(Redo)),
                (Key::Named(Left), CTRL, does(Left, false, Some(Word))),
                (Key::Named(Right), shifted(CTRL), does(Right, true, Some(Word))),
                (Key::Named(Delete), CTRL, does(Delete, false, Some(Word))),
                (Key::Named(Home), CTRL, does(Home, false, Some(Doc))),
                // AltGr types characters; Alt alone and the Windows key are the computer's.
                (t("@"), Mods { alt: true, ..CTRL }, types("@")),
                (t("f"), ALT, None),
                (Key::Named(Left), ALT, None),
                (t("."), CMD, None),
            ],
        );
    }

    #[test]
    fn the_window_keeps_its_own_shortcuts() {
        for (mac, mods) in [(true, CMD), (false, CTRL)] {
            check(
                mac,
                vec![
                    (t("s"), mods, None),
                    (t("w"), mods, None),
                    (t("q"), mods, None),
                    (t("1"), mods, None),
                    (t("R"), shifted(mods), None),
                    (t("A"), shifted(mods), None),
                    (t("C"), shifted(mods), None),
                ],
            );
        }
    }

    #[test]
    fn held_keys_repeat_except_shortcuts_done_once_and_phone_buttons() {
        for (action, want) in [
            (types("a"), true),
            (plain(Backspace), true),
            (plain(Undo), true),
            (plain(Copy), false),
            (Some(TypingAction::Nav(ControlNav::Back)), false),
            (Some(TypingAction::Paste), false),
        ] {
            assert_eq!(repeats(&action.unwrap()), want);
        }
    }

    fn text(text: &str, replace: u32) -> InputOp {
        InputOp::Text { text: text.into(), replace: (replace > 0).then_some(replace) }
    }
    fn key(key: InputKey, count: u32) -> InputOp {
        InputOp::Key { key, shift: None, by: None, count: (count > 1).then_some(count) }
    }
    fn added(ops: impl IntoIterator<Item = InputOp>) -> Vec<InputOp> {
        let mut out = Vec::new();
        ops.into_iter().for_each(|op| add_op(&mut out, op));
        out
    }

    #[test]
    fn text_joins_text_a_held_key_counts_up_and_order_is_kept() {
        let left = InputOp::Key { key: Left, shift: Some(true), by: None, count: None };
        assert_eq!(
            added([text("he", 0), text("llo", 0), key(Backspace, 1), key(Backspace, 1), left.clone(), key(Left, 1), text("!", 0)]),
            [text("hello", 0), key(Backspace, 2), left, key(Left, 1), text("!", 0)]
        );
        assert_eq!(added([key(Copy, 1), key(Copy, 1)]), [key(Copy, 1), key(Copy, 1)]);
        assert_eq!(added((0..MAX_COUNT + 3).map(|_| key(Right, 1))), [key(Right, MAX_COUNT), key(Right, 3)]);
    }

    #[test]
    fn an_accent_that_replaces_a_letter_not_sent_yet_replaces_it_here() {
        assert_eq!(added([text("cafe", 0), text("é", 1)]), [text("café", 0)]);
        // Taking back more than is waiting goes as its own part.
        assert_eq!(added([text("café", 0), text("x", 9)]), [text("café", 0), text("x", 9)]);
        assert_eq!(added([text("a😀", 0), text("", 2)]), [text("a", 0)]);
        assert_eq!(added([text("a", 0), text("", 1)]), []);
    }

    #[test]
    fn long_text_goes_in_pieces_that_never_split_a_character() {
        let long = format!("{}😀b", "a".repeat(MAX_TEXT - 1));
        assert_eq!(text_pieces(&long, MAX_TEXT), [&long[..MAX_TEXT - 1], "😀b"]);
    }

    #[test]
    fn the_first_key_goes_at_once_and_what_comes_while_it_is_on_its_way_joins_the_next() {
        let mut b = InputBatch::default();
        b.set_frame(16.0);
        assert!(b.text("h", 0, 0.0));
        // More typing before the queued send's turn comes goes with it.
        assert!(!b.text("i", 0, 1.0));
        assert_eq!(b.take(2.0), [text("hi", 0)]);
        // The rest of the frame gathers.
        assert!(!b.key(KeyOp::new(Backspace), 5.0));
        assert!(!b.key(KeyOp::new(Backspace), 9.0));
        assert_eq!(b.due(), Some(18.0));
        assert!(!b.tick(17.0));
        assert!(b.tick(18.0));
        assert_eq!(b.take(18.0), [key(Backspace, 2)]);
        assert_eq!(b.due(), None);
    }

    #[test]
    fn what_was_typed_goes_ahead_of_a_tap_and_a_clear_drops_it() {
        let mut b = InputBatch::default();
        assert!(b.text("a", 0, 0.0));
        b.take(0.0);
        assert!(!b.text("x", 0, 1.0));
        assert!(b.flush());
        assert!(!b.flush());
        assert_eq!(b.take(1.0), [text("x", 0)]);
        assert!(!b.tick(100.0));
        assert!(b.text("y", 0, 100.0));
        b.clear();
        assert_eq!(b.take(101.0), []);
        assert!(b.text("z", 0, 200.0));
    }

    #[test]
    fn a_huge_burst_goes_over_several_messages() {
        let mut b = InputBatch::default();
        let mut sends = 0;
        for i in 0..MAX_OPS + 10 {
            sends += usize::from(b.key(KeyOp::new(if i % 2 == 0 { Right } else { Left }), 0.0));
        }
        assert_eq!((sends, b.take(0.0).len()), (1, MAX_OPS));
        let due = b.due().unwrap();
        assert!(b.tick(due));
        assert_eq!(b.take(due).len(), 10);
        // A long paste is cut by its text too.
        assert!(b.text(&"a".repeat(MAX_SEND_TEXT + 1), 0, 1000.0));
        assert_eq!(b.take(1000.0).len(), MAX_SEND_TEXT / MAX_TEXT);
        assert!(b.due().is_some());
    }

    #[test]
    fn a_change_is_what_was_taken_back_from_the_end_and_what_was_added() {
        for (sent, value, want) in [
            ("", "नमस्ते", (0, "नमस्ते")),
            ("cafe", "café", (1, "é")),
            ("e", "e\u{301}", (0, "\u{301}")),
            ("abc", "abc", (0, "")),
            // An emoji's two halves go together.
            ("😀", "😃", (2, "😃")),
        ] {
            assert_eq!(field_change(sent, value), want);
        }
    }

    #[test]
    fn composed_text_goes_once_when_the_composition_ends() {
        let mut f = FieldText { composing: true, ..FieldText::default() };
        assert_eq!(f.change("n"), None);
        assert_eq!(f.change("नम"), None);
        f.composing = false;
        assert_eq!(f.change("नमस्ते"), Some(("नमस्ते".into(), 0)));
        assert_eq!(f.change("नमस्ते "), Some((" ".into(), 0)));
        f.reset();
        // An accent held down on a Mac replaces the letter typed before it.
        assert_eq!(f.change("e"), Some(("e".into(), 0)));
        assert_eq!(f.change("é"), Some(("é".into(), 1)));
    }

    #[test]
    fn a_long_field_keeps_its_end_and_keeps_sending_only_what_is_new() {
        let mut f = FieldText::default();
        let long = format!("{}bc", "a".repeat(FIELD_MAX));
        f.change(&long);
        let kept = f.keep(&long).unwrap();
        assert_eq!(kept, long[long.len() - KEEP..]);
        assert_eq!(f.change(&format!("{kept}d")), Some(("d".into(), 0)));
        assert_eq!(f.keep("short"), None);
    }

    #[test]
    fn phones_without_typing_get_text_and_plain_keys_one_by_one() {
        let steps = legacy_steps(&[
            text("cafe", 0),
            text("é", 1),
            key(Backspace, 2),
            InputOp::Key { key: Left, shift: Some(true), by: None, count: None },
            InputOp::Key { key: Left, shift: None, by: Some(InputBy::Word), count: None },
            key(Undo, 1),
            key(Copy, 1),
        ]);
        use LegacyStep::{Key as K, Text as T};
        assert_eq!(steps, [T("cafe".into()), K(Backspace), T("é".into()), K(Backspace), K(Backspace), K(Left), K(Copy)]);
    }
}
