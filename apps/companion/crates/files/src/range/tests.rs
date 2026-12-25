use std::sync::atomic::{AtomicBool, Ordering};

use futures_util::FutureExt;
use tokio::task::yield_now;

use super::*;

const MB: u64 = 1024 * 1024;

#[test]
fn only_ranges_a_player_sends_are_served() {
    let cases = [
        (Some("bytes=0-"), Some((0, None))),
        (Some("bytes=10225427-"), Some((10_225_427, None))),
        (Some("bytes=5000000-5000099"), Some((5_000_000, Some(5_000_099)))),
        (None, Some((0, None))),
        (Some("bytes=-500"), None),
        (Some("bytes=0-10,20-30"), None),
        (Some("bytes=50-10"), None),
        (Some("items=0-"), None),
    ];
    for (header, want) in cases {
        assert_eq!(parse_range(header), want, "{header:?}");
    }
}

fn mp4_box(kind: &str, size: u64, wide: bool) -> Vec<u8> {
    let short = if wide { 1 } else { size as u32 };
    let mut head = [&short.to_be_bytes()[..], kind.as_bytes()].concat();
    if wide {
        head.extend(size.to_be_bytes());
    }
    head
}

/// The start of a camera's file: its type, some room, then `next`.
fn mp4_head(next: &[u8], size: usize) -> Vec<u8> {
    let mut head = mp4_box("ftyp", 24, false);
    head.resize(24, 0);
    head.extend(mp4_box("free", 8, false));
    head.extend(next);
    head.resize(size, 0);
    head
}

#[test]
fn a_cameras_video_says_where_its_index_is() {
    let big = 3_000_000_000;
    let cases = [
        (mp4_head(&mp4_box("mdat", big, true), 100), big + 500_032, Some(Mp4Index::At(big + 32))),
        (mp4_head(&mp4_box("mdat", 1000, false), 100), 2032, Some(Mp4Index::At(1032))),
        (mp4_head(&mp4_box("moov", 1000, false), 100), 2032, Some(Mp4Index::Front)),
        // Not over yet, not an MP4, or nothing after the media.
        (mp4_head(&[], 40), 2032, None),
        (vec![7; 100], 2032, None),
        (mp4_head(&mp4_box("mdat", 2000, false), 100), 2032, None),
    ];
    for (nth, (head, size, want)) in cases.into_iter().enumerate() {
        assert_eq!(mp4_index(&head, size), want, "{nth}");
    }
}

type Sink = (Box<dyn FnMut(Bytes) + Send>, Option<Box<dyn FnOnce(bool) + Send>>);

/// A part the phone was asked for, whose bytes come when the test says so.
struct Part {
    offset: u64,
    length: u64,
    bytes: Mutex<Bytes>,
    sink: Mutex<Option<Sink>>,
    cancelled: AtomicBool,
}

impl Feed for Part {
    fn take(&self, data: Box<dyn FnMut(Bytes) + Send>, end: Box<dyn FnOnce(bool) + Send>) {
        *lock(&self.sink) = Some((data, Some(end)));
    }

    fn cancel(&self) {
        self.cancelled.store(true, Ordering::Relaxed);
    }
}

impl Part {
    fn cancelled(&self) -> bool {
        self.cancelled.load(Ordering::Relaxed)
    }

    fn send(&self, count: u64) {
        let (chunk, over) = {
            let mut bytes = lock(&self.bytes);
            let count = bytes.len().min(count as usize);
            (bytes.split_to(count), bytes.is_empty())
        };
        if self.cancelled() {
            return;
        }
        (lock(&self.sink).as_mut().unwrap().0)(chunk);
        if over {
            self.end(true);
        }
    }

    fn send_all(&self) {
        self.send(u64::MAX >> 1);
    }

    fn end(&self, ok: bool) {
        let end = lock(&self.sink).as_mut().unwrap().1.take();
        end.unwrap()(ok);
    }
}

/// A phone with one file.
#[derive(Clone)]
struct Phone {
    content: Bytes,
    asked: Arc<Mutex<Vec<Arc<Part>>>>,
    modified: Arc<Mutex<i64>>,
    gone: Arc<AtomicBool>,
}

impl Phone {
    fn new(content: Vec<u8>) -> Self {
        Self { content: content.into(), asked: Arc::default(), modified: Arc::default(), gone: Arc::default() }
    }

