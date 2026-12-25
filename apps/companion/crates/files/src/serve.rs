//! Phone videos and files over HTTP on loopback, for a player that takes an address: a file that is
//! here from disk, any other straight off the phone, in the ranges the player asks for.
//!
//! The address of an item has a random part, so another program on this computer can't guess it.

use std::collections::HashMap;
use std::io;
use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_core::Peer;
use calm_types::bridge::{ItemText, PhoneItem};
use calm_types::protocol::Feature;
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::task::AbortHandle;
use tokio::time::timeout;

use crate::items::{FetchOptions, ItemCache, TEXT_LIMIT, item_key, item_name, text_start};
use crate::names::{mime_of, name_of};
use crate::range::{PeerSource, Reading, StreamedFiles, first_part, parse_range, phone_parts};
use crate::{lock, random_hex};

/// A player that connects and says nothing is let go.
const HEAD_WAIT: Duration = Duration::from_secs(10);
const MAX_HEAD: usize = 16 * 1024;
const DISK_BLOCK: usize = 256 * 1024;

/// Serves items until dropped. Shared: a clone is the same server.
#[derive(Clone)]
pub struct ItemServer(Arc<Running>);

struct Running {
    port: u16,
    shelf: Arc<Shelf>,
    accepting: AbortHandle,
}

impl Drop for Running {
    fn drop(&mut self) {
        self.accepting.abort();
    }
}

struct Shelf {
    items: ItemCache,
    streamed: StreamedFiles,
    /// By the random part of its address.
    served: Mutex<HashMap<String, Arc<Served>>>,
}

struct Served {
    /// Its phone and what it is there.
    key: String,
    item: PhoneItem,
    peer: PeerSource,
}

impl ItemServer {
    pub async fn start(items: ItemCache) -> io::Result<Self> {
        let listener = TcpListener::bind("127.0.0.1:0").await?;
        let port = listener.local_addr()?.port();
        let shelf = Arc::new(Shelf { items, streamed: StreamedFiles::new(), served: Mutex::default() });
        let serving = shelf.clone();
        let accept = async move {
            loop {
                match listener.accept().await {
                    Ok((socket, _)) => {
                        let _ = socket.set_nodelay(true);
                        tokio::spawn(answer_all(socket, serving.clone()));
                    }
                    // Out of file handles, say: it may pass.
                    Err(_) => tokio::time::sleep(Duration::from_millis(100)).await,
                }
            }
        };
        Ok(Self(Arc::new(Running { port, shelf, accepting: tokio::spawn(accept).abort_handle() })))
    }

    /// The address of a video or file of phone `phone_id`, which `peer` gives the connection to.
    /// An older phone sends a file only whole, so its video plays once all of it is here. `None`
    /// when the phone is away or could not send it.
    pub async fn address(&self, item: &PhoneItem, phone_id: &str, peer: PeerSource) -> Option<String> {
        let shelf = &self.0.shelf;
        if shelf.items.get(item).is_none() {
            let now = peer()?;
            if !sends_parts(&now, item) {
                shelf.items.fetch(&now, item, FetchOptions { phone: phone_id.into(), ..Default::default() }).await?;
            }
        }
        Some(self.shelve(item, format!("{phone_id}:{}", item_key(item)), peer))
    }

    fn shelve(&self, item: &PhoneItem, key: String, peer: PeerSource) -> String {
        let mut served = lock(&self.0.shelf.served);
        let known = served.iter().find(|(_, served)| served.key == key).map(|(token, _)| token.clone());
        let token = known.unwrap_or_else(random_hex::<16>);
        served.insert(token.clone(), Arc::new(Served { key, item: item.clone(), peer }));
        // The extension helps a player that goes by it.
        let extension = crate::names::split_ext(item_name(item)).1;
        let extension = if extension.bytes().skip(1).all(|b| b.is_ascii_alphanumeric()) { extension } else { "" };
        format!("http://127.0.0.1:{}/{token}/item{extension}", self.0.port)
    }
}

/// Whether the phone sends parts of this, so a video plays straight off it. Photos always did.
fn sends_parts(peer: &Peer, item: &PhoneItem) -> bool {
    !matches!(item, PhoneItem::File(_)) || peer.has_feature(Feature::FilesRange)
}

