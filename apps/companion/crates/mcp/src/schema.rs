//! The small part of JSON Schema the tools use, and a lenient check of a tool's arguments against it.

use serde::Deserialize;
use serde_json::Value;

use crate::text::{Fields, number, number_text, quoted, trim, units};

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ObjectSchema {
    #[serde(deserialize_with = "in_order")]
    pub properties: Vec<(String, Prop)>,
    #[serde(default)]
    required: Vec<String>,
    additional_properties: bool,
}

impl ObjectSchema {
    fn prop(&self, name: &str) -> Option<&Prop> {
        self.properties.iter().find(|(key, _)| key == name).map(|(_, prop)| prop)
    }

    pub fn takes(&self, name: &str) -> bool {
        self.prop(name).is_some()
    }
}

fn in_order<'de, D: serde::Deserializer<'de>>(from: D) -> Result<Vec<(String, Prop)>, D::Error> {
    Fields::deserialize(from)?
        .into_iter()
        .map(|(name, prop)| Ok((name, serde_json::from_value(prop).map_err(serde::de::Error::custom)?)))
        .collect()
}

#[derive(Clone, Copy, Debug, Deserialize, PartialEq)]
#[serde(rename_all = "lowercase")]
enum Kind {
    String,
    Integer,
    Number,
    Boolean,
    Array,
    Object,
}

/// One argument. An array checks each item against `items`; an object is a map of names to text (an app action's
/// params), where numbers and true or false are taken as text.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Prop {
    #[serde(rename = "type")]
    kind: Kind,
    #[serde(default)]
    description: String,
    #[serde(rename = "enum")]
    one_of: Option<Vec<String>>,
    minimum: Option<f64>,
    maximum: Option<f64>,
    min_length: Option<usize>,
    max_length: Option<usize>,
    min_items: Option<usize>,
    max_items: Option<usize>,
    items: Option<Box<Items>>,
    max_properties: Option<usize>,
    additional_properties: Option<Box<Prop>>,
}

#[derive(Debug, Deserialize)]
#[serde(untagged)]
enum Items {
    Object(ObjectSchema),
    Plain(Prop),
}

type Checked<T> = Result<T, String>;

/// A value sent as JSON text is read too.
fn read_text(raw: &Value) -> Value {
    raw.as_str().and_then(|text| serde_json::from_str(text).ok()).unwrap_or_else(|| raw.clone())
}

/// The arguments, checked and lightly mended: a number or a true/false sent as text becomes one, and null counts as left
/// out, as some clients send them so. The error says what to send instead.
pub(crate) fn check_args(schema: &ObjectSchema, raw: &Value) -> Checked<Fields> {
    let empty = Fields::new();
    let raw = match raw {
        Value::Null => &empty,
        Value::Object(raw) => raw,
        _ => return Err("Arguments must be an object.".into()),
    };
    let mut args = Fields::new();
    for (key, value) in raw {
        let Some(prop) = schema.prop(key) else {
            if schema.additional_properties {
                if !value.is_null() {
                    args.insert(key.clone(), value.clone());
                }
                continue;
            }
            let names: Vec<&str> = schema.properties.iter().map(|(name, _)| name.as_str()).collect();
            return Err(if names.is_empty() {
                format!("Unknown argument \"{key}\". This tool takes no arguments.")
            } else {
                format!("Unknown argument \"{key}\". This tool takes: {}.", names.join(", "))
            });
        };
        if value.is_null() {
            continue;
        }
        args.insert(key.clone(), prop.check(value).map_err(|problem| format!("\"{key}\" {problem}"))?);
    }
    for key in &schema.required {
        if !args.contains_key(key) {
            let about = schema.prop(key).map_or("", |prop| &prop.description);
            return Err(format!("\"{key}\" is required: {about}").trim_end().to_owned());
        }
    }
    Ok(args)
}

impl Prop {
    fn check(&self, value: &Value) -> Checked<Value> {
        match self.kind {
            Kind::Array => self.check_list(value),
            Kind::Object => self.check_map(value),
            _ => {
                let mended = self.mend(value).ok_or_else(|| format!("should be {}.", self.words()))?;
                self.problem(&mended).map_or(Ok(mended), |problem| Err(format!("{problem}.")))
            }
        }
    }

    fn check_list(&self, raw: &Value) -> Checked<Value> {
        let Value::Array(list) = read_text(raw) else { return Err("should be a list.".into()) };
        if let Some(min) = self.min_items.filter(|min| list.len() < *min) {
            return Err(format!("should hold at least {min}."));
        }
        if let Some(max) = self.max_items.filter(|max| list.len() > *max) {
            return Err(format!("should hold at most {max}."));
        }
        let Some(schema) = &self.items else { return Ok(list.into()) };
        list.iter()
            .enumerate()
            .map(|(k, item)| match &**schema {
                Items::Object(_) if item.is_null() => Err(format!("item {}: should be an object.", k + 1)),
                Items::Object(schema) => check_args(schema, item).map(Value::Object).map_err(|error| format!("item {}: {error}", k + 1)),
                Items::Plain(prop) => prop.check(item).map_err(|error| format!("item {} {error}", k + 1)),
            })
            .collect::<Checked<Vec<_>>>()
            .map(Value::Array)
    }