    fn ask(&self) -> AskPart {
        let phone = self.clone();
        Arc::new(move |offset, length| {
            let phone = phone.clone();
            Box::pin(async move {
                if phone.gone.load(Ordering::Relaxed) {
                    return Err("That file is gone".into());
                }
                let bytes = Mutex::new(phone.content.slice(offset as usize..(offset + length).min(phone.size()) as usize));
                let part = Arc::new(Part { offset, length, bytes, sink: Mutex::default(), cancelled: AtomicBool::new(false) });
                lock(&phone.asked).push(part.clone());
                let modified = Some(*lock(&phone.modified));
                let (size, mime) = (phone.size(), "video/mp4".into());
                // The first is asked for before the size is known.
                let length = length.min(size - offset);
                Ok(PartReply { size, mime, modified, offset: Some(offset), length: Some(length), feed: part })
            })
        })
    }

    fn size(&self) -> u64 {
        self.content.len() as u64
    }

    fn part(&self, nth: usize) -> Arc<Part> {
        lock(&self.asked)[nth].clone()
    }

    /// Offset and length of each part asked for so far.
    async fn ranges(&self) -> Vec<(u64, u64)> {
        settle().await;
        lock(&self.asked).iter().map(|part| (part.offset, part.length)).collect()
    }
}

/// Lets every task do what it can.
async fn settle() {
    for _ in 0..20 {
        yield_now().await;
    }
}

fn numbered(size: u64) -> Vec<u8> {
    (0..size).map(|at| (at % 251) as u8).collect()
}

async fn open(file: &StreamedFile, first: u64) -> Body {
    match file.read(first, None).await {
        Ok(Reading::Body(body)) => body,
        Ok(Reading::PastEnd) => panic!("past the end"),
        Err(error) => panic!("{error}"),
    }
}

async fn read_all(mut body: Body) -> Result<Vec<u8>, String> {
    let mut all = Vec::new();
    while let Some(chunk) = body.next().await? {
        all.extend_from_slice(&chunk);
    }
    Ok(all)
}

#[tokio::test]
async fn a_file_is_read_a_part_at_a_time_the_next_asked_for_before_the_one_before_is_all_here() {
    let phone = Phone::new(numbered(5 * MB));
    let file = StreamedFile::with(phone.ask(), 2 * MB, KEEP);
    let body = open(&file, 0).await;
    assert_eq!((body.last(), file.mime().as_str()), (5 * MB - 1, "video/mp4"));
    let all = tokio::spawn(read_all(body));
    assert_eq!(phone.ranges().await, [(0, 2 * MB)]);
    phone.part(0).send(2 * MB - ASK_AHEAD - 1);
    assert_eq!(phone.ranges().await.len(), 1);
    phone.part(0).send(1);
    assert_eq!(phone.ranges().await[1..], [(2 * MB, 2 * MB)]);
    phone.part(0).send_all();
    phone.part(1).send_all();
    assert_eq!(phone.ranges().await[2..], [(4 * MB, MB)]);
    phone.part(2).send_all();
    assert!(all.await.unwrap().unwrap() == phone.content);
    assert_eq!(phone.ranges().await.len(), 3);
}

#[tokio::test]
async fn an_index_at_the_end_is_asked_for_at_once_while_the_first_bytes_keep_coming() {
    let media = 6 * MB;
    let mut content = numbered(media + 300_000);
    // The type and the room are 32 bytes.
    content[..48].copy_from_slice(&mp4_head(&mp4_box("mdat", media - 32, false), 48));
    let phone = Phone::new(content);
    let file = StreamedFile::with(phone.ask(), 4 * MB, KEEP);
    let mut start = open(&file, 0).await;
    settle().await;
    phone.part(0).send(60_000);
    start.next().await.unwrap();
    // From the start of the player's block the index begins in.
    let block = media / 32_768 * 32_768;
    assert_eq!(phone.ranges().await, [(0, 4 * MB), (block, phone.size() - block)]);
    // The player hops to the index, then back: nothing is stopped or asked for twice.
    drop(start);
    let index = open(&file, block).await;
    phone.part(1).send_all();
    assert!(read_all(index).await.unwrap() == phone.content[block as usize..]);
    let mut back = open(&file, 32_768).await;
    assert_eq!(back.next().await.unwrap().unwrap().len(), 60_000 - 32_768);
    assert_eq!(phone.ranges().await.len(), 2);
    assert!(!phone.part(0).cancelled() && !phone.part(1).cancelled());
}

#[tokio::test]
async fn a_jump_stops_what_is_on_its_way_and_a_jump_back_is_served_from_memory() {
    let phone = Phone::new(numbered(40 * MB));
    let file = StreamedFile::with(phone.ask(), 8 * MB, KEEP);
    let mut first = open(&file, 0).await;
    settle().await;
    phone.part(0).send(MB);
    first.next().await.unwrap();
    drop(first);
    let mut second = open(&file, 20 * MB).await;
    assert!(second.next().now_or_never().is_none());
    assert_eq!(phone.ranges().await[1..], [(20 * MB, 8 * MB)]);
    assert!(phone.part(0).cancelled());
    phone.part(1).send(MB);
    second.next().await.unwrap();
    drop(second);
    assert!(phone.part(1).cancelled());
    let mut third = open(&file, 0).await;
    assert_eq!(third.next().await.unwrap().unwrap().len() as u64, MB);
}

