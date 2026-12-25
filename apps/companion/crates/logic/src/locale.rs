//! The system's locale as a clean tag.

/// A BCP 47 tag in its usual casing, or `None` for the default.
///
/// Systems hand out tags that are not one: macOS gives ICU tags like "en-US@rg=inzzzz" when the
/// region differs from the language's, and POSIX gives "en_IN.UTF-8".
pub fn safe_locale(tag: &str) -> Option<String> {
    let base = tag.trim().split(['@', '.']).next()?.replace('_', "-");
    if base == "C" || base == "POSIX" {
        return None;
    }
    let mut parts = base.split('-').peekable();
    let alpha = |s: &str| s.bytes().all(|b| b.is_ascii_alphabetic());
    let alnum = |s: &str| s.bytes().all(|b| b.is_ascii_alphanumeric());

    let language = parts.next().filter(|s| alpha(s) && matches!(s.len(), 2..=3 | 5..=8))?;
    let mut out = language.to_ascii_lowercase();
    if let Some(script) = parts.next_if(|s| s.len() == 4 && alpha(s)) {
        out.push('-');
        out.push_str(&script[..1].to_ascii_uppercase());
        out.push_str(&script[1..].to_ascii_lowercase());
    }
    if let Some(region) = parts.next_if(|s| (s.len() == 2 && alpha(s)) || (s.len() == 3 && s.bytes().all(|b| b.is_ascii_digit()))) {
        let region = region.to_ascii_uppercase();
        out.push('-');
        out.push_str(if region == "UK" { "GB" } else { &region });
    }
    while let Some(variant) =
        parts.next_if(|s| alnum(s) && (matches!(s.len(), 5..=8) || (s.len() == 4 && s.as_bytes()[0].is_ascii_digit())))
    {
        out.push('-');
        out.push_str(&variant.to_ascii_lowercase());
    }
    // Extensions: a single character, then at least one part.
    while let Some(single) = parts.next() {
        if single.len() != 1 || !alnum(single) {
            return None;
        }
        let private = single.eq_ignore_ascii_case("x");
        let shortest = if private { 1 } else { 2 };
        out.push('-');
        out.push_str(&single.to_ascii_lowercase());
        let mut any = false;
        while let Some(part) = parts.next_if(|s| alnum(s) && (shortest..=8).contains(&s.len())) {
            out.push('-');
            out.push_str(&part.to_ascii_lowercase());
            any = true;
        }
        if !any {
            return None;
        }
    }
    Some(out)
}

/// The locale this computer is set to. On Linux the variables are read in the order Chromium reads them.
pub fn system_locale() -> Option<String> {
    #[cfg(any(target_os = "macos", windows))]
    return sys_locale::get_locale().as_deref().and_then(safe_locale);
    #[cfg(not(any(target_os = "macos", windows)))]
    ["LANGUAGE", "LC_ALL", "LC_MESSAGES", "LANG"]
        .iter()
        .filter_map(|name| std::env::var(name).ok())
        .find(|value| !value.is_empty())
        .and_then(|value| value.split(':').next().and_then(safe_locale))
}

#[cfg(test)]
mod tests {
    use super::safe_locale;

    #[test]
    fn systems_tags_become_plain_ones() {
        let cases = [
            ("en-US@rg=inzzzz", Some("en-US")),
            ("en_US@rg=inzzzz", Some("en-US")),
            ("en_IN.UTF-8", Some("en-IN")),
            ("de_DE.UTF-8@euro", Some("de-DE")),
            ("en-GB", Some("en-GB")),
            ("zh-Hant-TW", Some("zh-Hant-TW")),
            ("en-us", Some("en-US")),
            ("en-US-u-hc-h23", Some("en-US-u-hc-h23")),
            ("C", None),
            ("C.UTF-8", None),
            ("POSIX", None),
            ("", None),
            ("   ", None),
            ("!!not a locale!!", None),
            ("en-US-x", None),
            ("@rg=inzzzz", None),
            ("x", None),
            ("12345", None),
        ];
        for (tag, want) in cases {
            assert_eq!(safe_locale(tag).as_deref(), want, "{tag}");
        }
    }
}