/// The start of a phone text file, for the viewer. Of a long one only that comes over.
pub async fn item_text(items: &ItemCache, peer: &Peer, item: &PhoneItem, phone_id: &str) -> Option<ItemText> {
    if let PhoneItem::File(entry) = item
        && entry.size > TEXT_LIMIT
        && sends_parts(peer, item)
        && items.get(item).is_none()
    {
        items.stop_ahead(item);
        let peer = peer.clone();
        let start = first_part(&phone_parts(item, Arc::new(move || Some(peer.clone()))), TEXT_LIMIT).await.ok()?;
        return Some(ItemText { text: String::from_utf8_lossy(&start).into_owned(), cut: true });
    }
    let file = match items.get(item) {
        Some(file) => file,
        None => items.fetch(peer, item, FetchOptions { phone: phone_id.into(), ..Default::default() }).await?,
    };
    text_start(&file).await.ok()
}

/// What a player asked for.
#[derive(Debug, PartialEq, Eq)]
struct Asked {
    /// HEAD: only what it would get.
    head: bool,
    token: String,
    range: Option<String>,
    keep_alive: bool,
}

/// Reads the request line and headers; `None` for anything a player does not send.
fn parse_head(head: &str) -> Option<Asked> {
    let mut lines = head.split("\r\n");
    let mut first = lines.next()?.split(' ');
    let head = match first.next()? {
        "GET" => false,
        "HEAD" => true,
        _ => return None,
    };
    let token = first.next()?.strip_prefix('/')?.split('/').next()?.to_owned();
    let mut asked = Asked { head, token, range: None, keep_alive: first.next()? == "HTTP/1.1" };
    for (name, value) in lines.filter_map(|line| line.split_once(':')) {
        if name.eq_ignore_ascii_case("range") {
            asked.range = Some(value.trim().to_owned());
        } else if name.eq_ignore_ascii_case("connection") {
            asked.keep_alive = !value.trim().eq_ignore_ascii_case("close") && asked.keep_alive;
        }
    }
    Some(asked)
}

async fn answer_all(mut socket: TcpStream, shelf: Arc<Shelf>) {
    let mut read = Vec::new();
    while let Ok(Some(head)) = timeout(HEAD_WAIT, next_head(&mut socket, &mut read)).await {
        let Some(asked) = parse_head(&head) else {
            let _ = plain(&mut socket, "400 Bad Request", "").await;
            return;
        };
        if answer(&mut socket, &shelf, &asked).await.is_err() || !asked.keep_alive {
            return;
        }
    }
}

/// The next request's head, without its blank line. `read` keeps what came after it.
async fn next_head(socket: &mut TcpStream, read: &mut Vec<u8>) -> Option<String> {
    loop {
        if let Some(end) = read.windows(4).position(|four| four == b"\r\n\r\n") {
            let rest = read.split_off(end + 4);
            let mut head = std::mem::replace(read, rest);
            head.truncate(end);
            return String::from_utf8(head).ok();
        }
        if read.len() > MAX_HEAD || socket.read_buf(read).await.ok()? == 0 {
            return None;
        }
    }
}

async fn plain(socket: &mut TcpStream, status: &str, extra: &str) -> io::Result<()> {
    socket.write_all(format!("HTTP/1.1 {status}\r\n{extra}content-length: 0\r\n\r\n").as_bytes()).await
}