#[tokio::test]
async fn a_part_that_breaks_off_is_asked_for_again_from_where_it_did() {
    let phone = Phone::new(numbered(MB));
    let file = StreamedFile::new(phone.ask());
    let all = tokio::spawn(read_all(open(&file, 0).await));
    settle().await;
    phone.part(0).send(1000);
    phone.part(0).end(false);
    assert_eq!(phone.ranges().await[1].0, 1000);
    phone.part(1).send_all();
    assert!(all.await.unwrap().unwrap() == phone.content);
}

#[tokio::test]
async fn a_file_that_went_away_or_changed_ends_the_read_and_asking_again_fails_at_once() {
    let gone = |phone: &Phone| phone.gone.store(true, Ordering::Relaxed);
    let changed = |phone: &Phone| *lock(&phone.modified) = 2;
    for happens in [&gone as &dyn Fn(&Phone), &changed] {
        let phone = Phone::new(numbered(MB));
        let file = StreamedFile::new(phone.ask());
        let all = tokio::spawn(read_all(open(&file, 0).await));
        settle().await;
        phone.part(0).send(1000);
        happens(&phone);
        phone.part(0).end(false);
        assert!(all.await.unwrap().is_err());
        let asked = phone.ranges().await.len();
        assert!(file.read(0, None).await.is_err());
        assert_eq!(phone.ranges().await.len(), asked);
    }
}

#[tokio::test]
async fn past_the_end_there_is_nothing_and_a_missing_file_fails() {
    let phone = Phone::new(numbered(MB));
    let file = StreamedFile::new(phone.ask());
    drop(open(&file, 0).await);
    assert!(matches!(file.read(MB, None).await, Ok(Reading::PastEnd)));

    phone.gone.store(true, Ordering::Relaxed);
    let file = StreamedFile::new(phone.ask());
    // A first read from further on, as past the end, leaves the file to the next one.
    assert!(file.read(2 * MB, None).await.is_err());
    assert_eq!(file.failed(), None);
    assert_eq!(file.read(0, None).await.err().as_deref(), Some("That file is gone"));
}

#[tokio::test]
async fn only_so_many_bytes_stay_in_memory_those_nearest_the_player() {
    let phone = Phone::new(numbered(12 * MB));
    let file = StreamedFile::with(phone.ask(), MB, 4 * MB);
    let all = tokio::spawn(read_all(open(&file, 0).await));
    for nth in 0..12 {
        settle().await;
        phone.part(nth).send_all();
    }
    all.await.unwrap().unwrap();
    let mut late = open(&file, 11 * MB).await;
    assert_eq!(late.next().await.unwrap().unwrap().len() as u64, MB);
    assert_eq!(phone.ranges().await.len(), 12);
    let mut early = open(&file, 0).await;
    assert!(early.next().now_or_never().is_none());
    assert_eq!(phone.ranges().await.len(), 13);
}

#[tokio::test(start_paused = true)]
async fn another_file_lets_go_of_the_one_before_and_a_failed_one_is_asked_for_afresh_after_a_while() {
    let files = StreamedFiles::keeping(Duration::from_secs(1000), Duration::from_secs(5));
    let same = |a: &StreamedFile, b: &StreamedFile| Arc::ptr_eq(&a.0, &b.0);
    let (a, b) = (Phone::new(numbered(MB)), Phone::new(numbered(MB)));
    let first = files.get("a", || a.ask());
    drop(open(&first, 0).await);
    assert!(same(&files.get("a", || a.ask()), &first));
    files.get("b", || b.ask());
    assert!(first.failed().is_some());

    let gone = Phone::new(numbered(MB));
    gone.gone.store(true, Ordering::Relaxed);
    let failed = files.get("c", || gone.ask());
    assert!(failed.read(0, None).await.is_err());
    assert!(same(&files.get("c", || gone.ask()), &failed));
    sleep(Duration::from_secs(6)).await;
    assert!(!same(&files.get("c", || gone.ask()), &failed));
}

#[tokio::test]
async fn the_start_of_a_file_comes_on_its_own() {
    let phone = Phone::new(numbered(MB));
    let start = |phone: &Phone| {
        let ask = phone.ask();
        tokio::spawn(async move { first_part(&ask, 1000).await })
    };
    let whole = start(&phone);
    settle().await;
    phone.part(0).send_all();
    assert!(whole.await.unwrap().unwrap() == phone.content[..1000]);
    let cut = start(&phone);
    settle().await;
    phone.part(1).send(10);
    phone.part(1).end(false);
    assert!(cut.await.unwrap().is_err());
}
