//! What the bar remembers, on this computer only (`bar.json`): which row was run for which typed
//! prefix, and overall; pins, hidden rows, the last runs. Never the text itself beyond the prefix a
//! row was picked for.

use calm_types::Millis;
use calm_types::bar::{MemoryChange, PaletteMemory, Pick, RecentPick};
use serde_json::Value;

use crate::here::Here;
use crate::textmatch::{clip, squeeze};

const DAY_MS: i64 = 24 * 60 * 60_000;
/// Picks fade by half every two weeks.
const HALF_LIFE_MS: f64 = (14 * DAY_MS) as f64;
/// Entries not picked for this long are dropped.
pub const MEMORY_KEEP_MS: i64 = 90 * DAY_MS;
/// Picked this many times for one prefix, a row comes first for it.
pub const PIN_PICKS: u32 = 3;
const MAX_RECENT: usize = 8;
const MAX_PREFIXES: usize = 400;
const PREFIX_MAX_LEN: usize = 32;
const MAX_PINS: usize = 20;
const MAX_HIDDEN: usize = 200;

/// The typed text as picks are kept: folded, spaces squeezed, cut short.
pub fn prefix_key(text: &str) -> String {
    clip(&squeeze(text), PREFIX_MAX_LEN).to_owned()
}

/// Rows made from the typed text ("q:") are never remembered.
pub fn remembered(id: &str) -> bool {
    !id.starts_with("q:")
}

/// The memory after `change`.
pub fn change_memory(memory: &PaletteMemory, change: &MemoryChange, here: &Here) -> PaletteMemory {
    let mut next = memory.clone();
    match change {
        MemoryChange::Clear => return PaletteMemory::default(),
        MemoryChange::Pin { id, on } => {
            if remembered(id) {
                next.pins.retain(|p| p != id);
                if *on {
                    next.pins.push(id.clone());
                    keep_last(&mut next.pins, MAX_PINS);
                }
            }
        }
        MemoryChange::Hide { id } => {
            if remembered(id) && !next.hidden.contains(id) {
                next.hidden.push(id.clone());
                keep_last(&mut next.hidden, MAX_HIDDEN);
                next.pins.retain(|p| p != id);
            }
        }
        MemoryChange::Pick { id, prefix, at } => {
            if !remembered(id) {
                return next;
            }
            let at = *at;
            let all = next.all.entry(id.clone()).or_insert(Pick { n: 0.0, at, hours: None });
            all.n += 1.0;
            all.at = at;
            all.hours.get_or_insert_with(|| vec![0.0; 24])[here.wall(at).hour() as usize] += 1.0;
            let prefix = prefix_key(prefix);
            if !prefix.is_empty() {
                let pick = next.picks.entry(prefix).or_default().entry(id.clone()).or_insert(Pick { n: 0.0, at, hours: None });
                pick.n += 1.0;
                pick.at = at;
            }
            next.recent.retain(|r| r.id != *id);
            next.recent.insert(0, RecentPick { id: id.clone(), at });
            next.recent.truncate(MAX_RECENT);
            return prune(next, at);
        }
    }
    next
}

fn keep_last(list: &mut Vec<String>, max: usize) {
    list.drain(..list.len().saturating_sub(max));
}

/// Drops what was last picked more than 90 days before `now`, and the oldest prefixes past the cap.
pub fn prune(mut memory: PaletteMemory, now: Millis) -> PaletteMemory {
    let cutoff = now - MEMORY_KEEP_MS;
    memory.all.retain(|_, pick| pick.at >= cutoff);
    memory.recent.retain(|r| r.at >= cutoff);
    memory.picks.retain(|_, ids| {
        ids.retain(|_, pick| pick.at >= cutoff);
        !ids.is_empty()
    });
    if memory.picks.len() > MAX_PREFIXES {
        let mut newest: Vec<(Millis, String)> =
            memory.picks.iter().map(|(prefix, ids)| (ids.values().map(|p| p.at).max().unwrap_or(0), prefix.clone())).collect();
        newest.sort_by_key(|(at, _)| std::cmp::Reverse(*at));
        for (_, prefix) in newest.drain(MAX_PREFIXES..) {
            memory.picks.remove(&prefix);
        }
    }
    memory
}

/// A memory read from disk, with only the shapes it may have.
pub fn clean_memory(raw: &Value) -> PaletteMemory {
    let ids = |list: &Value| -> Vec<String> {
        list.as_array().into_iter().flatten().filter_map(Value::as_str).filter(|id| remembered(id)).map(str::to_owned).collect()
    };
    let entries = |map: &Value| map.as_object().cloned().unwrap_or_default().into_iter();
    PaletteMemory {
        all: entries(&raw["all"])
            .filter(|(id, _)| remembered(id))
            .filter_map(|(id, p)| {
                let hours = p["hours"].as_array().filter(|h| h.len() == 24).and_then(|h| h.iter().map(Value::as_f64).collect());
                Some((id, Pick { hours, ..read_pick(&p)? }))
            })
            .collect(),
        picks: entries(&raw["picks"])
            .filter(|(_, list)| list.is_object())
            .map(|(prefix, list)| {
                (prefix, entries(&list).filter(|(id, _)| remembered(id)).filter_map(|(id, p)| Some((id, read_pick(&p)?))).collect())
            })
            .collect(),
        pins: ids(&raw["pins"]),
        hidden: ids(&raw["hidden"]),
        recent: raw["recent"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|r| {
                Some(RecentPick { id: r["id"].as_str().filter(|id| remembered(id))?.to_owned(), at: r["at"].as_f64()? as Millis })
            })
            .take(MAX_RECENT)
            .collect(),
    }
}

