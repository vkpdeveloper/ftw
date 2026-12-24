//! The login password: sealed with a key only the phone keeps, and sealed again to the CalmOSAuth plugin's own key
//! when macOS asks for an administrator. See docs/companion-protocol-unlock.md.

use aes::cipher::block_padding::Pkcs7;
use aes::cipher::{BlockModeEncrypt, KeyIvInit};
use aes_gcm::aead::{Aead, KeyInit};
use aes_gcm::{Aes256Gcm, Nonce};
use hmac::{Hmac, Mac};
use p256::elliptic_curve::sec1::ToSec1Point;
use p256::{PublicKey, SecretKey};
use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

use crate::{from_b64, random, to_b64};

/// SubjectPublicKeyInfo for a P-256 key: this fixed header, then the 65-byte point.
const SPKI_HEADER: [u8; 26] = [
    0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01, 0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01,
    0x07, 0x03, 0x42, 0x00,
];
/// The longest login password the plugin takes (CALMOS_MAX_PASSWORD).
const MAX_PASSWORD: usize = 1024;
const IV: usize = 12;
const TAG: usize = 16;

/// Seals the password with a fresh random key. The computer keeps the sealed copy (inside the system keychain's
/// encryption too); only the phone keeps the key. Neither alone opens it.
pub(super) fn seal(password: &str) -> (Zeroizing<[u8; 32]>, String) {
    let k = Zeroizing::new(random::<32>());
    let iv = random::<IV>();
    let mut body =
        Aes256Gcm::new((&*k).into()).encrypt(&Nonce::from(iv), password.as_bytes()).expect("a password is far below the cipher's limit");
    let tag = body.split_off(body.len() - TAG);
    (k, to_b64([&iv[..], &tag, &body].concat()))
}

/// The password, or `None` when `k` is not the key it was sealed with.
pub(super) fn open(k: &[u8], sealed: &str) -> Option<Zeroizing<Vec<u8>>> {
    let raw = from_b64(sealed)?;
    let (iv, rest) = raw.split_first_chunk::<IV>()?;
    let (tag, body) = rest.split_first_chunk::<TAG>()?;
    let cipher = Aes256Gcm::new_from_slice(k).ok()?;
    cipher.decrypt(&Nonce::from(*iv), [body, tag].concat().as_slice()).ok().map(Zeroizing::new)
}

/// The point inside a base64 P-256 SubjectPublicKeyInfo, or `None` for anything else.
pub(super) fn plugin_point(spki: &str) -> Option<PublicKey> {
    let der = from_b64(spki)?;
    let point = der.strip_prefix(&SPKI_HEADER).filter(|point| point.len() == 65)?;
    PublicKey::from_sec1_bytes(point).ok()
}

/// Seals the login password to the CalmOSAuth plugin's root-only key (calmos-seal-v1,
/// native/pam_calmos/calmos_seal.h), bound to one request's nonce. Any process running as the person can ask this
/// app over its socket, so the password never leaves in the clear: only the plugin, as root, can open it. `None`
/// when the key or password is unusable.
pub(super) fn seal_for_plugin(spki: &str, nonce: &str, password: &[u8]) -> Option<String> {
    let ephemeral = loop {
        if let Ok(key) = SecretKey::from_slice(&*Zeroizing::new(random::<32>())) {
            break key;
        }
    };
    seal_with(spki, nonce, password, &ephemeral, random())
}

fn seal_with(spki: &str, nonce: &str, password: &[u8], ephemeral: &SecretKey, iv: [u8; 16]) -> Option<String> {
    let point = plugin_point(spki)?;
    if password.is_empty() || password.len() > MAX_PASSWORD || password.contains(&0) {
        return None;
    }
    let e = ephemeral.public_key().to_sec1_point(false);
    let e = e.as_bytes();
    let z = p256::ecdh::diffie_hellman(ephemeral.to_nonzero_scalar(), point.as_affine());
    let key = |label: &str| {
        let hash = Sha256::new().chain_update(format!("calmos-seal-v1 {label}\0")).chain_update(z.raw_secret_bytes()).chain_update(e);
        Zeroizing::new(<[u8; 32]>::from(hash.finalize()))
    };
    let c = cbc::Encryptor::<aes::Aes256>::new((&*key("enc")).into(), &iv.into()).encrypt_padded_vec::<Pkcs7>(password);
    let mut mac = <Hmac<Sha256> as KeyInit>::new_from_slice(&*key("mac")).ok()?;
    let length = u32::try_from(nonce.len()).ok()?.to_be_bytes();
    for part in [&length[..], nonce.as_bytes(), e, &iv, &c] {
        mac.update(part);
    }
    Some(to_b64([e, &iv, &c, &mac.finalize().into_bytes()].concat()))
}

