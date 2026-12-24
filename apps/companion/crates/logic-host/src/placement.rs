//! Where windows open, and what window.json remembers of where they were left.

use calm_types::bridge::{BannerCorner, OsName};
use serde::de::{MapAccess, Visitor};
use serde::ser::SerializeMap;
use serde::{Deserialize, Deserializer, Serialize, Serializer};
use serde_json::Value;
use std::collections::BTreeMap;

/// In points, as the system places windows.
#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
pub struct Rect {
    #[serde(serialize_with = "whole")]
    pub x: f64,
    #[serde(serialize_with = "whole")]
    pub y: f64,
    #[serde(serialize_with = "whole")]
    pub width: f64,
    #[serde(serialize_with = "whole")]
    pub height: f64,
}

/// Whole numbers, as the Electron app saves them.
fn whole<S: Serializer>(value: &f64, serializer: S) -> Result<S::Ok, S::Error> {
    serializer.serialize_i64(value.round() as i64)
}

impl Rect {
    pub const fn new(x: f64, y: f64, width: f64, height: f64) -> Self {
        Self { x, y, width, height }
    }

    fn has(&self, x: f64, y: f64) -> bool {
        x >= self.x && x < self.x + self.width && y >= self.y && y < self.y + self.height
    }
}

/// A saved place is used again only when the middle of the window's top edge (where it is grabbed to
/// move) is on a screen that is still connected. Otherwise the window opens centered.
pub fn restorable(saved: Option<Rect>, screens: &[Rect]) -> Option<Rect> {
    let grabbed = |r: &Rect| screens.iter().any(|screen| screen.has(r.x + r.width / 2.0, r.y + 10.0));
    saved.filter(|r| r.width > 0.0 && r.height > 0.0 && grabbed(r))
}

/// The displays connected now, as one key: a laptop alone and the same laptop with its external
/// screen are two keys, so a window can sit where it was last left in each. By bounds, which stay the
/// same across restarts.
pub fn screens_key(screens: &[Rect]) -> String {
    let mut keys: Vec<String> =
        screens.iter().map(|s| format!("{},{},{}x{}", s.x.round(), s.y.round(), s.width.round(), s.height.round())).collect();
    keys.sort();
    keys.join("|")
}

/// How many sets of displays a window remembers a place for; the oldest goes first.
pub const PLACES_KEPT: usize = 8;

/// A window's places by [`screens_key`], oldest first. Keeps the file's order, which says which is oldest.
#[derive(Clone, Debug, Default, PartialEq)]
struct PlacesByScreens(Vec<(String, Rect)>);

impl PlacesByScreens {
    fn get(&self, key: &str) -> Option<Rect> {
        self.0.iter().find(|(at, _)| at == key).map(|(_, place)| *place)
    }

    fn set(&mut self, key: String, place: Rect) {
        self.0.retain(|(at, _)| *at != key);
        self.0.push((key, place));
        self.0.drain(..self.0.len().saturating_sub(PLACES_KEPT));
    }
}

impl Serialize for PlacesByScreens {
    fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        let mut map = serializer.serialize_map(Some(self.0.len()))?;
        for (key, place) in &self.0 {
            map.serialize_entry(key, place)?;
        }
        map.end()
    }
}

impl<'de> Deserialize<'de> for PlacesByScreens {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        struct Places;
        impl<'de> Visitor<'de> for Places {
            type Value = PlacesByScreens;

            fn expecting(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
                f.write_str("places by screens")
            }

            fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Self::Value, A::Error> {
                let mut places = Vec::new();
                while let Some((key, value)) = map.next_entry::<String, Value>()? {
                    places.extend(serde_json::from_value(value).ok().map(|place| (key, place)));
                }
                Ok(PlacesByScreens(places))
            }
        }
        deserializer.deserialize_map(Places)
    }
}

/// A corner of the screen a small window sits in.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "kebab-case")]
pub enum Corner {
    TopLeft,
    TopRight,
    BottomLeft,
    BottomRight,
}

impl Corner {
    /// Top right, or bottom right on Windows, where the system shows its own notifications.
    pub fn default_on(os: OsName) -> Self {
        if os == OsName::Win32 { Self::BottomRight } else { Self::TopRight }
    }

    /// The corner of `area` nearest the middle of `rect`: where a window was dragged to.
    pub fn nearest(rect: Rect, area: Rect) -> Self {
        let top = rect.y + rect.height / 2.0 < area.y + area.height / 2.0;
        let left = rect.x + rect.width / 2.0 < area.x + area.width / 2.0;
        match (top, left) {
            (true, true) => Self::TopLeft,
            (true, false) => Self::TopRight,
            (false, true) => Self::BottomLeft,
            (false, false) => Self::BottomRight,
        }
    }

