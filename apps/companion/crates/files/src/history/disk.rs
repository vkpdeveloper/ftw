//! The history's two files. Compaction writes a new base through a temp file and a rename, then starts
//! the log over; reading the log again over a newer base gives the same history, so a crash between
//! the two steps loses nothing.

use std::collections::{HashMap, HashSet};
use std::fs::{self, File, OpenOptions};
use std::io::{self, BufWriter, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{self, Sender};
use std::sync::{Arc, OnceLock};
use std::thread;
use std::time::UNIX_EPOCH;

use calm_types::Millis;
use serde::{Deserialize, Serialize};

use super::Took;

/// Compacted entries, one JSON object a line.
const BASE: &str = "base.jsonl";
/// What came since, appended.
const LOG: &str = "log.jsonl";

/// One kept notification, or one message of a conversation, as it is written to disk. The texts that
/// repeat on every line are shared.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct StoredEntry {
    pub id: String,
    /// Phone id and name.
    pub p: Arc<str>,
    #[serde(default = "no_text")]
    pub pn: Arc<str>,
    pub pkg: Arc<str>,
    #[serde(default = "no_text")]
    pub app: Arc<str>,
    /// Title, or the conversation's name.
    pub ti: String,
    /// Sender, for a message in a conversation.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub s: Option<String>,
    pub tx: String,
    /// Posted or sent, by the phone's clock.
    pub t: Millis,
    /// First seen here.
    pub f: Millis,
    /// 1 when a sign-in code in it was hidden.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub c: Option<u8>,
    /// The app's own small line beside the title.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub u: Option<String>,
    /// Later the app said it was deleted (1), or took it out of its notification (2).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub d: Option<u8>,
}

pub const DELETED: u8 = 1;
pub const REMOVED: u8 = 2;

fn no_text() -> Arc<str> {
    static NONE: OnceLock<Arc<str>> = OnceLock::new();
    NONE.get_or_init(|| "".into()).clone()
}

/// A line that is not an entry.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "op", rename_all = "lowercase")]
pub enum Op {
    Clear,
    Prune {
        before: Millis,
    },
    Forget {
        pkg: String,
    },
    /// Everything up to `n` of the log named `log` on phone `p` is kept here.
    Took {
        p: String,
        log: String,
        n: i64,
    },
}

impl Op {
    pub fn drops(&self, entry: &StoredEntry) -> bool {
        match self {
            Self::Clear => true,
            Self::Prune { before } => entry.f < *before,
            Self::Forget { pkg } => *entry.pkg == **pkg,
            Self::Took { .. } => false,
        }
    }
}

pub fn line(value: &impl Serialize) -> String {
    serde_json::to_string(value).expect("a line of plain fields")
}

/// Bytes on disk, now.
pub fn size(dir: &Path) -> u64 {
    [BASE, LOG].iter().filter_map(|name| dir.join(name).metadata().ok()).map(|meta| meta.len()).sum()
}

/// Told once a write ended, and whether it did well.
pub type Done = Box<dyn FnOnce(bool) + Send>;

/// What the files hold: the log's lines applied in order over the base.
#[derive(Default)]
pub struct Loaded {
    /// In the order they first came.
    pub entries: Vec<StoredEntry>,
    /// By phone id.
    pub taken: HashMap<String, Took>,
    /// How many lines the log has.
    pub log_lines: usize,
    /// The log is longer than the base.
    pub log_heavy: bool,
    /// The log drops entries whose texts are still in the files.
    pub drops_in_log: bool,
    /// When the base was last written; 0 when there is none.
    pub rewritten: Millis,
}

/// Reads the files, and starts the thread that writes them.
pub fn open(dir: PathBuf) -> (Loaded, Disk) {
    let _ = fs::create_dir_all(&dir);
    for name in [BASE, LOG] {
        let _ = fs::remove_file(temp(&dir, name));
    }
    let read = |name| fs::read(dir.join(name)).unwrap_or_default();
    let (base, log) = (read(BASE), read(LOG));
    let mut reader = Reader::default();
    reader.lines(&base);
    let log_lines = reader.lines(&log);
    let written = dir.join(BASE).metadata().and_then(|meta| meta.modified()).ok();
    let rewritten = written.and_then(|at| at.duration_since(UNIX_EPOCH).ok()).map_or(0, |since| since.as_millis() as Millis);
    let loaded = Loaded {
        entries: reader.entries.into_iter().flatten().collect(),
        taken: reader.taken,
        log_lines,
        log_heavy: log_lines > 0 && log.len() > base.len(),
        drops_in_log: reader.drops,
        rewritten,
    };

    // A line cut short by a crash must not run into the next one written.
    let start_line = log.last().is_some_and(|last| *last != b'\n');
    let failed = Arc::new(AtomicBool::new(false));
    let mut writer = Writer { dir, waiting: Vec::new(), start_line, failed: failed.clone() };
    let (jobs, todo) = mpsc::channel::<Job>();
    let run = move || todo.into_iter().for_each(|job| writer.work(job));
    thread::Builder::new().name("history-disk".into()).spawn(run).expect("a thread starts");
    (loaded, Disk { jobs, compact_failed: failed })
}