#[cfg(test)]
pub(super) mod tests {
    use aes::cipher::BlockModeDecrypt;
    use p256::pkcs8::EncodePublicKey;

    use super::*;
    use crate::fakes::unhex;

    fn key(byte: u8) -> SecretKey {
        SecretKey::from_slice(&[byte; 32]).unwrap()
    }

    /// The plugin's own key in these tests, the one test_core.c uses.
    pub fn plugin_key() -> String {
        to_b64(key(0x1f).public_key().to_public_key_der().unwrap())
    }

    /// calmos_open_password, written out again from calmos_seal.h.
    pub fn open_as_plugin(sealed: &str, nonce: &str) -> Option<String> {
        let sealed = from_b64(sealed)?;
        let (e, rest) = sealed.split_at(65);
        let (iv, rest) = rest.split_at(16);
        let (c, t) = rest.split_at(rest.len() - 32);
        let z = p256::ecdh::diffie_hellman(key(0x1f).to_nonzero_scalar(), PublicKey::from_sec1_bytes(e).unwrap().as_affine());
        let key = |label: &str| Sha256::digest([format!("calmos-seal-v1 {label}\0").as_bytes(), z.raw_secret_bytes(), e].concat());
        let mut mac = <Hmac<Sha256> as KeyInit>::new_from_slice(&key("mac")).unwrap();
        mac.update(&[&(nonce.len() as u32).to_be_bytes(), nonce.as_bytes(), e, iv, c].concat());
        mac.verify_slice(t).ok()?;
        let plain = cbc::Decryptor::<aes::Aes256>::new_from_slices(&key("enc"), iv).unwrap().decrypt_padded_vec::<Pkcs7>(c).ok()?;
        String::from_utf8(plain).ok()
    }

    #[test]
    fn a_sealed_password_opens_with_its_key_and_nothing_else() {
        let password = "correct horse battery staple ✓";
        let (k, sealed) = seal(password);
        assert_eq!(open(&*k, &sealed).unwrap().as_slice(), password.as_bytes());
        assert_eq!(open(&random::<32>(), &sealed), None);
        assert_eq!(open(&k[..16], &sealed), None);
        assert_eq!(open(&*k, &format!("{}AAAA", &sealed[..sealed.len() - 4])), None);
        assert_eq!(open(&*k, "AAAA"), None);
        // New every time, so two set-ups share nothing.
        let (other, again) = seal(password);
        assert!(*k != *other && sealed != again);
    }

    /// Made by the Electron app's sealPassword (Node's crypto), with key 0x07 * 32 and iv 0x09 * 12.
    #[test]
    fn a_password_the_electron_app_sealed_still_opens() {
        assert_eq!(open(&[7; 32], ELECTRON).unwrap().as_slice(), "test ✓".as_bytes());
    }
    const ELECTRON: &str = "CQkJCQkJCQkJCQkJAFuWB5tqwCc7EBcdwBZzxVPg9+CeEl3y";

    /// The same key and sealed bytes as test_core.c, which opens them with the plugin's own code.
    #[test]
    fn it_is_sealed_exactly_as_the_plugin_expects() {
        const SEALED: &str = "BAObhS22IkCKvlihjA8FZjGmykss/uwZiq4lAXytCdTo4gi2FuDcV3Wl2EB3XTja/UZ22jQQAhXovoV77SukrDAAESIzRFVmd4iZqrvM3e7/pCsqAD4Mu3O+1GfE1+XdUsmHkAPgj6PCGFpTCwd/WWekdTbAIJKBCUB64sFj/Sdh";
        let iv = unhex("00112233445566778899aabbccddeeff").try_into().unwrap();
        assert_eq!(seal_with(&plugin_key(), "Tm9uY2U=", b"correct horse", &key(0x2e), iv).as_deref(), Some(SEALED));
        assert_eq!(open_as_plugin(SEALED, "Tm9uY2U=").as_deref(), Some("correct horse"));
        assert_eq!(open_as_plugin(SEALED, "T3RoZXI="), None);

        let [a, b] = [(); 2].map(|()| seal_for_plugin(&plugin_key(), "n", "pa ss ✓".as_bytes()).unwrap());
        assert_ne!(a, b);
        assert_eq!(open_as_plugin(&a, "n").as_deref(), Some("pa ss ✓"));
    }

    #[test]
    fn what_the_plugin_would_refuse_is_not_sealed() {
        for password in [&b""[..], b"a\0b", &[b'x'; 1025]] {
            assert_eq!(seal_for_plugin(&plugin_key(), "n", password), None);
        }
        let ed25519 = to_b64([unhex("302a300506032b6570032100"), vec![1; 32]].concat());
        for key in ["not a key", &ed25519] {
            assert_eq!(seal_for_plugin(key, "n", b"pw"), None);
        }
    }
}