fn read_pick(raw: &Value) -> Option<Pick> {
    Some(Pick { n: raw["n"].as_f64()?, at: raw["at"].as_f64()? as Millis, hours: None })
}

fn decayed(pick: Option<&Pick>, now: Millis) -> f64 {
    pick.map_or(0.0, |p| p.n * 0.5f64.powf((now - p.at).max(0) as f64 / HALF_LIFE_MS))
}

/// 1 for a row never picked, more for one picked often and lately, overall and for this prefix.
pub fn recency(memory: &PaletteMemory, id: &str, prefix: &str, now: Millis) -> f64 {
    let overall = decayed(memory.all.get(id), now);
    let here = decayed(memory.picks.get(prefix).and_then(|ids| ids.get(id)), now);
    1.0 + 0.25 * (1.0 + overall).log2() + 0.6 * (1.0 + here).log2()
}

/// The row picked [`PIN_PICKS`] times or more for exactly this prefix, the most picked one if several.
pub fn pinned_for<'a>(memory: &'a PaletteMemory, prefix: &str, now: Millis) -> Option<&'a str> {
    let mut best: Option<(&str, f64)> = None;
    for (id, pick) in memory.picks.get(prefix)? {
        let score = decayed(Some(pick), now);
        if pick.n >= f64::from(PIN_PICKS) && score > best.map_or(0.0, |b| b.1) {
            best = Some((id, score));
        }
    }
    best.map(|b| b.0)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::{NOW, utc};

    fn pick(memory: &PaletteMemory, id: &str, prefix: &str, at: Millis) -> PaletteMemory {
        change_memory(memory, &MemoryChange::Pick { id: id.into(), prefix: prefix.into(), at }, &utc())
    }

    #[test]
    fn picks_keep_a_recent_list_newest_first_without_repeats() {
        let mut memory = PaletteMemory::default();
        for (id, at) in [("a", 1), ("b", 2), ("a", 3)] {
            memory = pick(&memory, id, "", at);
        }
        assert_eq!(memory.recent.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(), ["a", "b"]);
    }

    #[test]
    fn rows_made_from_the_text_are_not_remembered() {
        assert_eq!(pick(&PaletteMemory::default(), "q:calc", "2+2", 1), PaletteMemory::default());
    }

    #[test]
    fn pin_unpin_hide_and_clear() {
        let run = |memory: &PaletteMemory, change| change_memory(memory, &change, &utc());
        let mut memory = PaletteMemory::default();
        for (id, on) in [("a", true), ("b", true), ("a", false)] {
            memory = run(&memory, MemoryChange::Pin { id: id.into(), on });
        }
        assert_eq!(memory.pins, ["b"]);
        memory = run(&memory, MemoryChange::Hide { id: "b".into() });
        assert_eq!((memory.hidden.as_slice(), memory.pins.len()), (&["b".to_owned()][..], 0));
        assert_eq!(run(&memory, MemoryChange::Clear), PaletteMemory::default());
    }

    #[test]
    fn picks_fade_and_old_ones_are_dropped() {
        let fresh = pick(&PaletteMemory::default(), "a", "x", NOW);
        let old = pick(&PaletteMemory::default(), "a", "x", NOW - 60 * DAY_MS);
        assert!(recency(&fresh, "a", "x", NOW) > recency(&old, "a", "x", NOW));
        assert_eq!(recency(&PaletteMemory::default(), "a", "x", NOW), 1.0);
        let gone = pick(&PaletteMemory::default(), "a", "x", NOW - 200 * DAY_MS);
        assert_eq!(prune(gone, NOW), PaletteMemory::default());
    }

    #[test]
    fn memory_from_disk_is_checked() {
        assert_eq!(clean_memory(&Value::Null), PaletteMemory::default());
        let raw = serde_json::json!({
            "pins": ["a", 3], "hidden": "x", "recent": [{ "id": "a", "at": 1 }, { "id": 2 }],
            "all": { "a": { "n": 2, "at": 5, "hours": [1] }, "q:x": { "n": 1, "at": 5 }, "b": "junk" },
            "picks": { "ma": { "a": { "n": 1, "at": 5 } }, "x": 4 },
        });
        let memory = clean_memory(&raw);
        assert_eq!((memory.pins.len(), memory.hidden.len(), memory.recent.len()), (1, 0, 1));
        assert_eq!(memory.all.into_iter().collect::<Vec<_>>(), [("a".to_owned(), Pick { n: 2.0, at: 5, hours: None })]);
        assert_eq!(memory.picks.keys().collect::<Vec<_>>(), ["ma"]);
    }

    #[test]
    fn the_prefix_key_is_folded_and_short() {
        assert_eq!(prefix_key("  Café   Noir "), "cafe noir");
        assert_eq!(prefix_key(&"x".repeat(100)).len(), PREFIX_MAX_LEN);
    }
}
