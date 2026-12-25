//! `Noise_XX_25519_AESGCM_SHA256`, revision 34 of the Noise spec. Only the XX pattern without
//! PSK is needed, so the token list is fixed.

use std::fmt;

use aes_gcm::aead::AeadInOut;
use aes_gcm::{Aes256Gcm, KeyInit};
use hmac::{Hmac, Mac};
use sha2::{Digest, Sha256};
use x25519_dalek::{PublicKey, StaticSecret};

use crate::hex;

pub const PROTOCOL_NAME: &str = "Noise_XX_25519_AESGCM_SHA256";
/// The longest Noise message, tag included.
pub const MAX_MESSAGE: usize = 65535;
pub const TAG: usize = 16;
const DH: usize = 32;
/// The spec reserves 2^64-1; the companion protocol closes well before that.
const MAX_NONCE: u64 = 1 << 63;

pub type Key = [u8; 32];

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum NoiseError {
    TooShort,
    TooLong(usize),
    /// The tag does not match: changed, replayed, reordered, or another key.
    Decrypt,
    NonceExhausted,
    /// A handshake message written or read when it was the other side's, or after the last.
    OutOfTurn,
    /// The other side's public key gives no shared secret.
    BadKey,
}

impl fmt::Display for NoiseError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::TooShort => f.write_str("message too short"),
            Self::TooLong(size) => write!(f, "frame too long: {size}"),
            Self::Decrypt => f.write_str("message could not be decrypted"),
            Self::NonceExhausted => f.write_str("nonce exhausted"),
            Self::OutOfTurn => f.write_str("handshake message out of turn"),
            Self::BadKey => f.write_str("bad public key"),
        }
    }
}

impl std::error::Error for NoiseError {}

/// An X25519 key pair. Printing it never shows the private key.
#[derive(Clone, PartialEq, Eq)]
pub struct KeyPair {
    pub public: Key,
    private: Key,
}

impl KeyPair {
    pub fn generate() -> Self {
        Self::from_private(random())
    }

    pub fn from_private(private: Key) -> Self {
        Self { public: PublicKey::from(&StaticSecret::from(private)).to_bytes(), private }
    }

    /// For saving it, encrypted.
    pub fn private(&self) -> &Key {
        &self.private
    }

    fn dh(&self, public: &Key) -> Result<Key, NoiseError> {
        let shared = StaticSecret::from(self.private).diffie_hellman(&PublicKey::from(*public));
        if shared.was_contributory() { Ok(shared.to_bytes()) } else { Err(NoiseError::BadKey) }
    }
}

impl fmt::Debug for KeyPair {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "KeyPair({})", hex::encode(&self.public))
    }
}

/// Bytes from the operating system's secure random source.
pub fn random<const N: usize>() -> [u8; N] {
    let mut bytes = [0; N];
    getrandom::fill(&mut bytes).expect("the system's random source works");
    bytes
}

pub(crate) fn sha256(parts: &[&[u8]]) -> [u8; 32] {
    parts.iter().fold(Sha256::new(), |hash, part| hash.chain_update(part)).finalize().into()
}

pub(crate) fn hmac(key: &[u8], parts: &[&[u8]]) -> [u8; 32] {
    let mac = Hmac::<Sha256>::new_from_slice(key).expect("HMAC takes a key of any length");
    parts.iter().fold(mac, |mac, part| mac.chain_update(part)).finalize().into_bytes().into()
}

fn hkdf(ck: &[u8], ikm: &[u8]) -> ([u8; 32], [u8; 32]) {
    let temp = hmac(ck, &[ikm]);
    let first = hmac(&temp, &[&[1]]);
    let second = hmac(&temp, &[&first, &[2]]);
    (first, second)
}

/// One direction's key and message counter. Without a key it passes bytes through.
#[derive(Default)]
pub struct CipherState {
    key: Option<Aes256Gcm>,
    n: u64,
}

impl CipherState {
    pub fn new(key: Key) -> Self {
        Self { key: Some(Aes256Gcm::new(&key.into())), n: 0 }
    }

    fn nonce(&self) -> Result<[u8; 12], NoiseError> {
        if self.n >= MAX_NONCE {
            return Err(NoiseError::NonceExhausted);
        }
        let mut nonce = [0; 12];
        nonce[4..].copy_from_slice(&self.n.to_be_bytes());
        Ok(nonce)
    }

    /// Encrypts `out[from..]` where it is and appends the tag.
    fn seal(&mut self, ad: &[u8], out: &mut Vec<u8>, from: usize) -> Result<(), NoiseError> {
        let nonce = self.nonce()?;
        let Some(key) = &self.key else { return Ok(()) };
        let size = out.len() - from + TAG;
        let tag = key.encrypt_inout_detached(&nonce.into(), ad, (&mut out[from..]).into()).map_err(|_| NoiseError::TooLong(size))?;
        out.extend_from_slice(&tag);
        self.n += 1;
        Ok(())
    }

