//! A recording of the phone screen, on its way to the save folder. The window sends it in parts as
//! it records; each is written at once, so only a part's worth is ever in memory. It is written
//! next to where it goes, as a .part file, and takes its name when it ends. Writes are synchronous:
//! a part is small, and a recording cut short by the window closing or the app quitting is still
//! saved whole up to its last part.

use std::fs::File;
use std::io::Write;
use std::path::{Path, PathBuf};

use calm_types::bridge::RecordingExt;
use jiff::ZonedDateTime;

/// A part bigger than this is not a part of a recording.
pub const MAX_RECORD_CHUNK: usize = 64 * 1024 * 1024;

/// Where things from the phone are saved now, made if it was not there.
#[derive(Clone, Debug)]
pub struct SaveDir {
    pub dir: PathBuf,
    /// The folder as a person knows it, like `Downloads/CalmOS`.
    pub label: String,
}

pub trait RecordingHost: Send + Sync {
    fn save_folder(&self) -> SaveDir;
    /// A notice whose Show button shows `file` in its folder.
    fn notice(&self, title: &str, body: &str, file: &Path);
    fn show_in_folder(&self, file: &Path);
}

struct Open {
    file: File,
    part: PathBuf,
    target: PathBuf,
    ext: RecordingExt,
    folder: SaveDir,
    bytes: usize,
    failed: bool,
}

pub struct MirrorRecording<H> {
    host: H,
    open: Option<Open>,
    last: Option<PathBuf>,
}

/// Named like a screenshot, by when it started.
pub fn recording_name(at: &ZonedDateTime, ext: RecordingExt) -> String {
    format!("Phone screen {}.{ext}", at.strftime("%Y-%m-%d at %H.%M.%S"))
}

/// A free name in `dir`: "a.mp4", then "a (1).mp4" and so on.
fn free_path(dir: &Path, stem: &str, ext: RecordingExt) -> PathBuf {
    let taken = |path: &PathBuf| path.exists() || part_of(path).exists();
    let names = (1..).map(|n| dir.join(format!("{stem} ({n}).{ext}")));
    std::iter::once(dir.join(format!("{stem}.{ext}"))).chain(names).find(|path| !taken(path)).unwrap_or_default()
}

fn part_of(path: &Path) -> PathBuf {
    let mut part = path.as_os_str().to_owned();
    part.push(".part");
    part.into()
}

fn path_now(dir: &Path, ext: RecordingExt) -> PathBuf {
    let name = recording_name(&ZonedDateTime::now(), ext);
    free_path(dir, name.trim_end_matches(ext.as_str()).trim_end_matches('.'), ext)
}

impl<H: RecordingHost> MirrorRecording<H> {
    pub fn new(host: H) -> Self {
        Self { host, open: None, last: None }
    }

    pub fn recording(&self) -> bool {
        self.open.is_some()
    }

    /// Starts a new file; one at a time, so one left open is kept first. `false` when it can't be written.
    pub fn begin(&mut self, ext: RecordingExt) -> bool {
        self.end(true, false);
        let folder = self.host.save_folder();
        let target = path_now(&folder.dir, ext);
        let part = part_of(&target);
        self.open = File::create(&part).ok().map(|file| Open { file, part, target, ext, folder, bytes: 0, failed: false });
        self.recording()
    }

    /// One part, in order. `false` once a write has failed, so the window stops.
    pub fn chunk(&mut self, bytes: &[u8]) -> bool {
        let Some(open) = self.open.as_mut().filter(|open| !open.failed && bytes.len() <= MAX_RECORD_CHUNK) else { return false };
        open.failed = open.file.write_all(bytes).is_err();
        open.bytes += bytes.len();
        !open.failed
    }

    /// Ends the file: kept under its name when `keep` and anything was written, else deleted. The
    /// folder's name when it was kept. `tell` shows a notice, for when the window is going and
    /// can't say so itself.
    pub fn end(&mut self, keep: bool, tell: bool) -> Option<String> {
        let Open { file, part, target, ext, folder, bytes, failed } = self.open.take()?;
        drop(file);
        if !keep || failed || bytes == 0 {
            let _ = std::fs::remove_file(part);
            return None;
        }
        // Another file may have taken the name meanwhile.
        let target = if target.exists() { path_now(&folder.dir, ext) } else { target };
        std::fs::rename(part, &target).ok()?;
        if tell {
            self.host.notice("Recording saved", &format!("In {}", folder.label), &target);
        }
        self.last = Some(target);
        Some(folder.label)
    }

