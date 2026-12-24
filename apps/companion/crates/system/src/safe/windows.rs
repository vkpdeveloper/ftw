use std::path::Path;
use std::ptr::{null, null_mut};

use windows_sys::Win32::Foundation::LocalFree;
use windows_sys::Win32::Security::Cryptography::{CRYPT_INTEGER_BLOB, CryptProtectData, CryptUnprotectData};
use zeroize::{Zeroize, Zeroizing};

use super::{Dpapi, Gcm, Safe};

pub fn open(_app: &str, profile: &Path) -> Option<Box<dyn Safe>> {
    Some(Box::new(Gcm::new(Windows, profile).ok()?))
}

struct Windows;

fn blob(bytes: &[u8]) -> Option<CRYPT_INTEGER_BLOB> {
    Some(CRYPT_INTEGER_BLOB { cbData: bytes.len().try_into().ok()?, pbData: bytes.as_ptr().cast_mut() })
}

/// Copies what Windows allocated, wipes it and gives it back.
///
/// # Safety
/// `out` must be a blob one of the two calls below just filled.
unsafe fn take(out: CRYPT_INTEGER_BLOB) -> Zeroizing<Vec<u8>> {
    // SAFETY: Windows allocated `cbData` bytes at `pbData`, and nothing else holds them.
    unsafe {
        let bytes = std::slice::from_raw_parts_mut(out.pbData, out.cbData as usize);
        let copy = Zeroizing::new(bytes.to_vec());
        bytes.zeroize();
        LocalFree(out.pbData.cast());
        copy
    }
}

impl Dpapi for Windows {
    fn protect(&self, bytes: &[u8]) -> Option<Vec<u8>> {
        let input = blob(bytes)?;
        let mut out = CRYPT_INTEGER_BLOB { cbData: 0, pbData: null_mut() };
        // SAFETY: `input` points at `bytes`, only read; `out` is taken only when the call says it filled it.
        unsafe { (CryptProtectData(&input, null(), null(), null(), null(), 0, &mut out) != 0).then(|| take(out).to_vec()) }
    }

    fn unprotect(&self, bytes: &[u8]) -> Option<Zeroizing<Vec<u8>>> {
        let input = blob(bytes)?;
        let mut out = CRYPT_INTEGER_BLOB { cbData: 0, pbData: null_mut() };
        // SAFETY: `input` points at `bytes`, only read; `out` is taken only when the call says it filled it.
        unsafe { (CryptUnprotectData(&input, null_mut(), null(), null(), null(), 0, &mut out) != 0).then(|| take(out)) }
    }
}