    /// Decrypts `message` where it is and returns how much of it is plaintext.
    pub fn open_in_place(&mut self, ad: &[u8], message: &mut [u8]) -> Result<usize, NoiseError> {
        let nonce = self.nonce()?;
        let Some(key) = &self.key else { return Ok(message.len()) };
        let size = message.len().checked_sub(TAG).ok_or(NoiseError::TooShort)?;
        let (body, tag) = message.split_at_mut(size);
        let tag: [u8; TAG] = (&*tag).try_into().map_err(|_| NoiseError::TooShort)?;
        key.decrypt_inout_detached(&nonce.into(), ad, body.into(), &tag.into()).map_err(|_| NoiseError::Decrypt)?;
        self.n += 1;
        Ok(size)
    }

    /// Appends a transport frame to `out`: the 2-byte length, then `parts` joined and encrypted
    /// with an empty AD, with no buffer in between.
    pub fn encrypt_frame(&mut self, parts: &[&[u8]], out: &mut Vec<u8>) -> Result<(), NoiseError> {
        let size = parts.iter().map(|part| part.len()).sum::<usize>() + TAG;
        let header = u16::try_from(size).map_err(|_| NoiseError::TooLong(size))?;
        let start = out.len();
        out.reserve(2 + size);
        out.extend_from_slice(&header.to_be_bytes());
        for part in parts {
            out.extend_from_slice(part);
        }
        self.seal(&[], out, start + 2).inspect_err(|_| out.truncate(start))
    }
}

struct SymmetricState {
    ck: [u8; 32],
    h: [u8; 32],
    cipher: CipherState,
}

impl SymmetricState {
    fn new() -> Self {
        // The name is 28 bytes, so it is padded, not hashed.
        let mut h = [0; 32];
        h[..PROTOCOL_NAME.len()].copy_from_slice(PROTOCOL_NAME.as_bytes());
        Self { ck: h, h, cipher: CipherState::default() }
    }

    fn mix_key(&mut self, ikm: &[u8]) {
        let (ck, key) = hkdf(&self.ck, ikm);
        self.ck = ck;
        self.cipher = CipherState::new(key);
    }

    fn mix_hash(&mut self, data: &[u8]) {
        self.h = sha256(&[&self.h, data]);
    }

    fn encrypt_and_hash(&mut self, plaintext: &[u8], out: &mut Vec<u8>) -> Result<(), NoiseError> {
        let start = out.len();
        out.extend_from_slice(plaintext);
        self.cipher.seal(&self.h, out, start)?;
        self.mix_hash(&out[start..]);
        Ok(())
    }

    fn decrypt_and_hash(&mut self, ciphertext: &[u8]) -> Result<Vec<u8>, NoiseError> {
        let mut out = ciphertext.to_vec();
        let size = self.cipher.open_in_place(&self.h, &mut out)?;
        out.truncate(size);
        self.mix_hash(ciphertext);
        Ok(out)
    }
}

#[derive(Clone, Copy)]
enum Token {
    E,
    S,
    Ee,
    Es,
    Se,
}

const XX: [&[Token]; 3] = [&[Token::E], &[Token::E, Token::Ee, Token::S, Token::Es], &[Token::S, Token::Se]];

/// What a finished handshake gives both sides.
pub struct Keys {
    pub send: CipherState,
    pub receive: CipherState,
    /// The final handshake hash, used for the pairing code.
    pub handshake_hash: [u8; 32],
    pub remote_static: Key,
}

pub struct Handshake {
    initiator: bool,
    symmetric: SymmetricState,
    s: KeyPair,
    e: Option<KeyPair>,
    re: Option<Key>,
    rs: Option<Key>,
    step: usize,
}

impl Handshake {
    pub fn new(initiator: bool, s: KeyPair, prologue: &[u8]) -> Self {
        let mut symmetric = SymmetricState::new();
        symmetric.mix_hash(prologue);
        Self { initiator, symmetric, s, e: None, re: None, rs: None, step: 0 }
    }

    /// The other side's static key, known once their `s` token has been read.
    pub fn remote_static(&self) -> Option<Key> {
        self.rs
    }

