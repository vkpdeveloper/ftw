//! Markdown split into parts that parse alone exactly as they do together.

/// A definition or a raw HTML block anywhere can reach across blank lines, so then nothing is split.
fn needs_whole(line: &str) -> bool {
    let definition = line.match_indices("]:").any(|(at, _)| line[..at].rfind('[') > line[..at].rfind(']'));
    definition || line.trim_start_matches([' ', '>']).starts_with('<')
}

/// The run of three or more backticks or tildes that opens or closes a code block.
fn fence_of(line: &str) -> Option<&str> {
    let start = line.trim_start_matches(' ');
    if line.len() - start.len() > 3 {
        return None;
    }
    let mark = start.chars().next().filter(|c| matches!(c, '`' | '~'))?;
    let run = &start[..start.len() - start.trim_start_matches(mark).len()];
    (run.len() >= 3).then_some(run)
}

fn is_list_item(line: &str) -> bool {
    let after = match line.strip_prefix(['*', '+', '-']) {
        Some(after) => after,
        None => {
            let after = line.trim_start_matches(|c: char| c.is_ascii_digit());
            let digits = line.len() - after.len();
            match after.strip_prefix(['.', ')']) {
                Some(after) if (1..=9).contains(&digits) => after,
                _ => return false,
            }
        }
    };
    after.is_empty() || after.starts_with(char::is_whitespace)
}

/// `text` in parts, so an answer still streaming in parses only its last part again. Joined, the
/// parts are the text. It is cut only where a blank line ends every open block for sure: the next
/// line starts at the margin and cannot continue a list, and no fence is open.
pub fn markdown_blocks(text: &str) -> Vec<&str> {
    if text.split('\n').any(needs_whole) {
        return vec![text];
    }
    let mut parts = vec![];
    let mut start = 0;
    let mut fence: Option<&str> = None;
    let mut lines = text.split('\n').peekable();
    let mut at = 0;
    while let Some(line) = lines.next() {
        let line_start = at;
        at += line.len() + 1;
        if let Some(open) = fence {
            // As long as the opening one or longer, of the same mark, and alone on its line.
            if fence_of(line).is_some_and(|close| close.starts_with(open) && line.trim() == close) {
                fence = None;
            }
            continue;
        }
        fence = fence_of(line);
        if fence.is_some() || !line.trim().is_empty() || line_start == start {
            continue;
        }
        let ends = lines.peek().is_some_and(|next| next.starts_with(|c: char| !c.is_whitespace()) && !is_list_item(next));
        if ends {
            parts.push(&text[start..at]);
            start = at;
        }
    }
    parts.push(&text[start..]);
    parts
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn splits_ordinary_answers_at_blank_lines() {
        let text = "Plain answer.\n\nSecond paragraph with **bold**.\n\n# Heading\n\nText after.";
        assert_eq!(markdown_blocks(text), ["Plain answer.\n\n", "Second paragraph with **bold**.\n\n", "# Heading\n\n", "Text after."]);
        assert_eq!(markdown_blocks("Para\n\n    indented code\n\n    more\n\nBack"), ["Para\n\n    indented code\n\n    more\n\n", "Back"]);
        assert_eq!(markdown_blocks(""), [""]);
    }

    #[test]
    fn a_fence_stays_whole_until_it_closes() {
        let text = "Code:\n\n```ts\nconst a = 1\n\nconst b = 2\n```\n\nAfter the code.\n\n~~~\nx\n\ny\n~~~";
        assert_eq!(
            markdown_blocks(text),
            ["Code:\n\n", "```ts\nconst a = 1\n\nconst b = 2\n```\n\n", "After the code.\n\n", "~~~\nx\n\ny\n~~~"]
        );
        assert_eq!(markdown_blocks("````\na\n\n```\n\nb"), ["````\na\n\n```\n\nb"]);
    }

    #[test]
    fn a_list_goes_on_across_blank_lines() {
        assert_eq!(markdown_blocks("1. one\n\n2. two\n\nAfter."), ["1. one\n\n2. two\n\n", "After."]);
        assert_eq!(
            markdown_blocks("Body\n\n+ plus\n\n* star\n\n  in the item\n\nBye"),
            ["Body\n\n+ plus\n\n* star\n\n  in the item\n\n", "Bye"]
        );
    }

    #[test]
    fn definitions_and_html_reach_everywhere_so_nothing_is_split() {
        for whole in
            ["See [the docs][d].\n\nMore.\n\n[d]: https://example.com", "Text\n\n<div>\n\nhtml\n\n</div>\n\nEnd", "a\n\n> <b>\n\nc"]
        {
            assert_eq!(markdown_blocks(whole), [whole]);
        }
        assert_eq!(markdown_blocks("a]: b\n\nc").len(), 2);
    }
}
