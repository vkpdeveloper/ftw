//! "5 km in mi", "72 f in c", "2.5 gb in mb".

use std::sync::LazyLock;

use regex::Regex;

use super::{CalcAnswer, amount};
use crate::here::{Here, plain_number};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Kind {
    Length,
    Weight,
    Volume,
    Data,
    Time,
    /// Converts on its own, by the label.
    Temperature,
    Area,
    Speed,
}

/// `size` is in the kind's base unit (m, g, l, byte, s, m², m/s). The first name is how the answer writes it.
struct Unit {
    kind: Kind,
    size: f64,
    names: &'static [&'static str],
}

const fn unit(kind: Kind, size: f64, names: &'static [&'static str]) -> Unit {
    Unit { kind, size, names }
}

const KIB: f64 = 1024.0;

#[rustfmt::skip]
const UNITS: &[Unit] = &[
    unit(Kind::Length, 0.001, &["mm", "millimeter", "millimeters", "millimetre", "millimetres"]),
    unit(Kind::Length, 0.01, &["cm", "centimeter", "centimeters", "centimetre", "centimetres"]),
    unit(Kind::Length, 1.0, &["m", "meter", "meters", "metre", "metres"]),
    unit(Kind::Length, 1000.0, &["km", "kilometer", "kilometers", "kilometre", "kilometres", "kms"]),
    unit(Kind::Length, 0.0254, &["in", "inch", "inches", "\""]),
    unit(Kind::Length, 0.3048, &["ft", "foot", "feet", "'"]),
    unit(Kind::Length, 0.9144, &["yd", "yard", "yards"]),
    unit(Kind::Length, 1609.344, &["mi", "mile", "miles"]),
    unit(Kind::Length, 1852.0, &["nmi", "nautical mile", "nautical miles"]),
    unit(Kind::Weight, 0.001, &["mg", "milligram", "milligrams"]),
    unit(Kind::Weight, 1.0, &["g", "gram", "grams", "gm", "gms"]),
    unit(Kind::Weight, 1000.0, &["kg", "kilogram", "kilograms", "kilo", "kilos", "kgs"]),
    unit(Kind::Weight, 1e6, &["t", "tonne", "tonnes", "ton", "tons"]),
    unit(Kind::Weight, 28.349523125, &["oz", "ounce", "ounces"]),
    unit(Kind::Weight, 453.59237, &["lb", "lbs", "pound", "pounds"]),
    unit(Kind::Weight, 6350.29318, &["st", "stone", "stones"]),
    unit(Kind::Volume, 0.001, &["ml", "milliliter", "milliliters", "millilitre", "millilitres"]),
    unit(Kind::Volume, 1.0, &["l", "liter", "liters", "litre", "litres", "ltr"]),
    unit(Kind::Volume, 0.00492892159375, &["tsp", "teaspoon", "teaspoons"]),
    unit(Kind::Volume, 0.01478676478125, &["tbsp", "tablespoon", "tablespoons"]),
    unit(Kind::Volume, 0.0295735295625, &["fl oz", "floz", "fluid ounce", "fluid ounces"]),
    unit(Kind::Volume, 0.2365882365, &["cup", "cups"]),
    unit(Kind::Volume, 0.473176473, &["pt", "pint", "pints"]),
    unit(Kind::Volume, 0.946352946, &["qt", "quart", "quarts"]),
    unit(Kind::Volume, 3.785411784, &["gal", "gallon", "gallons"]),
    unit(Kind::Data, 0.125, &["bit", "bits"]),
    unit(Kind::Data, 1.0, &["B", "byte", "bytes"]),
    unit(Kind::Data, 1e3, &["KB", "kilobyte", "kilobytes"]),
    unit(Kind::Data, 1e6, &["MB", "megabyte", "megabytes"]),
    unit(Kind::Data, 1e9, &["GB", "gigabyte", "gigabytes", "gig", "gigs"]),
    unit(Kind::Data, 1e12, &["TB", "terabyte", "terabytes"]),
    unit(Kind::Data, 1e15, &["PB", "petabyte", "petabytes"]),
    unit(Kind::Data, KIB, &["KiB", "kibibyte", "kibibytes"]),
    unit(Kind::Data, KIB * KIB, &["MiB", "mebibyte", "mebibytes"]),
    unit(Kind::Data, KIB * KIB * KIB, &["GiB", "gibibyte", "gibibytes"]),
    unit(Kind::Data, KIB * KIB * KIB * KIB, &["TiB", "tebibyte", "tebibytes"]),
    unit(Kind::Time, 0.001, &["ms", "millisecond", "milliseconds"]),
    unit(Kind::Time, 1.0, &["s", "sec", "secs", "second", "seconds"]),
    unit(Kind::Time, 60.0, &["min", "mins", "minute", "minutes"]),
    unit(Kind::Time, 3600.0, &["h", "hr", "hrs", "hour", "hours"]),
    unit(Kind::Time, 86_400.0, &["days", "day", "d"]),
    unit(Kind::Time, 604_800.0, &["weeks", "week", "wk", "wks"]),
    unit(Kind::Time, 31_557_600.0, &["years", "year", "yr", "yrs"]),
    unit(Kind::Temperature, 1.0, &["°C", "c", "celsius", "centigrade"]),
    unit(Kind::Temperature, 1.0, &["°F", "f", "fahrenheit"]),
    unit(Kind::Temperature, 1.0, &["K", "kelvin", "kelvins"]),
    unit(Kind::Area, 1.0, &["m²", "sq m", "sqm", "m2", "square meter", "square meters", "square metre", "square metres"]),
    unit(Kind::Area, 0.09290304, &["sq ft", "sqft", "ft2", "square foot", "square feet"]),
    unit(Kind::Area, 1e6, &["km²", "sq km", "km2", "square kilometer", "square kilometers"]),
    unit(Kind::Area, 4046.8564224, &["acres", "acre", "ac"]),
    unit(Kind::Area, 10_000.0, &["ha", "hectare", "hectares"]),
    unit(Kind::Speed, 1.0, &["m/s", "mps"]),
    unit(Kind::Speed, 1.0 / 3.6, &["km/h", "kmh", "kph", "kmph"]),
    unit(Kind::Speed, 0.44704, &["mph"]),
    unit(Kind::Speed, 0.514444, &["knots", "knot", "kn"]),
];

