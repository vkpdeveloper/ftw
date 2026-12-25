//! Apps on this computer that can open a kind of file, for the Open with menu, and opening a file
//! with one. macOS asks Launch Services; Linux reads the desktop entries' mime caches. Windows has
//! no list, only its own Open with dialog. The rules are [`calm_logic_host::openwith`]'s.

use std::collections::BTreeSet;
use std::ffi::OsStr;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

pub use calm_logic_host::openwith::ComputerApp;
use calm_logic_host::openwith::{desktop_entry_name, ids_for_mime, order_apps, wider_mime};
use tokio::process::Command;
use tokio::task::spawn_blocking;

use crate::names::split_ext;

/// Launch Services by extension; files it knows nothing about fall back to the apps that open any
/// data, like Finder does.
const MAC_SCRIPT: &str = r"ObjC.import('AppKit')
function run(argv) {
  const UTType = $.NSClassFromString('UTType')
  const ws = $.NSWorkspace.sharedWorkspace
  let type = argv[0] ? UTType.typeWithFilenameExtension(argv[0]) : null
  let urls = type && !type.isNil() ? ws.URLsForApplicationsToOpenContentType(type) : null
  if (!urls || urls.count === 0) {
    type = UTType.typeWithIdentifier('public.data')
    urls = ws.URLsForApplicationsToOpenContentType(type)
  }
  const def = ws.URLForApplicationToOpenContentType(type)
  const fm = $.NSFileManager.defaultManager
  const out = []
  for (let i = 0; i < urls.count; i++) {
    const path = urls.objectAtIndex(i).path.js
    out.push({ id: path, name: fm.displayNameAtPath(path).js.replace(/\.app$/, ''), isDefault: !def.isNil() && def.path.js === path })
  }
  return JSON.stringify(out)
}";

/// Apps that can open a file called `name` of type `mime`, default first. Empty when unknown: the menu
/// still offers the default app and Other.
pub async fn apps_for(name: &str, mime: &str) -> Vec<ComputerApp> {
    let apps = if cfg!(target_os = "macos") {
        mac_apps(name).await
    } else if cfg!(target_os = "linux") {
        linux_apps(mime).await
    } else {
        Ok(Vec::new())
    };
    order_apps(apps.unwrap_or_default())
}

/// Opens `file` with the app `id` from [`apps_for`], or with an app the person picked.
pub async fn open_with(file: &Path, id: &str) -> bool {
    let app = Path::new(id);
    let is = |extension: &str| app.extension() == Some(OsStr::new(extension)) && app.exists();
    if cfg!(target_os = "macos") && is("app") {
        run("open", ["-a".as_ref(), app.as_os_str(), file.as_os_str()]).await.is_ok()
    } else if cfg!(target_os = "linux") && is("desktop") {
        run("gio", ["launch".as_ref(), app.as_os_str(), file.as_os_str()]).await.is_ok()
    } else {
        false
    }
}

/// Windows' own "How do you want to open this file?" dialog.
pub async fn windows_open_as(file: &Path) -> bool {
    run("rundll32.exe", ["shell32.dll,OpenAs_RunDLL".as_ref(), file.as_os_str()]).await.is_ok()
}

/// What the command printed; an error when it can't run or fails.
async fn run<'a>(program: &str, args: impl IntoIterator<Item = &'a OsStr>) -> io::Result<String> {
    let out = Command::new(program).args(args).output().await?;
    if out.status.success() { Ok(String::from_utf8_lossy(&out.stdout).into_owned()) } else { Err(io::Error::other(program.to_owned())) }
}

async fn mac_apps(name: &str) -> io::Result<Vec<ComputerApp>> {
    let extension = split_ext(name).1.trim_start_matches('.').to_lowercase();
    let listed = run("osascript", ["-l", "JavaScript", "-e", MAC_SCRIPT, &extension].map(OsStr::new)).await?;
    Ok(serde_json::from_str(&listed)?)
}

/// Where desktop entries are, the person's own first.
fn application_dirs() -> Vec<PathBuf> {
    let shared = std::env::var_os("XDG_DATA_DIRS").filter(|dirs| !dirs.is_empty()).unwrap_or("/usr/local/share:/usr/share".into());
    let shared: Vec<_> = std::env::split_paths(&shared).filter(|dir| !dir.as_os_str().is_empty()).collect();
    dirs::data_dir().into_iter().chain(shared).map(|dir| dir.join("applications")).collect()
}

async fn linux_apps(mime: &str) -> io::Result<Vec<ComputerApp>> {
    let mut asked = Some(mime);
    while let Some(mime) = asked {
        let default = run("xdg-mime", ["query", "default", mime].map(OsStr::new)).await.unwrap_or_default();
        let (kind, default) = (mime.to_owned(), default.trim().to_owned());
        let apps = spawn_blocking(move || apps_in(&application_dirs(), &kind, &default)).await?;
        if !apps.is_empty() {
            return Ok(apps);
        }
        asked = wider_mime(mime);
    }
    Ok(Vec::new())
}

/// The apps these folders list for `mime`, and the `default` one, by its desktop id.
fn apps_in(dirs: &[PathBuf], mime: &str, default: &str) -> Vec<ComputerApp> {
    let read = |path: PathBuf| fs::read(path).map(|text| String::from_utf8_lossy(&text).into_owned()).unwrap_or_default();
    let caches: Vec<_> = dirs.iter().map(|dir| read(dir.join("mimeinfo.cache"))).collect();
    let listed = caches.iter().flat_map(|cache| ids_for_mime(cache, mime));
    let ids: BTreeSet<_> = listed.chain((!default.is_empty()).then_some(default)).collect();
    let app = |id: &str| {
        let path = dirs.iter().map(|dir| dir.join(id)).find(|path| path.exists())?;
        let entry = read(path.clone());
        let name = desktop_entry_name(&entry).filter(|name| !name.is_empty())?;
        Some(ComputerApp { id: path.to_string_lossy().into_owned(), name: name.to_owned(), is_default: id == default })
    };
    ids.into_iter().filter_map(app).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn apps_come_from_every_folder_and_the_persons_own_entry_wins() {
        let folder = tempfile::tempdir().unwrap();
        let dirs = ["home", "usr"].map(|name| folder.path().join(name));
        let write = |dir: usize, name: &str, text: &str| {
            fs::create_dir_all(&dirs[dir]).unwrap();
            fs::write(dirs[dir].join(name), text).unwrap();
        };
        let entry = |name: &str| format!("[Desktop Entry]\nName={name}\n");
        write(0, "mimeinfo.cache", "[MIME Cache]\nimage/png=viewer.desktop;gone.desktop;\n");
        write(1, "mimeinfo.cache", "[MIME Cache]\nimage/png=viewer.desktop;hidden.desktop;\n");
        write(0, "viewer.desktop", &entry("My Viewer"));
        write(1, "viewer.desktop", &entry("Viewer"));
        write(1, "hidden.desktop", "[Desktop Entry]\nName=Hidden\nHidden=true\n");
        write(1, "editor.desktop", &entry("Editor"));
        let apps = apps_in(&dirs, "image/png", "editor.desktop");
        let app = |dir: usize, file: &str, name: &str, is_default| ComputerApp {
            id: dirs[dir].join(file).to_string_lossy().into_owned(),
            name: name.into(),
            is_default,
        };
        assert_eq!(apps, [app(1, "editor.desktop", "Editor", true), app(0, "viewer.desktop", "My Viewer", false)]);
        assert_eq!(apps_in(&dirs, "text/plain", ""), []);
    }
}
