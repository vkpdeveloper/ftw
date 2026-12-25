//! The folders in Phone files' sidebar, per phone. The four every phone has are only what it starts
//! with: they can be taken off like any other.

use serde_json::Value;

pub fn start_pins(home: &str) -> Vec<String> {
    ["Download", "DCIM", "Documents", "Pictures"].map(|name| format!("{home}/{name}")).to_vec()
}

fn push_new(pins: &mut Vec<String>, path: String) {
    if !pins.contains(&path) {
        pins.push(path);
    }
}

/// What was kept, or the four to start with when nothing readable was.
pub fn read_pins(kept: Option<&str>, home: &str) -> Vec<String> {
    let Some(Value::Array(list)) = kept.and_then(|kept| serde_json::from_str(kept).ok()) else { return start_pins(home) };
    let mut pins = vec![];
    for path in list.iter().filter_map(Value::as_str).filter(|path| path.starts_with('/')) {
        push_new(&mut pins, path.to_owned());
    }
    pins
}

pub fn toggle_pin(pins: &mut Vec<String>, path: &str) {
    match pins.iter().position(|p| p == path) {
        Some(at) => drop(pins.remove(at)),
        None => pins.push(path.to_owned()),
    }
}

/// A folder that got a new path takes its pin, and those of folders inside it, along. False when none is touched.
pub fn move_pins(pins: &mut Vec<String>, from: &str, to: &str) -> bool {
    let inside =
        |pin: &str| pin.strip_prefix(from).filter(|rest| rest.is_empty() || rest.starts_with('/')).map(|rest| format!("{to}{rest}"));
    if !pins.iter().any(|pin| inside(pin).is_some()) {
        return false;
    }
    for pin in std::mem::take(pins) {
        push_new(pins, inside(&pin).unwrap_or(pin));
    }
    true
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PinLabel {
    pub path: String,
    pub name: String,
    /// The folder it is in, when another pin has that name too.
    pub inside: Option<String>,
}

pub fn pin_labels(pins: &[String]) -> Vec<PinLabel> {
    let named: Vec<(&str, Option<&str>)> = pins
        .iter()
        .map(|path| {
            let mut parts = path.rsplit('/').filter(|part| !part.is_empty());
            (parts.next().unwrap_or_default(), parts.next())
        })
        .collect();
    let label = |(path, &(name, inside)): (&String, &(&str, Option<&str>))| {
        let shared = named.iter().filter(|(other, _)| *other == name).count() > 1;
        PinLabel { path: path.clone(), name: name.to_owned(), inside: inside.filter(|_| shared).map(str::to_owned) }
    };
    pins.iter().zip(&named).map(label).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    const HOME: &str = "/storage/emulated/0";

    fn pins(list: &[&str]) -> Vec<String> {
        list.iter().map(|&p| p.into()).collect()
    }

    #[test]
    fn starts_with_the_four_folders_and_an_empty_list_stays_empty() {
        assert_eq!(read_pins(None, HOME), start_pins(HOME));
        assert_eq!(read_pins(Some("nonsense"), HOME), start_pins(HOME));
        assert_eq!(read_pins(Some("[]"), HOME), pins(&[]));
        assert_eq!(read_pins(Some(r#"["/a",3,"b","/a"]"#), HOME), ["/a"]);
    }

    #[test]
    fn a_folder_pins_and_unpins() {
        let mut list = pins(&["/a"]);
        toggle_pin(&mut list, "/b");
        assert_eq!(list, ["/a", "/b"]);
        toggle_pin(&mut list, "/a");
        assert_eq!(list, ["/b"]);
    }

    #[test]
    fn a_moved_folder_keeps_its_pin_and_so_do_those_inside_it() {
        let mut list = pins(&["/s/Trips", "/s/Trips/Goa", "/s/Trips 2"]);
        assert!(!move_pins(&mut list, "/s/Music", "/s/x"));
        assert!(move_pins(&mut list, "/s/Trips", "/s/Old/Trips"));
        assert_eq!(list, ["/s/Old/Trips", "/s/Old/Trips/Goa", "/s/Trips 2"]);
    }

    #[test]
    fn two_pins_of_one_name_say_where_each_is() {
        let labels = pin_labels(&pins(&["/s/DCIM/Camera", "/s/Backup/Camera", "/s/Music"]));
        let read: Vec<_> = labels.iter().map(|l| (l.name.as_str(), l.inside.as_deref())).collect();
        assert_eq!(read, [("Camera", Some("DCIM")), ("Camera", Some("Backup")), ("Music", None)]);
    }
}
