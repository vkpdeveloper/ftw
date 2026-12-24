//! Values kept the way Electron's safeStorage keeps them, so a profile moves between the two apps and back.
//!
//! safeStorage is Chromium's OSCrypt: a password in the system keychain (`<app> Safe Storage`), stretched into an
//! AES-128-CBC key on macOS and Linux; on Windows an AES-256-GCM key in the profile's `Local State`, itself kept
//! by DPAPI.

use std::path::Path;

use aes::cipher::block_padding::Pkcs7;
use aes::cipher::{BlockModeDecrypt, BlockModeEncrypt, KeyIvInit};
use aes_gcm::aead::{Aead, KeyInit};
use aes_gcm::{Aes256Gcm, Nonce};
use serde_json::{Map, Value, json};
use sha1::Sha1;
use zeroize::Zeroizing;

use crate::{from_b64, random, to_b64};

#[cfg(target_os = "linux")]
#[path = "safe/linux.rs"]
mod os;
#[cfg(target_os = "macos")]
#[path = "safe/mac.rs"]
mod os;
#[cfg(windows)]
#[path = "safe/windows.rs"]
mod os;

#[cfg(target_os = "linux")]
mod backend;

/// Seals text with a key only this person's login can reach. The key was read when it was opened, so these are
/// quick and never ask anything.
pub trait Safe: Send + Sync {
    fn seal(&self, text: &str) -> Option<Vec<u8>>;
    /// `None` for anything it did not seal.
    fn open(&self, sealed: &[u8]) -> Option<Zeroizing<String>>;
}

/// The keychain could not be asked: none, locked, or refused.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Unavailable;

/// Where Chromium keeps its password.
pub trait Keychain {
    fn find(&self) -> Result<Option<Zeroizing<String>>, Unavailable>;
    fn store(&self, password: &str) -> Result<(), Unavailable>;
}

/// What only the person signed in to Windows can undo.
pub trait Dpapi: Send + Sync {
    fn protect(&self, bytes: &[u8]) -> Option<Vec<u8>>;
    fn unprotect(&self, bytes: &[u8]) -> Option<Zeroizing<Vec<u8>>>;
}

/// Opens the system's own, or `None` without one that keeps secrets. `app` is the name Electron ran under,
/// "CalmOS" installed and "CalmOS Dev" in a checkout; `profile` its data folder. The system may ask the person
/// to unlock their keychain, and this waits for it.
pub fn open(app: &str, profile: &Path) -> Option<Box<dyn Safe>> {
    os::open(app, profile)
}

type Key = Zeroizing<[u8; 16]>;

const IV: [u8; 16] = [b' '; 16];

fn stretch(password: &str, rounds: u32) -> Key {
    let mut key = Zeroizing::new([0; 16]);
    pbkdf2::pbkdf2_hmac::<Sha1>(password.as_bytes(), b"saltysalt", rounds, &mut *key);
    key
}

/// macOS and Linux: a three-letter version, then AES-128-CBC under a fixed IV.
pub struct Cbc {
    version: &'static [u8; 3],
    key: Key,
    /// Linux also reads values from before there was a keyring, under a password every Chromium knows.
    known: Option<Key>,
}

impl Cbc {
    pub fn mac(keychain: &impl Keychain) -> Result<Self, Unavailable> {
        Ok(Self { version: b"v10", key: stretch(&password(keychain)?, 1003), known: None })
    }

    pub fn linux(keychain: &impl Keychain) -> Result<Self, Unavailable> {
        Ok(Self { version: b"v11", key: stretch(&password(keychain)?, 1), known: Some(stretch("peanuts", 1)) })
    }
}

/// The password in the keychain, made as Chromium makes it when there is none yet.
fn password(keychain: &impl Keychain) -> Result<Zeroizing<String>, Unavailable> {
    if let Some(password) = keychain.find()?.filter(|p| !p.is_empty()) {
        return Ok(password);
    }
    let password = Zeroizing::new(to_b64(Zeroizing::new(random::<16>())));
    keychain.store(&password)?;
    Ok(password)
}

impl Safe for Cbc {
    fn seal(&self, text: &str) -> Option<Vec<u8>> {
        if text.is_empty() {
            return Some(Vec::new());
        }
        let body = cbc::Encryptor::<aes::Aes128>::new((&*self.key).into(), &IV.into()).encrypt_padded_vec::<Pkcs7>(text.as_bytes());
        Some([self.version.as_slice(), &body].concat())
    }

    fn open(&self, sealed: &[u8]) -> Option<Zeroizing<String>> {
        if sealed.is_empty() {
            return Some(Zeroizing::default());
        }
        let (version, body) = sealed.split_first_chunk()?;
        let key = if version == self.version { &self.key } else { self.known.as_ref().filter(|_| version == b"v10")? };
        let plain = cbc::Decryptor::<aes::Aes128>::new((&**key).into(), &IV.into()).decrypt_padded_vec::<Pkcs7>(body).ok()?;
        text(Zeroizing::new(plain))
    }
}

