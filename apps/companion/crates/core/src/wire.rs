//! What a decrypted transport message holds: JSON messages and stream chunks.

use serde::Serialize;
use serde::de::DeserializeOwned;
use serde_json::{Map, Value};

use crate::lean::{InflateError, deflate_body, inflate_body};
use crate::session::MAX_PLAINTEXT;

pub(crate) const KIND_JSON: u8 = 0x01;
pub(crate) const KIND_STREAM: u8 = 0x02;
/// A JSON message too long for one transport message: more parts follow.
pub(crate) const KIND_JSON_PART: u8 = 0x03;
/// The end of a JSON message whose body, joined with its parts, is raw-DEFLATE compressed. Only
/// to a side whose hello lists `zjson`.
pub(crate) const KIND_JSON_Z: u8 = 0x04;
pub const MAX_JSON: usize = 16 * 1024 * 1024;

/// One JSON message: its type, and every other field as it came.
#[derive(Clone, Debug, PartialEq)]
pub struct Wire {
    pub t: String,
    pub fields: Map<String, Value>,
}

impl Wire {
    /// `params` as the fields of a message: a struct, a `json!({..})`, or `()` for none.
    pub fn new(t: impl Into<String>, params: impl Serialize) -> Self {
        let fields = match serde_json::to_value(params) {
            Ok(Value::Object(fields)) => fields,
            Ok(Value::Null) => Map::new(),
            other => {
                debug_assert!(false, "message fields must be an object: {other:?}");
                Map::new()
            }
        };
        Self { t: t.into(), fields }
    }

    /// The message in `body`, or `None` when it is not an object with a `t`.
    pub fn from_json(body: &[u8]) -> Option<Self> {
        let mut fields: Map<String, Value> = serde_json::from_slice(body).ok()?;
        match fields.remove("t")? {
            Value::String(t) => Some(Self { t, fields }),
            _ => None,
        }
    }

    pub fn to_json(&self) -> Vec<u8> {
        #[derive(Serialize)]
        struct Tagged<'a> {
            t: &'a str,
            #[serde(flatten)]
            fields: &'a Map<String, Value>,
        }
        serde_json::to_vec(&Tagged { t: &self.t, fields: &self.fields }).expect("JSON values always serialize")
    }

    /// Set on a request, which wants an answer; an event has none.
    pub fn id(&self) -> Option<i64> {
        self.int("id")
    }

    /// The stream this message announces.
    pub fn stream(&self) -> Option<u32> {
        self.int("stream").and_then(|id| id.try_into().ok())
    }

    pub fn str(&self, field: &str) -> Option<&str> {
        self.fields.get(field)?.as_str()
    }

    pub fn int(&self, field: &str) -> Option<i64> {
        let value = self.fields.get(field)?;
        // JavaScript and Kotlin may both write a whole number as 5.0.
        value.as_i64().or_else(|| value.as_f64().filter(|n| n.fract() == 0.0).map(|n| n as i64))
    }

    pub fn bool(&self, field: &str) -> Option<bool> {
        self.fields.get(field)?.as_bool()
    }

    /// One field as a type, or `None` when it is missing or something else.
    pub fn get<T: DeserializeOwned>(&self, field: &str) -> Option<T> {
        T::deserialize(self.fields.get(field)?).ok()
    }

    /// The whole message as a type; fields it does not know are left out.
    pub fn parse<T: DeserializeOwned>(&self) -> serde_json::Result<T> {
        T::deserialize(&self.fields)
    }
}

/// A JSON message ready to be split over transport messages.
pub(crate) struct Encoded {
    kind: u8,
    body: Vec<u8>,
}

impl Encoded {
    /// With `deflate`, a body that gets smaller goes compressed.
    pub fn new(message: &Wire, deflate: bool) -> Self {
        let body = message.to_json();
        match deflate.then(|| deflate_body(&body)).flatten() {
            Some(body) => Self { kind: KIND_JSON_Z, body },
            None => Self { kind: KIND_JSON, body },
        }
    }

    /// The kind and the body of each transport message.
    pub fn parts(&self) -> impl Iterator<Item = (u8, &[u8])> {
        let chunks = self.body.chunks(MAX_PLAINTEXT - 1);
        let last = chunks.len() - 1;
        chunks.enumerate().map(move |(i, part)| (if i == last { self.kind } else { KIND_JSON_PART }, part))
    }
}