async fn answer(socket: &mut TcpStream, shelf: &Shelf, asked: &Asked) -> io::Result<()> {
    let served = lock(&shelf.served).get(&asked.token).cloned();
    let Some(served) = served else { return plain(socket, "404 Not Found", "").await };
    let Some((first, last)) = parse_range(asked.range.as_deref()) else {
        return plain(socket, "416 Range Not Satisfiable", "").await;
    };
    if let Some(cached) = shelf.items.get(&served.item) {
        return from_disk(socket, asked, &cached, first, last).await;
    }
    // The hover prefetch would only take bandwidth from the player now.
    shelf.items.stop_ahead(&served.item);
    let file = shelf.streamed.get(&served.key, || phone_parts(&served.item, served.peer.clone()));
    let mut body = match file.read(first, last).await {
        Ok(Reading::Body(body)) => body,
        Ok(Reading::PastEnd) => return past_end(socket, file.size().unwrap_or(0)).await,
        Err(_) => return plain(socket, "404 Not Found", "").await,
    };
    let mime = match file.mime() {
        mime if mime.is_empty() || mime.contains(['\r', '\n']) => mime_of(item_name(&served.item)).to_owned(),
        mime => mime,
    };
    start(socket, asked, first, body.last(), file.size().unwrap_or(0), &mime).await?;
    if asked.head {
        return Ok(());
    }
    let (mut from_player, mut to_player) = socket.split();
    let mut early = [0; 1];
    loop {
        let chunk = tokio::select! {
            chunk = body.next() => chunk.map_err(io::Error::other)?,
            // The player moved on (a jump, or the viewer closed) while the phone is still sending:
            // what it does not read any more stops at once. Nothing else is asked before the end.
            _ = from_player.peek(&mut early) => return Err(io::ErrorKind::ConnectionAborted.into()),
        };
        let Some(chunk) = chunk else { return Ok(()) };
        to_player.write_all(&chunk).await?;
    }
}

async fn past_end(socket: &mut TcpStream, size: u64) -> io::Result<()> {
    plain(socket, "416 Range Not Satisfiable", &format!("content-range: bytes */{size}\r\n")).await
}

/// The head of an answer with bytes `first` to `last` of a file.
async fn start(socket: &mut TcpStream, asked: &Asked, first: u64, last: u64, size: u64, mime: &str) -> io::Result<()> {
    let (status, range) = match asked.range {
        Some(_) => ("206 Partial Content", format!("content-range: bytes {first}-{last}/{size}\r\n")),
        None => ("200 OK", String::new()),
    };
    let length = last + 1 - first;
    let head = format!(
        "HTTP/1.1 {status}\r\ncontent-type: {mime}\r\ncontent-length: {length}\r\n{range}accept-ranges: bytes\r\ncache-control: no-store\r\n\r\n"
    );
    socket.write_all(head.as_bytes()).await
}

