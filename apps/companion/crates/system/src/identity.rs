//! This computer's own X25519 key, which its phones are paired with. The private half is only ever written sealed
//! ([`crate::safe`]), in the file and form the Electron app uses, so an installed profile keeps its phones.

use std::fs;
use std::io::{self, Write};

use zeroize::Zeroizing;

use crate::Profile;
use crate::safe::Safe;
use crate::{THIS_OS, from_b64, random, to_b64};
use calm_types::bridge::OsName;

const FILE: &str = "identity.bin";

/// The private key, made on the first run; or in words why there is none.
///
/// A key that is there but does not open is left alone: writing a new one would unpair every phone for good.
pub fn load(profile: &Profile, safe: Option<&dyn Safe>) -> Result<Zeroizing<[u8; 32]>, &'static str> {
    let Some(safe) = safe else { return Err(unavailable(THIS_OS)) };
    let saved = match fs::read(profile.path(FILE)) {
        Ok(sealed) => safe.open(&sealed).and_then(|text| from_b64(&text)),
        Err(e) if e.kind() == io::ErrorKind::NotFound => return create(profile, safe).ok_or(CLOSED),
        Err(_) => None,
    };
    saved.and_then(|key| Some(Zeroizing::new(key.as_slice().try_into().ok()?))).ok_or(CLOSED)
}

const CLOSED: &str = "The system keychain is not available.";

pub fn unavailable(os: OsName) -> &'static str {
    match os {
        OsName::Linux => "No keyring found. Install and unlock GNOME Keyring or KWallet, then open CalmOS again.",
        _ => CLOSED,
    }
}

fn create(profile: &Profile, safe: &dyn Safe) -> Option<Zeroizing<[u8; 32]>> {
    let key = Zeroizing::new(random::<32>());
    let sealed = safe.seal(&Zeroizing::new(to_b64(&key[..])))?;
    fs::create_dir_all(profile.dir()).ok()?;
    let mut options = fs::OpenOptions::new();
    options.write(true).create_new(true);
    #[cfg(unix)]
    std::os::unix::fs::OpenOptionsExt::mode(&mut options, 0o600);
    options.open(profile.path(FILE)).and_then(|mut file| file.write_all(&sealed)).ok()?;
    Some(key)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fakes::{FakeSafe, TempDir};

    #[test]
    fn the_key_is_made_once_kept_sealed_and_never_replaced() {
        let dir = TempDir::new();
        let profile = Profile::new(dir.path().join("CalmOS"));
        let key = load(&profile, Some(&FakeSafe)).unwrap();
        assert_eq!(*load(&profile, Some(&FakeSafe)).unwrap(), *key);

        // Exactly what Electron's loadIdentity reads: the base64 of the private key, sealed.
        let file = fs::read(profile.path(FILE)).unwrap();
        assert_eq!(FakeSafe.open(&file).unwrap().as_str(), to_b64(&key[..]));
        #[cfg(unix)]
        assert_eq!(std::os::unix::fs::PermissionsExt::mode(&fs::metadata(profile.path(FILE)).unwrap().permissions()) & 0o777, 0o600);

        // Sealed by another keychain: said, and left for the keychain that can open it.
        fs::write(profile.path(FILE), "from elsewhere").unwrap();
        assert_eq!(load(&profile, Some(&FakeSafe)), Err(CLOSED));
        assert_eq!(fs::read(profile.path(FILE)).unwrap(), b"from elsewhere");
    }

    #[test]
    fn without_a_keyring_nothing_is_written() {
        let dir = TempDir::new();
        let profile = Profile::new(dir.path());
        assert_eq!(load(&profile, None), Err(unavailable(THIS_OS)));
        assert!(!profile.path(FILE).exists());
    }
}
