use std::collections::HashMap;
use std::path::Path;

use secret_service::EncryptionType;
use secret_service::blocking::SecretService;
use serde::Serialize;
use serde::de::DeserializeOwned;
use zbus::zvariant::{DynamicType, Type};
use zbus::{Connection, Proxy, block_on};
use zeroize::Zeroizing;

use super::backend::{Backend, choose};
use super::{Cbc, Keychain, Safe, Unavailable};

const FLAG: &str = "--password-store=";

pub fn open(app: &str, _profile: &Path) -> Option<Box<dyn Safe>> {
    let flag = std::env::args().find_map(|arg| arg.strip_prefix(FLAG).map(str::to_owned));
    let backend = choose(flag.as_deref(), |name| std::env::var(name).ok());
    // These calls wait on D-Bus, which its library refuses to do on a thread that runs an async runtime.
    std::thread::scope(|scope| {
        let safe = scope.spawn(|| match backend {
            Backend::SecretService => Cbc::linux(&Libsecret { app }),
            Backend::KWallet(service, path) => Cbc::linux(&KWallet { app, service, path }),
            Backend::Plain => Err(Unavailable),
        });
        Some(Box::new(safe.join().ok()?.ok()?) as Box<dyn Safe>)
    })
}

/// GNOME Keyring and the others that speak the Secret Service, as Chromium's libsecret schema stores it.
struct Libsecret<'a> {
    app: &'a str,
}

impl From<secret_service::Error> for Unavailable {
    fn from(_: secret_service::Error) -> Self {
        Self
    }
}

/// Some of them do not encrypt what crosses the bus; libsecret falls back too.
fn connect() -> Result<SecretService<'static>, Unavailable> {
    Ok(SecretService::connect(EncryptionType::Dh).or_else(|_| SecretService::connect(EncryptionType::Plain))?)
}

impl Keychain for Libsecret<'_> {
    fn find(&self) -> Result<Option<Zeroizing<String>>, Unavailable> {
        let service = connect()?;
        let found = service.search_items(HashMap::from([("application", self.app)]))?;
        let Some(item) = found.unlocked.first().or(found.locked.first()) else { return Ok(None) };
        item.ensure_unlocked().or_else(|_| item.unlock())?;
        String::from_utf8(item.get_secret()?).map(|text| Some(Zeroizing::new(text))).map_err(|_| Unavailable)
    }

    fn store(&self, password: &str) -> Result<(), Unavailable> {
        let service = connect()?;
        let collection = service.get_default_collection()?;
        collection.ensure_unlocked().or_else(|_| collection.unlock())?;
        let attributes = HashMap::from([("application", self.app), ("xdg:schema", "chrome_libsecret_os_crypt_password_v2")]);
        collection.create_item("Chromium Safe Storage", attributes, password.as_bytes(), true, "text/plain")?;
        Ok(())
    }
}

/// KDE's wallet, over its own D-Bus interface.
struct KWallet<'a> {
    app: &'a str,
    service: &'static str,
    path: &'static str,
}

const FOLDER: &str = "Chromium Keys";
const ENTRY: &str = "Chromium Safe Storage";

impl From<zbus::Error> for Unavailable {
    fn from(_: zbus::Error) -> Self {
        Self
    }
}

/// One call on the open wallet's service.
fn call<T: DeserializeOwned + Type>(wallet: &Proxy, method: &str, args: &(impl Serialize + DynamicType)) -> Result<T, Unavailable> {
    Ok(block_on(wallet.call(method, args))?)
}

impl KWallet<'_> {
    /// Opens the wallet, asking the person if it is closed, and leaves it open for the desktop to close.
    fn with<T>(&self, work: impl FnOnce(&Proxy, i32) -> Result<T, Unavailable>) -> Result<T, Unavailable> {
        let bus = block_on(Connection::session())?;
        let wallet = block_on(Proxy::new(&bus, self.service, self.path, "org.kde.KWallet"))?;
        if !call::<bool>(&wallet, "isEnabled", &())? {
            return Err(Unavailable);
        }
        let name: String = call(&wallet, "networkWallet", &())?;
        let handle: i32 = call(&wallet, "open", &(name, 0_i64, self.app))?;
        if handle < 0 { Err(Unavailable) } else { work(&wallet, handle) }
    }
}

impl Keychain for KWallet<'_> {
    fn find(&self) -> Result<Option<Zeroizing<String>>, Unavailable> {
        self.with(|wallet, handle| {
            let entry = (handle, FOLDER, ENTRY, self.app);
            if !call::<bool>(wallet, "hasFolder", &(handle, FOLDER, self.app))? || !call::<bool>(wallet, "hasEntry", &entry)? {
                return Ok(None);
            }
            Ok(Some(Zeroizing::new(call(wallet, "readPassword", &entry)?)))
        })
    }

    fn store(&self, password: &str) -> Result<(), Unavailable> {
        self.with(|wallet, handle| {
            let folder = (handle, FOLDER, self.app);
            if !call::<bool>(wallet, "hasFolder", &folder)? && !call::<bool>(wallet, "createFolder", &folder)? {
                return Err(Unavailable);
            }
            let wrote: i32 = call(wallet, "writePassword", &(handle, FOLDER, ENTRY, password, self.app))?;
            if wrote == 0 { Ok(()) } else { Err(Unavailable) }
        })
    }
}