    /// Where a window of this size goes in this corner of `area`, `margin` in from its edges.
    pub fn place(self, area: Rect, (width, height): (f64, f64), margin: f64) -> Rect {
        let x = match self {
            Self::TopLeft | Self::BottomLeft => area.x + margin,
            Self::TopRight | Self::BottomRight => area.x + area.width - width - margin,
        };
        let y = match self {
            Self::TopLeft | Self::TopRight => area.y + margin,
            Self::BottomLeft | Self::BottomRight => area.y + area.height - height - margin,
        };
        Rect { x, y, width, height }
    }
}

/// The windows that open where they were left.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Placed {
    Main,
    Mirror,
    Camera,
}

/// Save a window's place this long after it stops moving or resizing. Not while it is minimized or
/// full screen: then its place is not one to come back to.
pub const PLACE_SETTLE_MS: u64 = 500;

/// window.json.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct WindowPlaces {
    #[serde(deserialize_with = "or_none", skip_serializing_if = "Option::is_none")]
    main: Option<Rect>,
    #[serde(deserialize_with = "or_none", skip_serializing_if = "Option::is_none")]
    mirror: Option<Rect>,
    #[serde(deserialize_with = "or_none", skip_serializing_if = "Option::is_none")]
    camera: Option<Rect>,
    /// The phone screen's places, one for each set of displays it was used with.
    mirror_by_screens: PlacesByScreens,
    #[serde(deserialize_with = "or_none", skip_serializing_if = "Option::is_none")]
    call_corner: Option<Corner>,
    #[serde(flatten)]
    others: BTreeMap<String, Value>,
}

/// A field that can't be read counts as missing, so it does not lose the others.
fn or_none<'de, D: Deserializer<'de>, T: serde::de::DeserializeOwned>(deserializer: D) -> Result<Option<T>, D::Error> {
    Ok(serde_json::from_value(Value::deserialize(deserializer)?).ok())
}

impl WindowPlaces {
    /// Reads the file; a missing or broken one remembers nothing.
    pub fn read(text: Option<&str>) -> Self {
        text.and_then(|text| serde_json::from_str(text).ok()).unwrap_or_default()
    }

    pub fn write(&self) -> String {
        serde_json::to_string_pretty(self).expect("places are plain data")
    }

    fn last(&mut self, window: Placed) -> &mut Option<Rect> {
        match window {
            Placed::Main => &mut self.main,
            Placed::Mirror => &mut self.mirror,
            Placed::Camera => &mut self.camera,
        }
    }

    /// Where `window` was last left, if that screen is still connected. The phone screen goes where it
    /// was last left with these same displays, else where it was last left at all. `screens` are the
    /// displays' whole bounds, `areas` their work areas.
    pub fn place(&self, window: Placed, screens: &[Rect], areas: &[Rect]) -> Option<Rect> {
        let last = match window {
            Placed::Main => self.main,
            Placed::Camera => self.camera,
            Placed::Mirror => {
                let here = restorable(self.mirror_by_screens.get(&screens_key(screens)), areas);
                return here.or_else(|| restorable(self.mirror, areas));
            }
        };
        restorable(last, areas)
    }

    pub fn left(&mut self, window: Placed, place: Rect, screens: &[Rect]) {
        *self.last(window) = Some(place);
        if window == Placed::Mirror {
            self.mirror_by_screens.set(screens_key(screens), place);
        }
    }

    /// The corner the call card was last dragged to.
    pub fn call_corner(&self, os: OsName) -> Corner {
        self.call_corner.unwrap_or(Corner::default_on(os))
    }

    /// The call card was dragged to `corner`. False when it was already there, so nothing needs saving.
    pub fn call_dragged(&mut self, corner: Corner) -> bool {
        self.call_corner.replace(corner) != Some(corner)
    }
}

/// How far the call card stays from the screen's edges. Paper's window has room around the card for
/// its shadow; with Liquid glass the window is the card itself.
pub const fn call_margin(liquid: bool) -> f64 {
    if liquid { 24.0 } else { 0.0 }
}

/// The bar: centered, a fifth of the way down the display with the pointer.
pub fn bar_place(area: Rect, (width, height): (f64, f64)) -> Rect {
    Rect::new((area.x + (area.width - width) / 2.0).round(), (area.y + area.height * 0.2).round(), width, height)
}

/// The banners' window, with room around the cards for their shadow.
pub const BANNER_WIDTH: f64 = 400.0;

/// The top or bottom right corner of a display. Never taller than the screen; the stack caps its
/// cards to fit.
pub fn banners_place(area: Rect, height: f64, corner: BannerCorner) -> Rect {
    let corner = if corner == BannerCorner::Bottom { Corner::BottomRight } else { Corner::TopRight };
    corner.place(area, (BANNER_WIDTH, height.round().min(area.height).max(1.0)), 0.0)
}

#[cfg(test)]
mod tests {
    use super::*;

    const LAPTOP: Rect = Rect::new(0.0, 0.0, 1512.0, 982.0);
    const EXTERNAL: Rect = Rect::new(1512.0, -200.0, 2560.0, 1440.0);