#[derive(Default)]
struct Reader {
    entries: Vec<Option<StoredEntry>>,
    at: HashMap<String, usize>,
    taken: HashMap<String, Took>,
    shared: HashSet<Arc<str>>,
    /// A line dropped entries.
    drops: bool,
}

impl Reader {
    /// How many lines read well. One that does not (cut short by a crash, or damaged) is skipped.
    fn lines(&mut self, text: &[u8]) -> usize {
        text.split(|byte| *byte == b'\n').filter(|line| !line.is_empty() && self.line(line)).count()
    }

    fn line(&mut self, line: &[u8]) -> bool {
        if let Ok(mut entry) = serde_json::from_slice::<StoredEntry>(line) {
            if entry.app.is_empty() {
                entry.app = entry.pkg.clone();
            }
            for text in [&mut entry.p, &mut entry.pn, &mut entry.pkg, &mut entry.app] {
                self.share(text);
            }
            // A later line for an id replaces it (a hidden code), in its first place.
            let next = self.entries.len();
            match *self.at.entry(entry.id.clone()).or_insert(next) {
                at if at == next => self.entries.push(Some(entry)),
                at => self.entries[at] = Some(entry),
            }
            return true;
        }
        match serde_json::from_slice(line) {
            Ok(Op::Took { p, log, n }) => {
                self.taken.insert(p, Took { log, n });
            }
            Ok(op) => {
                self.drops = true;
                for entry in &mut self.entries {
                    if let Some(dropped) = entry.take_if(|entry| op.drops(entry)) {
                        self.at.remove(&dropped.id);
                    }
                }
            }
            Err(_) => return false,
        }
        true
    }

    fn share(&mut self, text: &mut Arc<str>) {
        match self.shared.get(text) {
            Some(had) => *text = had.clone(),
            None => drop(self.shared.insert(text.clone())),
        }
    }
}

enum Job {
    Append(Vec<String>, Done),
    Compact { entries: Vec<Arc<StoredEntry>>, taken: Vec<Op>, done: Done },
}

/// Writes in the order asked, on its own thread, which ends with this.
pub struct Disk {
    jobs: Sender<Job>,
    compact_failed: Arc<AtomicBool>,
}

impl Disk {
    /// Lines that could not be written go with the next ones.
    pub fn append(&self, lines: Vec<String>, done: Done) {
        let _ = self.jobs.send(Job::Append(lines, done));
    }

    pub fn compact(&self, entries: Vec<Arc<StoredEntry>>, taken: Vec<Op>, done: Done) {
        let _ = self.jobs.send(Job::Compact { entries, taken, done });
    }

    /// Whether a compaction failed since this was last asked.
    pub fn take_compact_failed(&self) -> bool {
        self.compact_failed.swap(false, Ordering::Relaxed)
    }
}

struct Writer {
    dir: PathBuf,
    waiting: Vec<String>,
    /// The log ends in a line cut short: the next write starts on a new line.
    start_line: bool,
    failed: Arc<AtomicBool>,
}

impl Writer {
    fn work(&mut self, job: Job) {
        match job {
            Job::Append(mut lines, done) => {
                self.waiting.append(&mut lines);
                done(self.append().is_ok());
            }
            Job::Compact { entries, taken, done } => {
                // What waits goes to the log first: once the base is renamed in, it is in both, which reads the same.
                let compacted = self.append().and_then(|()| self.compact(&entries, &taken));
                if compacted.is_err() {
                    self.failed.store(true, Ordering::Relaxed);
                    let _ = fs::remove_file(temp(&self.dir, BASE));
                }
                done(compacted.is_ok());
            }
        }
    }

    fn append(&mut self) -> io::Result<()> {
        if self.waiting.is_empty() {
            return Ok(());
        }
        fs::create_dir_all(&self.dir)?;
        let mut file = OpenOptions::new().append(true).create(true).open(self.dir.join(LOG))?;
        let text = format!("{}{}\n", if self.start_line { "\n" } else { "" }, self.waiting.join("\n"));
        // Until it all went well, the log may end mid-line.
        self.start_line = true;
        file.write_all(text.as_bytes())?;
        file.sync_data()?;
        self.start_line = false;
        self.waiting.clear();
        Ok(())
    }

    fn compact(&mut self, entries: &[Arc<StoredEntry>], taken: &[Op]) -> io::Result<()> {
        replace(&self.dir, BASE, |file| {
            let taken = taken.iter().map(line);
            for line in taken.chain(entries.iter().map(line)) {
                writeln!(file, "{line}")?;
            }
            Ok(())
        })?;
        replace(&self.dir, LOG, |_| Ok(()))?;
        self.start_line = false;
        Ok(())
    }
}

fn temp(dir: &Path, name: &str) -> PathBuf {
    dir.join(format!("{name}.tmp"))
}

fn replace(dir: &Path, name: &str, write: impl FnOnce(&mut BufWriter<File>) -> io::Result<()>) -> io::Result<()> {
    let temp = temp(dir, name);
    let mut file = BufWriter::new(File::create(&temp)?);
    write(&mut file)?;
    file.into_inner().map_err(io::IntoInnerError::into_error)?.sync_all()?;
    fs::rename(temp, dir.join(name))
}
