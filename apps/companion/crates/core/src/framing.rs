//! Frames on the byte stream: a 2-byte big-endian length, then the Noise message.

use std::io;

use bytes::{Buf, BytesMut};
use tokio::io::{AsyncRead, AsyncReadExt};

use crate::noise::{MAX_MESSAGE, NoiseError};

const READ_SIZE: usize = 128 * 1024;
/// Less room than this and the next read gets a fresh buffer, so a full link is not read in crumbs.
const MIN_READ: usize = 16 * 1024;

pub fn encode_frame(message: &[u8]) -> Result<Vec<u8>, NoiseError> {
    if message.len() > MAX_MESSAGE {
        return Err(NoiseError::TooLong(message.len()));
    }
    Ok([&(message.len() as u16).to_be_bytes(), message].concat())
}

/// Collects bytes and hands out whole frames. Each frame is a part of the read buffer, not a
/// copy; the buffer is used again once every frame cut from it is dropped.
#[derive(Default)]
pub struct FrameReader {
    buf: BytesMut,
}

impl FrameReader {
    /// Reads once from `stream`; 0 means it ended. Nothing is lost when the future is dropped.
    pub async fn fill(&mut self, stream: &mut (impl AsyncRead + Unpin)) -> io::Result<usize> {
        let missing = self.frame_size().unwrap_or(0).saturating_sub(self.buf.len());
        if self.buf.capacity() - self.buf.len() < missing.max(MIN_READ) {
            self.buf.reserve(READ_SIZE);
        }
        stream.read_buf(&mut self.buf).await
    }

    /// The whole of the first frame, header included, once its header is here.
    fn frame_size(&self) -> Option<usize> {
        let header = self.buf.first_chunk::<2>()?;
        Some(2 + usize::from(u16::from_be_bytes(*header)))
    }

    /// The next whole frame, without its header.
    pub fn next_frame(&mut self) -> Option<BytesMut> {
        let size = self.frame_size().filter(|size| *size <= self.buf.len())?;
        let mut frame = self.buf.split_to(size);
        frame.advance(2);
        Some(frame)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::noise::random;

    #[tokio::test]
    async fn frames_come_out_whole_and_in_order_however_reads_split_or_merge_them() {
        let messages: Vec<Vec<u8>> = [0, 1, 65_535, 60_021, 1, 2, 300, 0, 40_000, 513].map(|size| vec![size as u8; size]).into();
        let wire: Vec<u8> = messages.iter().flat_map(|m| encode_frame(m).unwrap()).collect();
        let picks = [1, 1, 2, 3, 7, 100, 4096, 60_000, 65_536, 70_000];
        for _ in 0..40 {
            let mut reader = FrameReader::default();
            let mut out = Vec::new();
            let mut rest = wire.as_slice();
            while !rest.is_empty() {
                let [pick] = random::<1>();
                let (read, after) = rest.split_at(picks[usize::from(pick) % picks.len()].min(rest.len()));
                rest = after;
                let mut read = read;
                while !read.is_empty() {
                    reader.fill(&mut read).await.unwrap();
                }
                while let Some(frame) = reader.next_frame() {
                    out.push(frame);
                }
            }
            assert!(out.iter().eq(&messages));
        }
        assert_eq!(encode_frame(b"abc").unwrap(), [0, 3, 97, 98, 99]);
        assert_eq!(encode_frame(&[0; 65_536]), Err(NoiseError::TooLong(65_536)));
    }
}