fn text(plain: Zeroizing<Vec<u8>>) -> Option<Zeroizing<String>> {
    std::str::from_utf8(&plain).ok().map(|text| Zeroizing::new(text.to_owned()))
}

/// Windows: "v10", a 12-byte nonce, then AES-256-GCM; older values are DPAPI's alone.
pub struct Gcm<D> {
    cipher: Aes256Gcm,
    dpapi: D,
}

const DPAPI_PREFIX: &[u8] = b"DPAPI";

impl<D: Dpapi> Gcm<D> {
    /// Reads the key out of `Local State`, or puts a new one there, where Chromium looks for it.
    pub fn new(dpapi: D, profile: &Path) -> Result<Self, Unavailable> {
        let file = profile.join("Local State");
        let mut state: Map<String, Value> = match std::fs::read(&file) {
            // A file that is there but unreadable may hold the only copy of the key: never write over it.
            Ok(text) => serde_json::from_slice(&text).map_err(|_| Unavailable)?,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Map::new(),
            Err(_) => return Err(Unavailable),
        };
        let saved = state.get("os_crypt").and_then(|v| v.get("encrypted_key")).and_then(Value::as_str);
        let key = if let Some(saved) = saved {
            let wrapped = from_b64(saved).ok_or(Unavailable)?;
            dpapi.unprotect(wrapped.strip_prefix(DPAPI_PREFIX).ok_or(Unavailable)?).ok_or(Unavailable)?
        } else {
            let key = Zeroizing::new(random::<32>().to_vec());
            let wrapped = [DPAPI_PREFIX, &dpapi.protect(&key).ok_or(Unavailable)?].concat();
            let crypt = state.entry("os_crypt").or_insert_with(|| json!({}));
            crypt.as_object_mut().ok_or(Unavailable)?.insert("encrypted_key".into(), to_b64(wrapped).into());
            let temp = profile.join("Local State.tmp");
            let written = std::fs::create_dir_all(profile)
                .and_then(|()| std::fs::write(&temp, Value::Object(state).to_string()))
                .and_then(|()| std::fs::rename(&temp, &file));
            written.map_err(|_| Unavailable)?;
            key
        };
        Ok(Self { cipher: Aes256Gcm::new_from_slice(&key).map_err(|_| Unavailable)?, dpapi })
    }
}

impl<D: Dpapi> Safe for Gcm<D> {
    fn seal(&self, text: &str) -> Option<Vec<u8>> {
        if text.is_empty() {
            return Some(Vec::new());
        }
        let nonce = random::<12>();
        let body = self.cipher.encrypt(&Nonce::from(nonce), text.as_bytes()).ok()?;
        Some([b"v10".as_slice(), &nonce, &body].concat())
    }

    fn open(&self, sealed: &[u8]) -> Option<Zeroizing<String>> {
        if sealed.is_empty() {
            return Some(Zeroizing::default());
        }
        let plain = match sealed.strip_prefix(b"v10") {
            Some(rest) => {
                let (nonce, body) = rest.split_first_chunk::<12>()?;
                Zeroizing::new(self.cipher.decrypt(&Nonce::from(*nonce), body).ok()?)
            }
            None => self.dpapi.unprotect(sealed)?,
        };
        text(plain)
    }
}

#[cfg(test)]
mod tests {
    use std::cell::RefCell;

    use super::*;
    use crate::fakes::{TempDir, hex, unhex};

    #[derive(Default)]
    struct FakeKeychain(RefCell<Option<String>>);

    impl Keychain for FakeKeychain {
        fn find(&self) -> Result<Option<Zeroizing<String>>, Unavailable> {
            Ok(self.0.borrow().clone().map(Zeroizing::new))
        }
        fn store(&self, password: &str) -> Result<(), Unavailable> {
            *self.0.borrow_mut() = Some(password.into());
            Ok(())
        }
    }

    fn holding(password: &str) -> FakeKeychain {
        FakeKeychain(RefCell::new(Some(password.into())))
    }

    #[test]
    fn values_electron_sealed_on_linux_open_and_are_sealed_the_same() {
        // Written by Electron 44.9.3's safeStorage in a throwaway profile with a made-up keyring.
        let safe = Cbc::linux(&holding("nBG5NVXqyvqUTqabeAX/2w==")).unwrap();
        for (text, sealed) in [
            ("", ""),
            ("calm", "763131b9bd7d6c8aca16dce64dce6d4a9011e5"),
            (
                "QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVo0MTIzNDU2Nzg=",
                "763131b5f4f61837d97590529ef5981601de566d33d7378b9af989479fb71622dc692578d7cb649c56e4b4dac5891059f02d40f2ffe24707552f223df9664ef697acd1",
            ),
            ("é✓", "7631316f825ac452ba9706ddcc1e87ec4f516f"),
        ] {
            assert_eq!(hex(&safe.seal(text).unwrap()), sealed);
            assert_eq!(safe.open(&unhex(sealed)).unwrap().as_str(), text);
        }
    }

