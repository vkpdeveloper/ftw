//! Answer text as the phone's chat renders it: CommonMark plus tables, in the app's look.

use calm_types::{Action, WindowKind};
use rune::{Color, El, Family, TextStyle, Tx};
use rune_kit_core::{Markdown, MarkdownStyle};

use crate::{Look, Ui};

impl Look {
    /// `font` is the size and line height of its text (`look.style(15.5).lh(24.8)`), `key` keeps it apart from the
    /// other texts in the window. While `streaming`, finished blocks keep their parse and only the last is read again.
    pub fn markdown(self, key: impl Into<String>, text: &str, font: TextStyle, streaming: bool) -> El {
        Markdown::new(text)
            .key(key)
            .selectable(true)
            .streaming(streaming)
            .streaming_motion(false)
            .stable_block_paths(true)
            .scroll_wide(true)
            .wrap_anywhere(true)
            .autolink(true)
            .link_targets(is_web)
            // Links open in the browser, never inside the app.
            .on_link_tx(|ui: &mut Ui, url: &str, _: &mut Tx| ui.act(WindowKind::Main, Action::OpenExternal { url: url.to_owned() }))
            .on_link_key("open")
            .render(&self.markdown_style(font))
            .w_full()
    }

    fn markdown_style(self, font: TextStyle) -> MarkdownStyle {
        let em = font.size;
        let heading = |size: f32| TextStyle { size, weight: 700.0, ..font }.lh(size * 1.38);
        let code = if self.glass.is_some() { self.strong } else { self.surface };
        MarkdownStyle::neutral(self.dark)
            .text(self.ink)
            .muted(self.ink_at(0.55))
            .link(self.ink)
            .link_underline(self.ink_at(0.35))
            .body_font(font)
            .heading_font(1, heading(em * 1.11))
            .heading_font(2, heading(em))
            .heading_font(3, heading(em))
            .heading_margin(1, em, em * 0.4)
            .heading_margin(2, em, em * 0.4)
            .heading_margin(3, em, em * 0.4)
            .heading_color(self.ink)
            .paragraph_margin(em * 0.7, em * 0.7)
            .strong_weight(700.0)
            .list(em * 1.3, em * 0.3)
            .list_margin(em * 0.7, em * 0.7)
            .list_markers_outside(true)
            .inline_code_bg(code)
            .inline_code_font(0.86, 400.0)
            .inline_code_pad(em * 0.86 * 0.35)
            .shortcut_keycaps(false)
            .code_block(self.surface, self.glass.map_or(Color::TRANSPARENT, |glass| glass.edge))
            .code_block_font(TextStyle::new(em * 0.86, 400.0).lh(em * 0.86 * 1.5).family(Family::Mono))
            .code_block_padding(14.0, 12.0)
            .code_block_radius(14.0)
            .code_margin(em * 0.7, em * 0.7)
            .syntax_highlight(false)
            .quote(self.ink_at(0.25), 2.0, 12.0, self.ink_at(0.75))
            .quote_margin(em * 0.7, em * 0.7)
            .rule(self.ink_at(0.12))
            .rule_margin(em, em)
            .table_outline(None)
            .table_rules(self.ink_at(0.1))
            .table_header_fill(Color::TRANSPARENT)
            .table_header_weight(700.0)
            .table_font(TextStyle { size: em * 0.93, ..font }.lh(font.line_px() * 0.93))
            .table_cell_padding(6.0, 6.0)
            .table_flush_left(true)
            .table_margin(em * 0.7, em * 0.7)
            .selection(self.ink_at(0.25))
    }
}

/// The only addresses an answer may open.
fn is_web(url: &str) -> bool {
    url.split_once(':').is_some_and(|(scheme, _)| scheme.eq_ignore_ascii_case("http") || scheme.eq_ignore_ascii_case("https"))
}

#[cfg(test)]
mod tests {
    #[test]
    fn only_web_links_open() {
        for (url, opens) in [
            ("https://a.b", true),
            ("HTTP://a.b", true),
            ("file:///etc/passwd", false),
            ("javascript:alert(1)", false),
            ("a.b", false),
            ("httpsx:a", false),
        ] {
            assert_eq!(super::is_web(url), opens, "{url}");
        }
    }
}