    #[test]
    fn a_window_opens_where_it_was_only_while_that_screen_is_connected() {
        let mut places = WindowPlaces::default();
        let place = Rect::new(2000.0, 100.0, 1080.0, 740.0);
        places.left(Placed::Main, place, &[LAPTOP, EXTERNAL]);
        assert_eq!(places.place(Placed::Main, &[LAPTOP, EXTERNAL], &[LAPTOP, EXTERNAL]), Some(place));
        assert_eq!(places.place(Placed::Main, &[LAPTOP], &[LAPTOP]), None);
        assert_eq!(places.place(Placed::Camera, &[LAPTOP], &[LAPTOP]), None);
    }

    #[test]
    fn the_phone_screen_comes_back_where_it_was_left_with_the_same_displays() {
        assert_eq!(screens_key(&[LAPTOP, EXTERNAL]), screens_key(&[EXTERNAL, LAPTOP]));
        let alone = Rect::new(1100.0, 80.0, 380.0, 760.0);
        let docked = Rect::new(3500.0, 100.0, 420.0, 840.0);
        let mut places = WindowPlaces::default();
        places.left(Placed::Mirror, alone, &[LAPTOP]);
        places.left(Placed::Mirror, docked, &[LAPTOP, EXTERNAL]);
        let place = |screens: &[Rect]| places.place(Placed::Mirror, screens, screens);
        assert_eq!(place(&[LAPTOP]), Some(alone));
        assert_eq!(place(&[LAPTOP, EXTERNAL]), Some(docked));
        // Displays never seen before use the last place, while it is on a connected screen.
        assert_eq!(place(&[EXTERNAL]), Some(docked));
        assert_eq!(place(&[Rect::new(0.0, 0.0, 800.0, 600.0)]), None);
    }

    #[test]
    fn only_the_latest_sets_of_displays_are_kept_and_the_file_keeps_their_order() {
        let place = Rect::new(1.0, 2.0, 3.0, 4.0);
        let mut places = PlacesByScreens::default();
        // Named so that their order by age is not their order by name.
        let name = |i: usize| format!("k{}", 99 - i);
        for i in 0..PLACES_KEPT + 3 {
            places.set(name(i), place);
        }
        places.set(name(3), Rect { x: 9.0, ..place });
        assert_eq!(places.0.len(), PLACES_KEPT);
        assert_eq!((places.get(&name(2)), places.get(&name(3)).map(|r| r.x)), (None, Some(9.0)));
        let text = serde_json::to_string(&places).unwrap();
        assert_eq!(serde_json::from_str::<PlacesByScreens>(&text).unwrap(), places);
        assert_eq!(places.0.last().unwrap().0, name(3));
    }

    #[test]
    fn a_file_with_odd_parts_keeps_the_rest() {
        let text = r#"{"main": {"x": 10, "y": 20.4, "width": 800, "height": 600}, "mirror": "junk", "camera": {"x": 1},
            "mirrorByScreens": {"a": "junk", "b": {"x": 1, "y": 2, "width": 3, "height": 4}}, "callCorner": "middle", "later": 1}"#;
        let places = WindowPlaces::read(Some(text));
        assert_eq!((places.main.map(|r| r.x), places.mirror, places.camera), (Some(10.0), None, None));
        assert_eq!(places.mirror_by_screens.0.len(), 1);
        assert_eq!(places.call_corner(OsName::Win32), Corner::BottomRight);
        let saved: Value = serde_json::from_str(&places.write()).unwrap();
        assert_eq!((&saved["later"], &saved["main"]["y"]), (&1.into(), &20.into()));
        assert_eq!(WindowPlaces::read(Some("not json")), WindowPlaces::default());
    }

    #[test]
    fn small_windows_sit_in_a_corner_and_the_call_card_where_it_was_dragged() {
        let size = (380.0, 128.0);
        assert_eq!(Corner::TopRight.place(LAPTOP, size, 16.0), Rect::new(1116.0, 16.0, 380.0, 128.0));
        assert_eq!(Corner::BottomRight.place(LAPTOP, size, 16.0), Rect::new(1116.0, 838.0, 380.0, 128.0));
        for corner in [Corner::TopLeft, Corner::TopRight, Corner::BottomLeft, Corner::BottomRight] {
            assert_eq!(Corner::nearest(corner.place(EXTERNAL, size, 16.0), EXTERNAL), corner);
        }
        let mut places = WindowPlaces::default();
        assert!(places.call_dragged(Corner::BottomLeft) && !places.call_dragged(Corner::BottomLeft));
        let read = WindowPlaces::read(Some(&places.write()));
        assert_eq!(read.call_corner(OsName::Darwin), Corner::BottomLeft);
        // Banners never grow past the screen.
        assert_eq!(banners_place(LAPTOP, 5000.0, BannerCorner::Bottom), Rect::new(1112.0, 0.0, 400.0, 982.0));
    }
}
