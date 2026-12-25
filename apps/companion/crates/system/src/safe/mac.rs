use std::path::Path;

use security_framework::passwords::{get_generic_password, set_generic_password};
use zeroize::Zeroizing;

use super::{Cbc, Keychain, Safe, Unavailable};

/// errSecItemNotFound
const NOT_FOUND: i32 = -25300;

pub fn open(app: &str, _profile: &Path) -> Option<Box<dyn Safe>> {
    let keychain = LoginKeychain { service: format!("{app} Safe Storage"), account: format!("{app} Key") };
    Some(Box::new(Cbc::mac(&keychain).ok()?))
}

struct LoginKeychain {
    service: String,
    account: String,
}

impl Keychain for LoginKeychain {
    fn find(&self) -> Result<Option<Zeroizing<String>>, Unavailable> {
        match get_generic_password(&self.service, &self.account) {
            Ok(password) => String::from_utf8(password).map(|text| Some(Zeroizing::new(text))).map_err(|_| Unavailable),
            Err(error) if error.code() == NOT_FOUND => Ok(None),
            Err(_) => Err(Unavailable),
        }
    }

    fn store(&self, password: &str) -> Result<(), Unavailable> {
        set_generic_password(&self.service, &self.account, password.as_bytes()).map_err(|_| Unavailable)
    }
}