    /// Shows the last recording saved in its folder.
    pub fn show(&self) {
        if let Some(last) = self.last.as_ref().filter(|last| last.exists()) {
            self.host.show_in_folder(last);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::Scratch;
    use std::sync::Mutex;

    struct Fake<'a>(&'a Scratch, &'a Mutex<Vec<String>>);

    impl RecordingHost for Fake<'_> {
        fn save_folder(&self) -> SaveDir {
            SaveDir { dir: self.0.to_path_buf(), label: "Downloads/CalmOS".into() }
        }
        fn notice(&self, title: &str, body: &str, _: &Path) {
            crate::lock(self.1).push(format!("{title}: {body}"));
        }
        fn show_in_folder(&self, file: &Path) {
            crate::lock(self.1).push(file.display().to_string());
        }
    }

    fn files(dir: &Path) -> Vec<String> {
        let mut names: Vec<_> = std::fs::read_dir(dir).unwrap().map(|entry| entry.unwrap().file_name().into_string().unwrap()).collect();
        names.sort();
        names
    }

    #[test]
    fn is_named_like_a_screenshot_by_when_it_started() {
        let at = |text: &str| text.parse::<jiff::civil::DateTime>().unwrap().to_zoned_datetime(jiff::tz::TimeZone::UTC).unwrap();
        assert_eq!(recording_name(&at("2026-12-12T17:05:32"), RecordingExt::Mp4), "Phone screen 2026-12-12 at 17.05.32.mp4");
        assert_eq!(recording_name(&at("2026-01-03T09:00:07"), RecordingExt::Webm), "Phone screen 2026-01-03 at 09.00.07.webm");
    }

    #[test]
    fn is_a_part_file_until_it_ends_and_keeps_every_name_there() {
        let (dir, told) = (Scratch::new(), Mutex::default());
        let mut recording = MirrorRecording::new(Fake(&dir, &told));
        assert!(!recording.chunk(b"early"));
        assert!(recording.begin(RecordingExt::Mp4) && recording.chunk(b"one ") && recording.chunk(b"two"));
        assert!(files(&dir)[0].ends_with(".mp4.part"));
        // A second start keeps the first under its own name.
        assert!(recording.begin(RecordingExt::Mp4) && recording.chunk(b"three"));
        assert_eq!(recording.end(true, true).as_deref(), Some("Downloads/CalmOS"));
        assert_eq!(files(&dir).len(), 2);
        assert!(files(&dir).iter().all(|name| name.ends_with(".mp4")));
        recording.show();
        let told = crate::lock(&told);
        assert_eq!(told[0], "Recording saved: In Downloads/CalmOS");
        assert_eq!(std::fs::read(&told[1]).unwrap(), b"three");
    }

    #[test]
    fn leaves_nothing_when_thrown_away_or_empty_and_says_when_it_cannot_be_written() {
        let (dir, told) = (Scratch::new(), Mutex::default());
        let mut recording = MirrorRecording::new(Fake(&dir, &told));
        recording.begin(RecordingExt::Webm);
        recording.chunk(b"one");
        assert_eq!(recording.end(false, true), None);
        recording.begin(RecordingExt::Webm);
        assert_eq!(recording.end(true, true), None);
        assert!(files(&dir).is_empty() && crate::lock(&told).is_empty());
        std::fs::remove_dir_all(&*dir).unwrap();
        assert!(!recording.begin(RecordingExt::Webm));
    }

    #[test]
    fn a_taken_name_gets_a_number() {
        let dir = Scratch::new();
        dir.put("a.mp4", "");
        dir.put("a (1).mp4.part", "");
        assert_eq!(free_path(&dir, "a", RecordingExt::Mp4), dir.join("a (2).mp4"));
    }
}