/// The JSON in a message's joined body, inflated when its last part was [`KIND_JSON_Z`].
pub(crate) fn decode_body(kind: u8, body: Vec<u8>) -> Result<Vec<u8>, InflateError> {
    if kind == KIND_JSON_Z { inflate_body(&body, MAX_JSON) } else { Ok(body) }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::noise::sha256;
    use serde_json::json;

    /// The same 2147-byte calllog.list reply, compressed by Node's zlib and by java.util.zip.Deflater
    /// as the phone does. app/src/test/java/com/vkpdeveloper/ftw/link/LinkLeanTest.kt holds the same two.
    pub(crate) const NODE_FRAME: &str = concat!(
        "049d954b6ac3301040af62665b2ff499d1c7dbae4a6917dd962e94540d26b15d9c6411428e51e8157a8edea42729f9404c8b",
        "3391b493300ff11e636d610515747328a18f50e912a661b15842f5bc8576dd4c620f15dc78597887240aa9841050421b9a08",
        "153cc4d887e26e137b2861b579df9f35f572195ff7fb7aff8db486c8a138ac5d3946d5f64cbd0f93ba2f9e427786d6edb46b",
        "ea76f6072b90c15a3c636fc3dbf757f1f3f9513c867a70e16ebd9a75ffd8d6b8cb6c2965ba08ab1543459721c278c3601de5",
        "8a3047f4385b29952ec228269d229f21821c534d79932b828869a7b54e17419249a7adc81081470fe3581436570422d30e11",
        "d345a060d2a1931922b465aa9174b922b466da1151ba087d2c7781ea55860865986a46f95c114a31ed8c31e922a467d259a1",
        "33444862aa5914b9220eefe345b61d8cddb522c4e9fd1ca53a3918b8ab4588d34f621c4b83894b13214e26762fbb5f",
    );
    const JAVA_FRAME: &str = concat!(
        "049dd1cf4ac34010c7f157097b358799ddd97fbd7a12d18357f1b0adb1049b4492f4504a1f43f0157c0edfc427712b4245d1",
        "6127b7a6c38ff0f9eed5ac166a7854b51a1bb530b55aa5cd66528bdbbdeab7ddb219f3df6711ab18c842851a00f26d9fba7c",
        "adae9a664cd5c52e5fd56ade3d1ddf75ed3435f7c7dfedf106bdb336107c3e87faaf55e34fab9769d98ed54d1a4ea36dbf1a",
        "bab65fff980562663d9d66cfd3c3db6bf5fef25c5da7f6db070fdb793dfcdaf62efcbf8d88e510de6866958200c245c7cc06",
        "2b85708e69979f7208a79974da4601840d4c351d9d14c25aa69d31a61cc22293ce7810405060aa1178290411d32e1f944310",
        "30e928a000c278a69ac5208530866997f396431860d2d9a80510da31d59c8e5208ad9976ceb972088c4c3a0f46008196a9e6",
        "09a410a89976defb7208084cba8024800062aa058b5208f89238dc1d3e00",
    );

    pub(crate) fn unhex(text: &str) -> Vec<u8> {
        (0..text.len()).step_by(2).map(|i| u8::from_str_radix(&text[i..i + 2], 16).unwrap()).collect()
    }

    /// Text that only compresses to about half.
    fn random_hex(lines: u32) -> String {
        (0..lines).map(|i| crate::hex::encode(&sha256(&[&i.to_le_bytes()]))).collect()
    }

    fn round_trip(message: &Wire, deflate: bool) -> Vec<(u8, usize)> {
        let encoded = Encoded::new(message, deflate);
        let parts: Vec<_> = encoded.parts().collect();
        let body = parts.iter().flat_map(|(_, part)| part.iter().copied()).collect();
        let json = decode_body(parts.last().unwrap().0, body).unwrap();
        assert_eq!(Wire::from_json(&json).as_ref(), Some(message));
        parts.iter().map(|(kind, part)| (*kind, part.len())).collect()
    }

    #[test]
    fn long_messages_split_into_parts_that_fit() {
        assert_eq!(round_trip(&Wire::new("ping", ()), true), [(KIND_JSON, 12)]);
        let long = Wire::new("notif.posted", json!({ "text": "x".repeat(200_000) }));
        let parts = round_trip(&long, false);
        assert_eq!(parts.iter().map(|p| p.0).collect::<Vec<_>>(), [KIND_JSON_PART, KIND_JSON_PART, KIND_JSON_PART, KIND_JSON]);
        assert!(parts.iter().all(|(_, size)| *size < MAX_PLAINTEXT));

        let dense = Wire::new("notif.posted", json!({ "text": random_hex(12_000) }));
        let packed = round_trip(&dense, true);
        assert!(packed.len() > 1 && packed.len() < round_trip(&dense, false).len());
        assert_eq!(packed.last().unwrap().0, KIND_JSON_Z);
    }

    #[test]
    fn inflates_what_node_and_the_phone_compressed() {
        for frame in [NODE_FRAME, JAVA_FRAME] {
            let plain = unhex(frame);
            let json = decode_body(plain[0], plain[1..].to_vec()).unwrap();
            assert_eq!(crate::hex::encode(&sha256(&[&json])), "359624ea63bb12514bb82cbaf9d26c29265c0ee16035eb79e5ce99342f420e60");
            assert_eq!(Wire::from_json(&json).unwrap().fields["calls"][2]["name"], "Caf\u{e9} \u{2615} Nair");
        }
    }

    #[test]
    fn fields_read_as_types_and_junk_is_no_message() {
        let message = Wire::from_json(br#"{"t":"file.offer","id":3.0,"stream":4,"name":"a.jpg","clip":true}"#).unwrap();
        assert_eq!(
            (message.id(), message.stream(), message.str("name"), message.bool("clip")),
            (Some(3), Some(4), Some("a.jpg"), Some(true))
        );
        assert_eq!(message.get::<u32>("name"), None);
        for junk in [&b"[]"[..], b"{}", b"{\"t\":1}", b"nope", b"null"] {
            assert_eq!(Wire::from_json(junk), None);
        }
    }
}