async fn from_disk(socket: &mut TcpStream, asked: &Asked, path: &Path, first: u64, last: Option<u64>) -> io::Result<()> {
    let Ok(mut file) = tokio::fs::File::open(path).await else { return plain(socket, "404 Not Found", "").await };
    let size = file.metadata().await?.len();
    if first >= size {
        return past_end(socket, size).await;
    }
    let last = last.unwrap_or(u64::MAX).min(size - 1);
    start(socket, asked, first, last, size, mime_of(&name_of(path))).await?;
    if asked.head {
        return Ok(());
    }
    file.set_max_buf_size(DISK_BLOCK);
    file.seek(io::SeekFrom::Start(first)).await?;
    let mut block = vec![0; DISK_BLOCK];
    let mut left = last + 1 - first;
    while left > 0 {
        let room = block.len().min(usize::try_from(left).unwrap_or(usize::MAX));
        let got = file.read(&mut block[..room]).await?;
        if got == 0 {
            return Err(io::ErrorKind::UnexpectedEof.into());
        }
        socket.write_all(&block[..got]).await?;
        left -= got as u64;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use calm_core::Refused;
    use calm_core::testing::FakePhone;
    use calm_types::protocol::PhoneEntry;
    use serde_json::json;

    use super::*;
    use crate::testing::connected;

    #[test]
    fn a_players_head_is_read_and_others_refused() {
        let asked =
            |range: Option<&str>, head, keep_alive| Asked { head, token: "abc".into(), range: range.map(str::to_owned), keep_alive };
        let cases = [
            ("GET /abc/item.mp4 HTTP/1.1\r\nHost: x\r\nRange: bytes=0-", Some(asked(Some("bytes=0-"), false, true))),
            ("HEAD /abc/item HTTP/1.1\r\nconnection: Close", Some(asked(None, true, false))),
            ("GET /abc HTTP/1.0", Some(asked(None, false, false))),
            ("POST /abc HTTP/1.1", None),
            ("GET http://other/ HTTP/1.1", None),
        ];
        for (head, want) in cases {
            assert_eq!(parse_head(head), want, "{head}");
        }
    }

    fn content() -> Vec<u8> {
        (0..700_000_u32).map(|at| (at % 251) as u8).collect()
    }

    fn video() -> PhoneItem {
        let entry = json!({ "path": "/v.mp4", "name": "v.mp4", "dir": false, "size": 700_000, "modified": 5 });
        PhoneItem::File(serde_json::from_value::<PhoneEntry>(entry).unwrap())
    }

    /// Sends the part it is asked for, or all of the file.
    fn serves(phone: &FakePhone) {
        phone.on_file("files.get", |request| {
            let content = content();
            let Some(offset) = request.int("offset") else {
                return Ok((json!({ "size": content.len(), "mime": "video/mp4", "name": "v.mp4" }), content));
            };
            let part = content.get(offset as usize..).ok_or(Refused { code: "not_found".into(), msg: "past the end".into() })?;
            let part = &part[..part.len().min(request.int("length").unwrap() as usize)];
            let reply = json!({ "name": "v.mp4", "size": content.len(), "mime": "video/mp4", "modified": 5, "offset": offset, "length": part.len() });
            Ok((reply, part.to_vec()))
        });
    }

    async fn ask(player: &mut TcpStream, path: &str, range: &str) -> (String, Vec<u8>) {
        player.write_all(format!("GET /{path} HTTP/1.1\r\nRange: bytes={range}\r\n\r\n").as_bytes()).await.unwrap();
        let mut read = Vec::new();
        let head = next_head(player, &mut read).await.unwrap().to_lowercase();
        let length = head.split("content-length: ").nth(1).unwrap().lines().next().unwrap().parse().unwrap();
        while read.len() < length {
            assert!(player.read_buf(&mut read).await.unwrap() > 0, "cut off");
        }
        (head, read)
    }

    async fn setup(features: &[&str]) -> (tempfile::TempDir, FakePhone, Peer, ItemServer) {
        let (phone, peer) = connected(features).await;
        serves(&phone);
        let dir = tempfile::tempdir().unwrap();
        let server = ItemServer::start(ItemCache::in_dir(dir.path().into())).await.unwrap();
        (dir, phone, peer, server)
    }

    #[tokio::test]
    async fn a_player_reads_a_video_straight_off_the_phone_in_its_ranges() {
        let (_dir, phone, peer, server) = setup(&["phonefiles", "filesRange"]).await;
        let source: PeerSource = Arc::new(move || Some(peer.clone()));
        let address = server.address(&video(), "p1", source.clone()).await.unwrap();
        // The same video keeps its address.
        assert_eq!(server.address(&video(), "p1", source).await.unwrap(), address);
        assert_eq!(phone.waiting("files.get"), 0);
        let (host, path) = address.strip_prefix("http://").unwrap().split_once('/').unwrap();
        assert!(path.ends_with("/item.mp4"), "{path}");
        let mut player = TcpStream::connect(host).await.unwrap();
        let content = content();
        let (head, bytes) = ask(&mut player, path, "0-").await;
        assert!(head.starts_with("http/1.1 206 ") && head.contains("content-range: bytes 0-699999/700000\r\n"), "{head}");
        assert!(head.contains("content-type: video/mp4\r\n") && bytes == content);
        // On the same connection.
        let (head, bytes) = ask(&mut player, path, "500000-500099").await;
        assert!(head.contains("content-range: bytes 500000-500099/700000\r\n") && bytes == content[500_000..500_100]);
        assert!(ask(&mut player, path, "700000-").await.0.starts_with("http/1.1 416 "));
        assert!(ask(&mut player, "guess/item.mp4", "0-").await.0.starts_with("http/1.1 404 "));
    }

    #[tokio::test]
    async fn an_older_phones_video_comes_whole_and_then_plays_from_disk() {
        let (_dir, phone, peer, server) = setup(&["phonefiles"]).await;
        let address = server.address(&video(), "p1", Arc::new(move || Some(peer.clone()))).await.unwrap();
        phone.hang_up();
        let (host, path) = address.strip_prefix("http://").unwrap().split_once('/').unwrap();
        let mut player = TcpStream::connect(host).await.unwrap();
        let (head, bytes) = ask(&mut player, path, "699990-").await;
        assert!(head.contains("content-range: bytes 699990-699999/700000\r\n") && bytes == content()[699_990..]);
    }
}