/// Units are typed in any case, "°c", "deg c" and "degrees celsius" included.
fn unit_of(name: &str) -> Option<&'static Unit> {
    let name = name.trim().to_lowercase();
    let bare = ["degrees", "degree", "deg", "°"].iter().find_map(|sign| name.strip_prefix(sign)).map(str::trim_start);
    let known = |name: &str| UNITS.iter().find(|u| u.names.iter().any(|n| n.to_lowercase() == name));
    match bare {
        Some(bare) => known(bare).filter(|u| u.kind == Kind::Temperature),
        None => known(&name),
    }
}

impl Unit {
    fn label(&self) -> &'static str {
        self.names[0]
    }

    fn to_kelvin(&self, value: f64) -> f64 {
        match self.label() {
            "°C" => value + 273.15,
            "°F" => (value - 32.0) * 5.0 / 9.0 + 273.15,
            _ => value,
        }
    }

    fn kelvin_as(&self, value: f64) -> f64 {
        match self.label() {
            "°C" => value - 273.15,
            "°F" => (value - 273.15) * 9.0 / 5.0 + 32.0,
            _ => value,
        }
    }
}

/// "<amount> <unit> in|to|as <unit>", the amount itself possibly a sum.
pub(super) fn convert(text: &str, here: &Here) -> Option<CalcAnswer> {
    static CONVERSION: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r#"(?i)^(.+?)\s*([a-z°'"²/][a-z0-9°²/ ]*?)\s+(?:in|to|as|into|=)\s+([a-z°'"²/][a-z0-9°²/ ]*)$"#)
            .expect("a pattern written here")
    });
    let parts = CONVERSION.captures(text.trim())?;
    let (from, to) = (unit_of(&parts[2])?, unit_of(&parts[3])?);
    let typed = amount(&parts[1])?;
    if from.kind != to.kind {
        return None;
    }
    let value = if from.kind == Kind::Temperature { to.kelvin_as(from.to_kelvin(typed)) } else { typed * from.size / to.size };
    Some(CalcAnswer {
        // Six digits read well (22.2222 °C); Enter copies all ten.
        title: format!("{} {}", here.locale.number(value, 6), to.label()),
        copy: plain_number(value),
        detail: format!("{} {} in {}", here.locale.number(typed, 10), from.label(), to.label()),
        missing: false,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::utc;

    #[test]
    fn converts_within_a_kind() {
        for (text, title, copy) in [
            ("5 km in mi", "3.10686 mi", "3.106855961"),
            ("10 kg in lb", "22.0462 lb", "22.04622622"),
            ("3 cups in ml", "709.765 ml", "709.7647095"),
            ("90 min in h", "1.5 h", "1.5"),
            ("72 f in c", "22.2222 °C", "22.22222222"),
            ("100 c to f", "212 °F", "212"),
            ("100 degrees celsius in °f", "212 °F", "212"),
            ("0 k in c", "-273.15 °C", "-273.15"),
            ("2.5 gb in mb", "2,500 MB", "2500"),
            ("1 gib in mib", "1,024 MiB", "1024"),
            ("2*6 inches in ft", "1 ft", "1"),
        ] {
            let answer = convert(text, &utc()).unwrap_or_else(|| panic!("{text}"));
            assert_eq!((answer.title.as_str(), answer.copy.as_str()), (title, copy), "{text}");
        }
        assert_eq!(convert("5 km in mi", &utc()).unwrap().detail, "5 km in mi");
    }

    #[test]
    fn units_of_different_kinds_do_not_convert() {
        for text in ["5 km in kg", "5 bananas in mi", "5 deg km in mi"] {
            assert_eq!(convert(text, &utc()), None, "{text}");
        }
    }
}
