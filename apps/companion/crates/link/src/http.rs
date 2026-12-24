//! Just enough HTTP/1.1 for three small talks: Tailscale's LocalAPI, the relay's sign-in, and the
//! browser coming back from it.

use std::io;
use std::time::Duration;

use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::time::timeout;

const MOST_HEAD: usize = 64 * 1024;

pub(crate) trait Transport: AsyncRead + AsyncWrite + Unpin + Send {}
impl<T: AsyncRead + AsyncWrite + Unpin + Send> Transport for T {}

pub(crate) struct Request<'a> {
    method: &'a str,
    host: &'a str,
    path: &'a str,
    headers: Vec<(&'a str, String)>,
    body: Vec<u8>,
}

impl<'a> Request<'a> {
    pub fn get(host: &'a str, path: &'a str) -> Self {
        Self { method: "GET", host, path, headers: Vec::new(), body: Vec::new() }
    }

    pub fn post(host: &'a str, path: &'a str, body: Vec<u8>) -> Self {
        Self { method: "POST", body, ..Self::get(host, path) }
    }

    pub fn header(mut self, name: &'a str, value: impl Into<String>) -> Self {
        self.headers.push((name, value.into()));
        self
    }

    fn head(&self) -> String {
        let mut head = format!("{} {} HTTP/1.1\r\nHost: {}\r\nConnection: close\r\n", self.method, self.path, self.host);
        for (name, value) in &self.headers {
            head.push_str(&format!("{name}: {value}\r\n"));
        }
        if self.method == "POST" {
            head.push_str(&format!("Content-Length: {}\r\n", self.body.len()));
        }
        head + "\r\n"
    }
}

/// The first line and the header fields of a message, and how many of the bytes they were.
pub(crate) struct Head {
    pub first: String,
    fields: Vec<(String, String)>,
}

impl Head {
    pub fn field(&self, name: &str) -> Option<&str> {
        self.fields.iter().find(|(field, _)| field.eq_ignore_ascii_case(name)).map(|(_, value)| value.as_str())
    }

    fn parse(bytes: &[u8]) -> io::Result<Self> {
        let text = str::from_utf8(bytes).map_err(|_| odd("not text"))?;
        let mut lines = text.split("\r\n");
        let first = lines.next().unwrap_or_default().to_owned();
        let fields = lines.filter_map(|line| line.split_once(':')).map(|(name, value)| (name.trim().into(), value.trim().into()));
        Ok(Self { first, fields: fields.collect() })
    }
}

pub(crate) struct Answer {
    pub status: u16,
    pub head: Head,
    pub body: Vec<u8>,
}

fn odd(what: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, format!("not HTTP: {what}"))
}

/// Bytes read past what was asked for wait here.
struct Reader<S> {
    stream: S,
    held: Vec<u8>,
}

impl<S: AsyncRead + Unpin> Reader<S> {
    async fn more(&mut self) -> io::Result<()> {
        match self.stream.read_buf(&mut self.held).await? {
            0 => Err(io::ErrorKind::UnexpectedEof.into()),
            _ => Ok(()),
        }
    }

    /// What comes before `end`, which is dropped.
    async fn until(&mut self, end: &[u8], most: usize) -> io::Result<Vec<u8>> {
        loop {
            if let Some(at) = self.held.windows(end.len()).position(|window| window == end) {
                let mut before: Vec<u8> = self.held.drain(..at + end.len()).collect();
                before.truncate(at);
                return Ok(before);
            }
            if self.held.len() > most {
                return Err(odd("too long"));
            }
            self.more().await?;
        }
    }

    async fn exactly(&mut self, size: usize) -> io::Result<Vec<u8>> {
        while self.held.len() < size {
            self.more().await?;
        }
        Ok(self.held.drain(..size).collect())
    }

    async fn chunked(&mut self, most: usize) -> io::Result<Vec<u8>> {
        let mut body = Vec::new();
        loop {
            let line = self.until(b"\r\n", MOST_HEAD).await?;
            let size = str::from_utf8(&line).ok().and_then(|line| usize::from_str_radix(line.split(';').next()?.trim(), 16).ok());
            let size = size.filter(|size| size.saturating_add(body.len()) <= most).ok_or_else(|| odd("chunk"))?;
            if size == 0 {
                return Ok(body);
            }
            body.extend(self.exactly(size).await?);
            self.exactly(2).await?;
        }
    }