    /// The tokens of the next message, if it is ours to write (or to read, when `writing` is false).
    fn tokens(&self, writing: bool) -> Result<&'static [Token], NoiseError> {
        let ours = self.step.is_multiple_of(2) == self.initiator;
        XX.get(self.step).copied().filter(|_| ours == writing).ok_or(NoiseError::OutOfTurn)
    }

    pub fn write_message(&mut self, payload: &[u8]) -> Result<Vec<u8>, NoiseError> {
        let mut out = Vec::new();
        for token in self.tokens(true)? {
            match token {
                Token::E => {
                    let e = self.e.get_or_insert_with(KeyPair::generate).public;
                    out.extend_from_slice(&e);
                    self.symmetric.mix_hash(&e);
                }
                Token::S => self.symmetric.encrypt_and_hash(&self.s.public, &mut out)?,
                Token::Ee | Token::Es | Token::Se => self.mix_dh(*token)?,
            }
        }
        self.symmetric.encrypt_and_hash(payload, &mut out)?;
        self.step += 1;
        if out.len() > MAX_MESSAGE { Err(NoiseError::TooLong(out.len())) } else { Ok(out) }
    }

    pub fn read_message(&mut self, message: &[u8]) -> Result<Vec<u8>, NoiseError> {
        let mut rest = message;
        let mut take = |size: usize| {
            let (part, after) = rest.split_at_checked(size).ok_or(NoiseError::TooShort)?;
            rest = after;
            Ok(part)
        };
        for token in self.tokens(false)? {
            match token {
                Token::E => {
                    let e = take(DH)?;
                    self.re = e.try_into().ok();
                    self.symmetric.mix_hash(e);
                }
                // Always encrypted in XX: `ee` comes before the first `s`.
                Token::S => self.rs = self.symmetric.decrypt_and_hash(take(DH + TAG)?)?.try_into().ok(),
                Token::Ee | Token::Es | Token::Se => self.mix_dh(*token)?,
            }
        }
        let payload = self.symmetric.decrypt_and_hash(rest)?;
        self.step += 1;
        Ok(payload)
    }

    pub fn finish(self) -> Result<Keys, NoiseError> {
        let remote_static = self.rs.filter(|_| self.step == XX.len()).ok_or(NoiseError::OutOfTurn)?;
        let (first, second) = hkdf(&self.symmetric.ck, &[]);
        let (send, receive) = if self.initiator { (first, second) } else { (second, first) };
        Ok(Keys { send: CipherState::new(send), receive: CipherState::new(receive), handshake_hash: self.symmetric.h, remote_static })
    }

    fn mix_dh(&mut self, token: Token) -> Result<(), NoiseError> {
        // es: the initiator's e with the responder's s. se: the initiator's s with the responder's e.
        let (ours, theirs) = match (token, self.initiator) {
            (Token::Es, true) | (Token::Se, false) => (self.e.as_ref(), self.rs),
            (Token::Es, false) | (Token::Se, true) => (Some(&self.s), self.re),
            _ => (self.e.as_ref(), self.re),
        };
        let shared = ours.zip(theirs).ok_or(NoiseError::OutOfTurn).and_then(|(ours, theirs)| ours.dh(&theirs))?;
        self.symmetric.mix_key(&shared);
        Ok(())
    }
}

/// A device's id: the first 8 bytes of SHA-256 of its static public key, in hex.
pub fn fingerprint(public: &Key) -> String {
    hex::encode(&sha256(&[public])[..8])
}

