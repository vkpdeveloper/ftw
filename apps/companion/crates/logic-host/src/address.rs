//! A phone's address typed by hand.

/// The port the phone's CalmOS listens on.
pub const PHONE_PORT: u16 = 47811;

/// Starts the key of a candidate the person typed.
pub const ADDRESS_KEY: &str = "addr:";

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Target {
    pub host: String,
    pub port: u16,
}

/// Reads `192.168.1.20`, `pixel.tail1234.ts.net:4000` or `[fd7a:115c:a1e0::1]`; `None` for text that
/// is not an address.
pub fn address_target(text: &str) -> Option<Target> {
    let input = text.trim();
    let (host, port) = if let Some(rest) = input.strip_prefix('[') {
        let (host, after) = rest.split_once(']')?;
        let fits = !host.is_empty() && host.chars().all(|c| c.is_ascii_hexdigit() || matches!(c, ':' | '.'));
        let port = if after.is_empty() { None } else { Some(after.strip_prefix(':')?) };
        (fits.then_some(host)?, port)
    } else {
        let (host, port) = input.split_once(':').map_or((input, None), |(host, port)| (host, Some(port)));
        (Some(host).filter(|host| is_host(host))?, port)
    };
    let port = match port {
        None => PHONE_PORT,
        Some(digits) if digits.bytes().all(|b| b.is_ascii_digit()) => digits.parse().ok().filter(|port| *port > 0)?,
        Some(_) => return None,
    };
    Some(Target { host: host.into(), port })
}

fn is_host(host: &str) -> bool {
    if !host.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-'))
        || host.starts_with(['.', '-'])
        || host.ends_with('.')
        || !host.contains(|c: char| c.is_ascii_alphanumeric())
    {
        return false;
    }
    let numeric = host.chars().all(|c| c.is_ascii_digit() || c == '.');
    let groups: Vec<&str> = host.split('.').collect();
    !numeric || (groups.len() == 4 && groups.iter().all(|group| (1..=3).contains(&group.len())))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_typed_address_pairs_on_the_phones_port_unless_it_names_one() {
        for (text, host, port) in [
            (" 192.168.1.20 ", "192.168.1.20", PHONE_PORT),
            ("pixel.tail1234.ts.net:4000", "pixel.tail1234.ts.net", 4000),
            ("[fd7a:115c:a1e0::1]", "fd7a:115c:a1e0::1", PHONE_PORT),
            ("[fd7a::1]:4000", "fd7a::1", 4000),
        ] {
            assert_eq!(address_target(text), Some(Target { host: host.into(), port }));
        }
    }

    #[test]
    fn text_that_is_not_an_address_is_refused() {
        for text in [
            "",
            "my phone",
            "192.168.1",
            "http://192.168.1.20",
            "pixel:99999",
            "pixel:0",
            "pixel:",
            "pixel:+80",
            ".local",
            "-",
            "[::1",
            "[]",
            "fd7a::1",
        ] {
            assert_eq!(address_target(text), None, "{text:?}");
        }
    }
}