    async fn rest(&mut self, most: usize) -> io::Result<Vec<u8>> {
        while self.held.len() <= most {
            match self.more().await {
                Ok(()) => {}
                // A server that does not say how long its body is ends it by closing, over TLS
                // sometimes without a goodbye.
                Err(error) if error.kind() == io::ErrorKind::UnexpectedEof => return Ok(std::mem::take(&mut self.held)),
                Err(error) => return Err(error),
            }
        }
        Err(odd("too long"))
    }
}

/// Sends `request` and reads the whole answer, with a body of at most `most` bytes.
pub(crate) async fn exchange(mut stream: impl Transport, request: Request<'_>, most: usize) -> io::Result<Answer> {
    stream.write_all(&[request.head().as_bytes(), &request.body].concat()).await?;
    stream.flush().await?;
    let mut reader = Reader { stream, held: Vec::new() };
    let head = Head::parse(&reader.until(b"\r\n\r\n", MOST_HEAD).await?)?;
    let status = head.first.strip_prefix("HTTP/1.").and_then(|rest| rest.split(' ').nth(1)?.parse().ok()).ok_or_else(|| odd("status"))?;
    let chunked = head.field("transfer-encoding").is_some_and(|coding| coding.eq_ignore_ascii_case("chunked"));
    let length = head.field("content-length").map(|length| length.parse::<usize>().map_err(|_| odd("length"))).transpose()?;
    let body = match length {
        _ if matches!(status, 204 | 304) => Vec::new(),
        _ if chunked => reader.chunked(most).await?,
        Some(length) if length > most => return Err(odd("too long")),
        Some(length) => reader.exactly(length).await?,
        None => reader.rest(most).await?,
    };
    Ok(Answer { status, head, body })
}

/// The method and target of a request that came in; its body, if any, is not read.
pub(crate) async fn read_request(stream: impl AsyncRead + Unpin) -> Option<(String, String)> {
    let mut reader = Reader { stream, held: Vec::new() };
    let head = timeout(Duration::from_secs(10), reader.until(b"\r\n\r\n", MOST_HEAD)).await.ok()?.ok()?;
    let head = Head::parse(&head).ok()?;
    let mut words = head.first.split(' ');
    Some((words.next()?.into(), words.next()?.into()))
}

pub(crate) async fn respond(mut stream: impl AsyncWrite + Unpin, status: &str, headers: &str, body: &str) -> io::Result<()> {
    let length = body.len();
    let text = format!("HTTP/1.1 {status}\r\nContent-Length: {length}\r\nConnection: close\r\n{headers}\r\n{body}");
    stream.write_all(text.as_bytes()).await?;
    stream.shutdown().await
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn bodies_are_read_however_the_server_ends_them() {
        for (answer, status, body) in [
            ("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello and more", 200, Some("hello")),
            ("HTTP/1.1 200 OK\r\ntransfer-encoding: chunked\r\n\r\n3\r\nhel\r\n2;x=1\r\nlo\r\n0\r\n\r\n", 200, Some("hello")),
            ("HTTP/1.0 200 OK\r\n\r\nhello", 200, Some("hello")),
            ("HTTP/1.1 302 Found\r\nLocation: https://a.example/\r\nContent-Length: 0\r\n\r\n", 302, Some("")),
            ("HTTP/1.1 200 OK\r\nContent-Length: 50\r\n\r\ncut", 0, None),
            ("HTTP/1.1 200 OK\r\nContent-Length: 5000\r\n\r\n", 0, None),
            ("HTTP/1.1 200 OK\r\ntransfer-encoding: chunked\r\n\r\nffffffffffffffff\r\n", 0, None),
            ("SSH-2.0-OpenSSH\r\n\r\n", 0, None),
        ] {
            let (ours, mut theirs) = tokio::io::duplex(4096);
            theirs.write_all(answer.as_bytes()).await.unwrap();
            theirs.shutdown().await.unwrap();
            let got = exchange(ours, Request::get("a.example", "/"), 1000).await.ok();
            assert_eq!(got.as_ref().map(|got| str::from_utf8(&got.body).unwrap()), body, "{answer}");
            if let Some(got) = got {
                assert_eq!(got.status, status);
            }
        }
    }
}
