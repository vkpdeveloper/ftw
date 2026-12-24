//! Names of files, made safe and free, and what kind a file is by its name.

use std::collections::HashSet;
use std::path::{Path, PathBuf};

pub fn mime_of(name: &str) -> &'static str {
    match split_ext(name).1.to_lowercase().as_str() {
        ".jpg" | ".jpeg" => "image/jpeg",
        ".png" => "image/png",
        ".gif" => "image/gif",
        ".webp" => "image/webp",
        ".heic" => "image/heic",
        ".mp4" => "video/mp4",
        ".mov" => "video/quicktime",
        ".mp3" => "audio/mpeg",
        ".pdf" => "application/pdf",
        ".txt" => "text/plain",
        ".md" => "text/markdown",
        ".csv" => "text/csv",
        ".json" => "application/json",
        ".zip" => "application/zip",
        ".apk" => "application/vnd.android.package-archive",
        _ => "application/octet-stream",
    }
}

/// `name` as its stem and its extension with the dot. A name that only starts with a dot has none.
pub(crate) fn split_ext(name: &str) -> (&str, &str) {
    match name.rfind('.') {
        Some(at) if !name[..at].is_empty() && name != ".." => name.split_at(at),
        _ => (name, ""),
    }
}

fn no_specials(name: &str) -> String {
    let special = |c: char| matches!(c, '\\' | '/' | ':' | '*' | '?' | '"' | '<' | '>' | '|' | '\0'..='\x1f');
    name.replace(special, "_")
}

/// A name from the phone made safe as one segment of a local path.
pub fn segment(name: &str) -> String {
    match no_specials(name) {
        safe if matches!(safe.as_str(), "" | "." | "..") => "_".into(),
        safe => safe,
    }
}

/// The last part of a path, of either system.
pub(crate) fn last_part(path: &str) -> &str {
    let path = path.trim_end_matches('/');
    let path = &path[path.rfind('/').map_or(0, |at| at + 1)..];
    if cfg!(windows) { &path[path.rfind('\\').map_or(0, |at| at + 1)..] } else { path }
}

/// The name of a local file, for the phone and the lists.
pub(crate) fn name_of(path: &Path) -> String {
    path.file_name().unwrap_or_default().to_string_lossy().into_owned()
}

pub(crate) fn text_of(path: &Path) -> String {
    path.to_string_lossy().into_owned()
}

/// `path` with this added to its name.
pub(crate) fn with_suffix(path: &Path, suffix: &str) -> PathBuf {
    let mut name = path.as_os_str().to_owned();
    name.push(suffix);
    name.into()
}

/// A free name in `dir`: "photo.jpg", then "photo (1).jpg" and so on.
pub fn free_path(dir: &Path, name: &str) -> PathBuf {
    let safe = match last_part(name) {
        "" => "file".into(),
        last => segment(last),
    };
    numbered(dir, &safe, |path| path.symlink_metadata().is_ok() || with_suffix(path, ".part").exists())
}

fn numbered(dir: &Path, name: &str, taken: impl Fn(&Path) -> bool) -> PathBuf {
    let (stem, ext) = split_ext(name);
    let mut candidate = dir.join(name);
    let mut i = 1;
    while taken(&candidate) {
        candidate = dir.join(format!("{stem} ({i}){ext}"));
        i += 1;
    }
    candidate
}

/// The names one batch of files has taken so far: a file still in flight is not on disk yet.
#[derive(Default)]
pub(crate) struct Taken(HashSet<String>);

impl Taken {
    /// `dir/name`, or "name (1).ext" and so on when an earlier file of this batch already has it.
    /// `free` turns a name into the path it would get.
    pub fn claim(&mut self, dir: &Path, name: &str, free: impl Fn(&str) -> PathBuf) -> PathBuf {
        let (stem, ext) = split_ext(name);
        let mut candidate = free(name);
        let mut i = 1;
        // Lower case: two names that differ only in case are one file on macOS and Windows.
        while !self.0.insert(dir.join(&candidate).to_string_lossy().to_lowercase()) {
            candidate = free(&format!("{stem} ({i}){ext}"));
            i += 1;
        }
        candidate
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_name_is_safe_and_free() {
        let dir = tempfile::tempdir().unwrap();
        let free = |name: &str| name_of(&free_path(dir.path(), name));
        assert_eq!(free("photo.jpg"), "photo.jpg");
        std::fs::write(dir.path().join("photo.jpg"), "").unwrap();
        std::fs::write(dir.path().join("photo (1).jpg.part"), "").unwrap();
        assert_eq!(free("photo.jpg"), "photo (2).jpg");
        assert_eq!(free("a:b?.txt"), "a_b_.txt");
        assert_eq!(free("../../etc/passwd"), "passwd");
        assert_eq!((free(""), free("..")), ("file".into(), "_".into()));
        assert_eq!((segment(".."), segment("a/b"), segment("")), ("_".into(), "a_b".into(), "_".into()));
    }

    #[test]
    fn extensions_are_split_as_node_does() {
        let cases =
            [("a.tar.gz", ("a.tar", ".gz")), (".bashrc", (".bashrc", "")), ("a.", ("a", ".")), ("..", ("..", "")), ("a", ("a", ""))];
        for (name, parts) in cases {
            assert_eq!(split_ext(name), parts, "{name}");
        }
        assert_eq!((mime_of("A.JPG"), mime_of("x")), ("image/jpeg", "application/octet-stream"));
    }

    #[test]
    fn names_that_differ_only_in_case_do_not_share_a_path() {
        let mut taken = Taken::default();
        let dir = Path::new("/d");
        let names = ["a.txt", "A.txt", "a.txt"].map(|name| name_of(&taken.claim(dir, name, |name| dir.join(name))));
        assert_eq!(names, ["a.txt", "A (1).txt", "a (2).txt"]);
    }
}
