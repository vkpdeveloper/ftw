use std::path::PathBuf;

use rune::{El, FileDialogOptions, SurfaceFit, TextEdit, Tx, auto_grow, col, edit_access, el, row};

use super::files::{Draft, Picked, add_drafts, chip_words};
use crate::icons::{ADD_01, ARROW_UP_02, CANCEL_01, IMAGE_01};
use crate::kit::{Parts, media, settles};
use crate::{Look, Ui, motion};

/// What is being written: keep one in the page's state.
#[derive(Default)]
pub struct Compose {
    pub edit: TextEdit,
    pub drafts: Vec<Draft>,
    /// Why the last file was refused, for the page to show. Sending clears it.
    pub problem: Option<String>,
}

impl Compose {
    /// There is something to send.
    pub fn ready(&self) -> bool {
        !self.edit.text.trim().is_empty() || !self.drafts.is_empty()
    }

    /// Takes the words and files to send, and empties the composer.
    pub fn take(&mut self) -> (String, Vec<Draft>) {
        let text = self.edit.text.trim().to_owned();
        self.edit.replace_text("");
        self.problem = None;
        (text, std::mem::take(&mut self.drafts))
    }
}

type Of = fn(&mut Ui) -> &mut Compose;

impl Ui {
    /// Adds files dropped on the page to its composer. Their sizes are read off the UI thread.
    pub fn attach(&self, paths: Vec<PathBuf>, of: Of) {
        let later = self.later();
        let read = move || {
            let picked = paths.into_iter().filter_map(|path| {
                let info = std::fs::metadata(&path).ok().filter(std::fs::Metadata::is_file)?;
                Some(Picked { path, size: info.len() })
            });
            let picked: Vec<_> = picked.collect();
            later(Box::new(move |ui, tx| {
                let compose = of(ui);
                compose.problem = add_drafts(picked, &mut compose.drafts);
                tx.animated();
            }));
        };
        let _ = rune::task::spawn("calm-attach", read);
    }
}

/// The phone's composer: "+" inside the pill, a field that grows, and a round send button that fills when there is
/// something to send. `of` finds the page's [`Compose`].
pub struct Composer<'a> {
    look: Look,
    key: String,
    compose: &'a Compose,
    of: Of,
    placeholder: String,
    busy: bool,
    autofocus: bool,
}

impl Look {
    pub fn composer<'a>(self, key: &str, compose: &'a Compose, of: Of) -> Composer<'a> {
        Composer { look: self, key: key.to_owned(), compose, of, placeholder: String::new(), busy: false, autofocus: false }
    }
}

impl Composer<'_> {
    #[must_use]
    pub fn placeholder(mut self, words: impl Into<String>) -> Self {
        self.placeholder = words.into();
        self
    }

    /// An answer is on its way: writing works, sending waits.
    #[must_use]
    pub fn busy(mut self, busy: bool) -> Self {
        self.busy = busy;
        self
    }

    #[must_use]
    pub fn autofocus(mut self) -> Self {
        self.autofocus = true;
        self
    }

    /// `send` runs only when there is something to send and no answer is on its way.
    pub fn el(self, ui: &Ui, send: fn(&mut Ui, &mut Tx)) -> El {
        let Self { look, key, compose, of, placeholder, busy, autofocus } = self;
        let ready = compose.ready() && !busy;
        let style = look.style(15.5).lh(22.5);
        let field = look
            .field_input(&compose.edit, style, format!("{key}-field"), &placeholder, edit_access(move |ui: &mut Ui| &mut of(ui).edit))
            .on_submit(move |ui: &mut Ui, tx| {
                if ready {
                    send(ui, tx);
                }
            })
            .spellcheck(true)
            .w_full()
            .py(7.75)
            .when(autofocus, El::autofocus);
        let add = motion::pressable(el().key("add").size(38.0, 38.0).radius(19.0).center())
            .role("button")
            .label("Add photos or files")
            .help("Add photos or files")
            .hover_group()
            .hover_fill(look.ink_at(0.08))
            .child(look.icon(&ADD_01, 21.0).color(look.ink_at(0.7)).group_color(look.ink))
            .on_press(move |ui: &mut Ui, tx: &mut Tx| pick(ui, tx, of));
        let button = if ready { look.round_button_on(&ARROW_UP_02, "Send", 38.0) } else { look.round_button(&ARROW_UP_02, "Send", 38.0) };
        // Named, so the file chips coming in above it do not take the keyboard away from its buttons.
        let line = row()
            .key("line")
            .w_full()
            .min_h(52.0)
            .padding(7.0)
            .gap(4.0)
            .items_end()
            .child(add)
            .child(col().grow(1.0).min_w(0.0).pl(4.0).child(auto_grow(field, 1, 8)))
            .child(button.key("send").press_if(ready, send));
        let files = (!compose.drafts.is_empty()).then(|| {
            let drafts = compose.drafts.iter().map(|draft| self::draft(ui, look, draft, of));
            row().key("drafts").w_full().scroll_x().gap(8.0).px(12.0).pt(12.0).children(drafts)
        });
        look.field_box(col().key(key).w_full().radius(26.0), compose.edit.focused).maybe(files).child(line)
    }
}

fn pick(_ui: &mut Ui, tx: &mut Tx, of: Of) {
    let kinds =
        ["png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "avif", "heic", "heif", "tif", "tiff", "pdf", "txt", "md", "csv", "json"];
    let options = FileDialogOptions::new().filter("Photos and files", &kinds);
    tx.open_files(options, move |ui: &mut Ui, answer, _| {
        if let Ok(Some(paths)) = answer {
            ui.attach(paths, of);
        }
    });
}

fn draft(ui: &Ui, look: Look, draft: &Draft, of: Of) -> El {
    let shown = if draft.image {
        let tile = el().size(64.0, 64.0).radius(12.0).clip_rounded(12.0).center().fill(look.ink_at(0.08)).role("img").label(&*draft.name);
        match ui.local_image(&draft.path) {
            Some(picture) => tile.child(media::shown(&picture, SurfaceFit::Fill)),
            None => settles(tile).child(look.icon(&IMAGE_01, 22.0).color(look.muted)),
        }
    } else {
        look.file_chip(&draft.name, &chip_words(&draft.name, draft.size), None)
    };
    let path = draft.path.clone();
    let remove = el()
        .key("remove")
        .pin(None, Some(-6.0), Some(-6.0), None)
        .size(20.0, 20.0)
        .radius(10.0)
        .center()
        .fill(look.ink)
        .role("button")
        .label(format!("Remove {}", draft.name))
        .help("Remove")
        .child(look.icon(&CANCEL_01, 12.0).color(look.bg).icon_stroke_scale(1.33))
        .on_press(move |ui: &mut Ui| of(ui).drafts.retain(|draft| draft.path != path));
    motion::row(el().key(format!("draft-{}", draft.path.display())).w_fit(), 0).child(shown).child(remove)
}