    fn check_map(&self, raw: &Value) -> Checked<Value> {
        let Value::Object(mut map) = read_text(raw) else {
            return Err("should be an object of names to values, such as {\"to\": \"Home\"}.".into());
        };
        map.retain(|_, value| !value.is_null());
        if let Some(max) = self.max_properties.filter(|max| map.len() > *max) {
            return Err(format!("should hold at most {max} values."));
        }
        let most = self.additional_properties.as_ref().and_then(|each| each.max_length);
        for (name, value) in &mut map {
            let text = match &*value {
                Value::String(text) => text.clone(),
                Value::Bool(on) => on.to_string(),
                Value::Number(n) => n.as_f64().map(number_text).unwrap_or_default(),
                _ => return Err(format!("\"{name}\" should be text.")),
            };
            if let Some(most) = most.filter(|most| units(&text) > *most) {
                return Err(format!("\"{name}\" should be at most {most} characters."));
            }
            *value = text.into();
        }
        Ok(map.into())
    }

    fn words(&self) -> String {
        if let Some(names) = &self.one_of {
            return format!("one of {}", names.iter().map(|name| quoted(name)).collect::<Vec<_>>().join(", "));
        }
        match self.kind {
            Kind::Integer => "a whole number",
            Kind::Number => "a number",
            Kind::Boolean => "true or false",
            _ => "text",
        }
        .into()
    }

    fn mend(&self, value: &Value) -> Option<Value> {
        match self.kind {
            Kind::Boolean => match value {
                Value::Bool(on) => Some((*on).into()),
                Value::String(text) => text.parse::<bool>().ok().map(Value::from),
                _ => None,
            },
            Kind::Integer | Kind::Number => {
                let n = match value {
                    Value::Number(n) => n.as_f64()?,
                    Value::String(text) => trim(text).parse().ok()?,
                    _ => return None,
                };
                (n.is_finite() && (self.kind == Kind::Number || n.fract() == 0.0)).then(|| number(n))
            }
            _ => match value {
                Value::String(_) => Some(value.clone()),
                Value::Number(n) if self.one_of.is_none() => Some(number_text(n.as_f64()?).into()),
                _ => None,
            },
        }
    }

    fn problem(&self, value: &Value) -> Option<String> {
        if let Some(names) = &self.one_of
            && !names.iter().any(|name| Some(name.as_str()) == value.as_str())
        {
            return Some(format!("should be {}", self.words()));
        }
        if let Some(n) = value.as_f64() {
            let low = self.minimum.filter(|min| n < *min).map(|min| format!("should be at least {}", number_text(min)));
            return low.or_else(|| self.maximum.filter(|max| n > *max).map(|max| format!("should be at most {}", number_text(max))));
        }
        let length = units(value.as_str()?);
        if let Some(min) = self.min_length.filter(|min| length < *min) {
            return Some(if min == 1 { "should not be empty".into() } else { format!("should be at least {min} characters") });
        }
        self.max_length.filter(|max| length > *max).map(|max| format!("should be at most {max} characters"))
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    fn schema() -> ObjectSchema {
        serde_json::from_value(json!({
            "type": "object",
            "properties": {
                "n": {"type": "integer", "minimum": 0, "maximum": 10, "description": "n"},
                "x": {"type": "number", "description": "x"},
                "on": {"type": "boolean", "description": "on"},
                "dir": {"type": "string", "enum": ["up", "down"], "description": "dir"},
                "text": {"type": "string", "minLength": 1, "maxLength": 5, "description": "Some text."},
                "points": {"type": "array", "minItems": 1, "maxItems": 2, "items": {"type": "array", "maxItems": 2, "items": {"type": "number"}}},
                "params": {"type": "object", "additionalProperties": {"type": "string", "maxLength": 4}, "maxProperties": 2},
            },
            "required": ["text"],
            "additionalProperties": false,
        }))
        .unwrap()
    }

    #[test]
    fn numbers_booleans_lists_and_maps_sent_as_text_are_mended() {
        let sent = json!({"text": "a", "n": "3", "x": "1.5", "on": "true", "dir": "up", "points": "[[1, \"2\"]]", "params": {"a": 1, "b": true, "c": null}});
        let kept = json!({"text": "a", "n": 3, "x": 1.5, "on": true, "dir": "up", "points": [[1, 2]], "params": {"a": "1", "b": "true"}});
        assert_eq!(Value::Object(check_args(&schema(), &sent).unwrap()), kept);
        assert_eq!(Value::Object(check_args(&schema(), &json!({"text": 5, "n": null})).unwrap()), json!({"text": "5"}));
    }

    #[test]
    fn errors_say_what_to_send() {
        for (sent, error) in [
            (json!(null), "\"text\" is required: Some text."),
            (json!({"text": "a", "n": 1.5}), "\"n\" should be a whole number."),
            (json!({"text": "a", "n": 11}), "\"n\" should be at most 10."),
            (json!({"text": "a", "dir": "sideways"}), "\"dir\" should be one of \"up\", \"down\"."),
            (json!({"text": ""}), "\"text\" should not be empty."),
            (json!({"text": "abcdef"}), "\"text\" should be at most 5 characters."),
            (json!({"text": "a", "what": 1}), "Unknown argument \"what\". This tool takes: n, x, on, dir, text, points, params."),
            (json!([1]), "Arguments must be an object."),
            (json!({"text": "a", "on": "yes"}), "\"on\" should be true or false."),
            (json!({"points": "x"}), "\"points\" should be a list."),
            (json!({"points": []}), "\"points\" should hold at least 1."),
            (json!({"points": [[1], [1, 2, 3]]}), "\"points\" item 2 should hold at most 2."),
            (json!({"points": [["a"]]}), "\"points\" item 1 item 1 should be a number."),
            (json!({"params": 3}), "\"params\" should be an object of names to values, such as {\"to\": \"Home\"}."),
            (json!({"params": {"a": []}}), "\"params\" \"a\" should be text."),
            (json!({"params": {"a": "12345"}}), "\"params\" \"a\" should be at most 4 characters."),
        ] {
            assert_eq!(check_args(&schema(), &sent).unwrap_err(), error);
        }
    }
}
