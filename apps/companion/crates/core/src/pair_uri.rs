//! QR pairing (docs/companion-protocol.md, "QR pairing"): the link the computer shows as a QR
//! code, and the proof the phone that scanned it sends back in handshake message 2.

use std::fmt::Write;

use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD as BASE64URL;

use crate::hex;
use crate::noise::{Key, hmac};

const PREFIX: &str = "calmos://pair?";

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PairUri {
    /// The computer's static X25519 public key.
    pub key: Key,
    /// The one-time secret, 16 bytes when this computer makes it.
    pub secret: Vec<u8>,
    pub name: String,
    pub platform: String,
}

impl PairUri {
    /// `calmos://pair?v=1&k=..&s=..&n=..&p=..`, key and secret base64url without padding.
    pub fn build(&self) -> String {
        let (key, secret) = (BASE64URL.encode(self.key), BASE64URL.encode(&self.secret));
        let (name, platform) = (encode_component(&self.name), encode_component(&self.platform));
        format!("{PREFIX}v=1&k={key}&s={secret}&n={name}&p={platform}")
    }

    /// The fields of a pairing link, or `None` when `text` is not one.
    pub fn parse(text: &str) -> Option<Self> {
        let query = text.strip_prefix(PREFIX)?;
        let field = |name: &str| {
            query.split('&').filter_map(|pair| pair.split_once('=')).find(|(key, _)| *key == name).map(|(_, value)| decode_component(value))
        };
        if field("v")? != "1" {
            return None;
        }
        let key = BASE64URL.decode(field("k")?).ok()?.try_into().ok()?;
        let secret = BASE64URL.decode(field("s")?).ok().filter(|secret| secret.len() >= 16)?;
        Some(Self { key, secret, name: field("n").unwrap_or_default(), platform: field("p").unwrap_or_default() })
    }
}

/// hex(HMAC-SHA256(secret, "calmos-qr-phone" || phone key)).
pub fn qr_proof(secret: &[u8], phone_key: &Key) -> String {
    hex::encode(&hmac(secret, &[b"calmos-qr-phone", phone_key]))
}

/// Whether `proof` (the phone's msg 2 `qr` field) shows it scanned the code holding `secret`.
pub fn qr_proof_matches(secret: &[u8], phone_key: &Key, proof: &str) -> bool {
    let Some(given) = hex::decode::<32>(proof) else { return false };
    let expected = hmac(secret, &[b"calmos-qr-phone", phone_key]);
    // Every byte is looked at, so the time taken says nothing about where they differ.
    given.iter().zip(expected).fold(0, |diff, (a, b)| diff | (a ^ b)) == 0
}

/// JavaScript's encodeURIComponent.
pub fn encode_component(text: &str) -> String {
    text.bytes().fold(String::with_capacity(text.len()), |mut out, byte| {
        match byte {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'!' | b'~' | b'*' | b'\'' | b'(' | b')' => {
                out.push(byte.into())
            }
            _ => {
                let _ = write!(out, "%{byte:02X}");
            }
        }
        out
    })
}

/// A query value: `+` is a space, `%xx` a byte, and a stray `%` stays.
pub fn decode_component(text: &str) -> String {
    let mut out = Vec::with_capacity(text.len());
    let mut rest = text.as_bytes();
    while let Some((&byte, after)) = rest.split_first() {
        let escaped = after.get(..2).filter(|_| byte == b'%').and_then(|pair| hex::decode::<1>(str::from_utf8(pair).ok()?));
        rest = if escaped.is_some() { &after[2..] } else { after };
        out.push(match (escaped, byte) {
            (Some([byte]), _) => byte,
            (None, b'+') => b' ',
            (None, byte) => byte,
        });
    }
    String::from_utf8_lossy(&out).into_owned()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::array::from_fn;

    fn phone_key() -> Key {
        from_fn(|i| 32 + i as u8)
    }

    fn uri(name: &str) -> PairUri {
        PairUri { key: phone_key(), secret: (0..16).collect(), name: name.into(), platform: "macos".into() }
    }

    #[test]
    fn proof_matches_the_phones_test_vector() {
        let secret: Vec<u8> = (0..16).collect();
        let proof = qr_proof(&secret, &phone_key());
        assert_eq!(proof, "9c0197ccdad9fe304bf6dce37bb00dcea835bd259a7950038fae188915caaf5a");
        let other_key = from_fn(|i| 33 + i as u8);
        let other_secret: Vec<u8> = (1..17).collect();
        for (secret, key, proof, good) in [
            (&secret, phone_key(), proof.as_str(), true),
            (&secret, phone_key(), &proof.to_uppercase(), true),
            (&secret, other_key, &proof, false),
            (&other_secret, phone_key(), &proof, false),
            (&secret, phone_key(), &proof[2..], false),
            (&secret, phone_key(), "", false),
        ] {
            assert_eq!(qr_proof_matches(secret, &key, proof), good, "{proof}");
        }
    }

    #[test]
    fn builds_the_phones_format_and_reads_it_back() {
        let link =
            "calmos://pair?v=1&k=ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8&s=AAECAwQFBgcICQoLDA0ODw&n=Vee's%20Mac%20%26%20co&p=macos";
        assert_eq!(uri("Vee's Mac & co").build(), link);
        for name in ["Vee's Mac & co", "Desk + 1 / ünï 100%", ""] {
            assert_eq!(PairUri::parse(&uri(name).build()), Some(uri(name)));
        }
    }

    #[test]
    fn rejects_other_links() {
        for text in [
            "https://calmos.app/pair?v=1",
            "calmos://pair?v=2&k=ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8&s=AAECAwQFBgcICQoLDA0ODw",
            "calmos://pair?v=1&k=AAEC&s=AAECAwQFBgcICQoLDA0ODw",
            "calmos://pair?v=1&k=ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8&s=AAEC",
        ] {
            assert_eq!(PairUri::parse(text), None, "{text}");
        }
    }
}