/// The 6-digit code both screens show while pairing.
pub fn pairing_code(handshake_hash: &[u8; 32]) -> String {
    let [a, b, c, d, ..] = sha256(&[b"calmos-pair", handshake_hash]);
    format!("{:06}", u32::from_be_bytes([a, b, c, d]) % 1_000_000)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;

    fn bytes(text: &Value) -> Vec<u8> {
        let text = text.as_str().unwrap();
        (0..text.len()).step_by(2).map(|i| u8::from_str_radix(&text[i..i + 2], 16).unwrap()).collect()
    }

    fn pair(value: &Value) -> KeyPair {
        KeyPair::from_private(bytes(value).try_into().unwrap())
    }

    fn sides(prologue: &[u8], other: &[u8]) -> (Handshake, Handshake) {
        let a = Handshake::new(true, KeyPair::from_private([1; 32]), prologue);
        (a, Handshake::new(false, KeyPair::from_private([2; 32]), other))
    }

    #[test]
    fn cacophony_vectors() {
        let path = concat!(env!("CARGO_MANIFEST_DIR"), "/tests/vectors/noise-xx-25519-aesgcm-sha256.json");
        let file: Value = serde_json::from_slice(&std::fs::read(path).unwrap()).unwrap();
        for v in file["vectors"].as_array().unwrap() {
            assert_eq!(v["protocol_name"], PROTOCOL_NAME);
            let mut initiator = Handshake::new(true, pair(&v["init_static"]), &bytes(&v["init_prologue"]));
            initiator.e = Some(pair(&v["init_ephemeral"]));
            let mut responder = Handshake::new(false, pair(&v["resp_static"]), &bytes(&v["resp_prologue"]));
            responder.e = Some(pair(&v["resp_ephemeral"]));
            let messages = v["messages"].as_array().unwrap();
            for (i, m) in messages[..3].iter().enumerate() {
                let (writer, reader) = if i % 2 == 0 { (&mut initiator, &mut responder) } else { (&mut responder, &mut initiator) };
                let sent = writer.write_message(&bytes(&m["payload"])).unwrap();
                assert_eq!(sent, bytes(&m["ciphertext"]));
                assert_eq!(reader.read_message(&sent).unwrap(), bytes(&m["payload"]));
            }
            let (mut a, mut b) = (initiator.finish().unwrap(), responder.finish().unwrap());
            assert_eq!(hex::encode(&a.handshake_hash), v["handshake_hash"]);
            assert_eq!(a.handshake_hash, b.handshake_hash);
            for (i, m) in messages.iter().enumerate().skip(3) {
                let (writer, reader) = if i % 2 == 0 { (&mut a, &mut b) } else { (&mut b, &mut a) };
                let mut frame = Vec::new();
                writer.send.encrypt_frame(&[&bytes(&m["payload"])], &mut frame).unwrap();
                assert_eq!(frame[2..], bytes(&m["ciphertext"]));
                let size = reader.receive.open_in_place(&[], &mut frame[2..]).unwrap();
                assert_eq!(frame[2..2 + size], bytes(&m["payload"]));
            }
        }
    }

    #[test]
    fn a_tampered_message_and_another_prologue_are_refused() {
        let (mut a, mut b) = sides(b"p", b"p");
        b.read_message(&a.write_message(&[]).unwrap()).unwrap();
        let mut second = b.write_message(b"{}").unwrap();
        second[40] ^= 1;
        assert_eq!(a.read_message(&second), Err(NoiseError::Decrypt));

        let (mut a, mut b) = sides(b"calmos-companion-v1", b"other");
        b.read_message(&a.write_message(&[]).unwrap()).unwrap();
        assert!(a.read_message(&b.write_message(&[]).unwrap()).is_err());
    }

    #[test]
    fn a_message_out_of_turn_or_cut_short_is_refused() {
        let (mut a, mut b) = sides(b"p", b"p");
        assert_eq!(b.write_message(&[]), Err(NoiseError::OutOfTurn));
        let first = a.write_message(&[]).unwrap();
        assert_eq!(a.write_message(&[]), Err(NoiseError::OutOfTurn));
        assert_eq!(b.read_message(&first[..20]), Err(NoiseError::TooShort));
        assert!(a.finish().is_err());
    }

    #[test]
    fn frames_are_the_length_and_the_ciphertext_and_must_come_in_order() {
        let key = random();
        let (mut sender, mut receiver) = (CipherState::new(key), CipherState::new(key));
        let mut wire = Vec::new();
        for n in 0..300 {
            let message = vec![n as u8; if n % 7 == 0 { 60_005 } else { n * 13 }];
            wire.clear();
            // In two parts, as a stream chunk goes: its header, then its bytes.
            let (head, tail) = message.split_at(message.len().min(5));
            sender.encrypt_frame(&[head, tail], &mut wire).unwrap();
            assert_eq!(usize::from(u16::from_be_bytes([wire[0], wire[1]])), wire.len() - 2);
            let size = receiver.open_in_place(&[], &mut wire[2..]).unwrap();
            assert_eq!(wire[2..2 + size], message);
        }
        wire.clear();
        sender.encrypt_frame(&[b"first"], &mut wire).unwrap();
        wire.clear();
        sender.encrypt_frame(&[b"second"], &mut wire).unwrap();
        assert_eq!(receiver.open_in_place(&[], &mut wire[2..]), Err(NoiseError::Decrypt));

        let kept = wire.len();
        assert_eq!(sender.encrypt_frame(&[&[0; 65_520]], &mut wire), Err(NoiseError::TooLong(65_536)));
        assert_eq!(wire.len(), kept);
    }

    #[test]
    fn pairing_codes_agree_and_keep_leading_zeros() {
        let (mut a, mut b) = sides(b"calmos-companion-v1", b"calmos-companion-v1");
        b.read_message(&a.write_message(&[]).unwrap()).unwrap();
        a.read_message(&b.write_message(br#"{"name":"Pixel"}"#).unwrap()).unwrap();
        b.read_message(&a.write_message(br#"{"mode":"pair"}"#).unwrap()).unwrap();
        let (a, b) = (a.finish().unwrap(), b.finish().unwrap());
        assert_eq!(pairing_code(&a.handshake_hash), pairing_code(&b.handshake_hash));

        let codes: Vec<_> = (0..=255).map(|i| pairing_code(&[i; 32])).collect();
        assert!(codes.iter().all(|code| code.len() == 6));
        assert!(codes.iter().any(|code| code.starts_with('0')));
    }
}