    #[test]
    fn keys_are_chromiums() {
        // kV10Key in Chromium's os_crypt_linux.cc.
        assert_eq!(hex(&*stretch("peanuts", 1)), "fd621fe5a2b402539dfa147ca9272778");
        // macOS, worked out apart from this code with Node's crypto.
        let mac = Cbc::mac(&holding("mock_password")).unwrap();
        assert_eq!(hex(&mac.seal("calm").unwrap()), "763130f37d78baaae9cb7c777add0181d61be6");
    }

    #[test]
    fn linux_reads_a_value_from_before_the_keyring_and_mac_only_its_own() {
        let plain = Cbc { version: b"v10", key: stretch("peanuts", 1), known: None }.seal("calm").unwrap();
        assert_eq!(Cbc::linux(&holding("pw")).unwrap().open(&plain).unwrap().as_str(), "calm");
        let mac = Cbc::mac(&holding("pw")).unwrap();
        assert!(mac.open(&plain).is_none());
        let sealed = mac.seal("calm").unwrap();
        assert!(sealed.starts_with(b"v10"));
        assert_eq!(mac.open(&sealed).unwrap().as_str(), "calm");
        for junk in [b"v12whatever".as_slice(), b"calm", b"v1", b"v10", b"v10short"] {
            assert!(mac.open(junk).is_none());
        }
    }

    #[test]
    fn a_missing_password_is_made_once_and_kept() {
        let keychain = FakeKeychain::default();
        let sealed = Cbc::linux(&keychain).unwrap().seal("calm").unwrap();
        assert_eq!(from_b64(keychain.0.borrow().as_ref().unwrap()).unwrap().len(), 16);
        assert_eq!(Cbc::linux(&keychain).unwrap().open(&sealed).unwrap().as_str(), "calm");
    }

    /// Stands in for Windows: marks what it "protected".
    struct FakeDpapi;
    impl Dpapi for FakeDpapi {
        fn protect(&self, bytes: &[u8]) -> Option<Vec<u8>> {
            Some([b"win:", bytes].concat())
        }
        fn unprotect(&self, bytes: &[u8]) -> Option<Zeroizing<Vec<u8>>> {
            bytes.strip_prefix(b"win:").map(|b| Zeroizing::new(b.to_vec()))
        }
    }

    #[test]
    fn windows_values_open_with_the_key_in_local_state() {
        // McGrew and Viega's AES-256-GCM test case 14: a zero key and nonce over sixteen zero bytes.
        let dir = TempDir::new();
        let key = to_b64([b"DPAPIwin:".as_slice(), &[0; 32]].concat());
        std::fs::write(dir.path().join("Local State"), json!({ "os_crypt": { "encrypted_key": key } }).to_string()).unwrap();
        let safe = Gcm::new(FakeDpapi, dir.path()).unwrap();
        let sealed = [b"v10".as_slice(), &[0; 12], &unhex("cea7403d4d606b6e074ec5d3baf39d18d0d1c8a799996bf0265b98b5d48ab919")].concat();
        assert_eq!(safe.open(&sealed).unwrap().as_bytes(), [0; 16]);
        assert_eq!(safe.open(&safe.seal("calm").unwrap()).unwrap().as_str(), "calm");
        // From before Chromium had its own key.
        assert_eq!(safe.open(b"win:calm").unwrap().as_str(), "calm");
        assert!(safe.open(&[b"v10".as_slice(), &[1; 40]].concat()).is_none());
    }

    #[test]
    fn a_new_windows_key_goes_beside_what_local_state_holds_and_a_broken_file_is_left_alone() {
        let dir = TempDir::new();
        let file = dir.path().join("Local State");
        std::fs::write(&file, r#"{"browser":{"x":1},"os_crypt":{"audit_enabled":true}}"#).unwrap();
        let sealed = Gcm::new(FakeDpapi, dir.path()).unwrap().seal("calm").unwrap();
        let state: Value = serde_json::from_slice(&std::fs::read(&file).unwrap()).unwrap();
        assert_eq!((&state["browser"]["x"], &state["os_crypt"]["audit_enabled"]), (&json!(1), &json!(true)));
        assert_eq!(Gcm::new(FakeDpapi, dir.path()).unwrap().open(&sealed).unwrap().as_str(), "calm");

        std::fs::write(&file, "half a fi").unwrap();
        assert!(Gcm::new(FakeDpapi, dir.path()).is_err());
        assert_eq!(std::fs::read_to_string(&file).unwrap(), "half a fi");
    }
}
