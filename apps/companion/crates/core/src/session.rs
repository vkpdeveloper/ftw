//! The handshake over a byte stream: what [`crate::Peer`] runs on.

use std::convert::Infallible;
use std::time::Duration;
use std::{fmt, io};

use bytes::BytesMut;
use tokio::io::{AsyncRead, AsyncWrite, AsyncWriteExt};
use tokio::time::timeout;

use crate::framing::{FrameReader, encode_frame};
use crate::noise::{self, Handshake, Key, KeyPair, Keys, MAX_MESSAGE, NoiseError, TAG};

pub const PROLOGUE: &[u8] = b"calmos-companion-v1";
/// The longest plaintext of one transport message.
pub const MAX_PLAINTEXT: usize = MAX_MESSAGE - TAG;
const STEP_TIMEOUT: Duration = Duration::from_secs(10);

/// Why a handshake ended. The stream is dropped with it, which closes the connection.
#[derive(Debug)]
pub enum HandshakeError<E = Infallible> {
    Io(io::Error),
    /// The other side said nothing for 10 s.
    TimedOut,
    Noise(NoiseError),
    /// The initiator's own check turned the other side away.
    Rejected(E),
}

impl<E: fmt::Display> fmt::Display for HandshakeError<E> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Io(error) => error.fmt(f),
            Self::TimedOut => f.write_str("handshake timed out"),
            Self::Noise(error) => error.fmt(f),
            Self::Rejected(reason) => reason.fmt(f),
        }
    }
}

impl<E: fmt::Display + fmt::Debug> std::error::Error for HandshakeError<E> {}

impl<E> From<io::Error> for HandshakeError<E> {
    fn from(error: io::Error) -> Self {
        Self::Io(error)
    }
}

impl<E> From<NoiseError> for HandshakeError<E> {
    fn from(error: NoiseError) -> Self {
        Self::Noise(error)
    }
}

/// An encrypted connection, ready for [`crate::Peer::start`]. Nothing past the handshake is read
/// before that, so no message is missed.
pub struct Session<S> {
    pub(crate) stream: S,
    pub(crate) reader: FrameReader,
    pub(crate) keys: Keys,
    /// What the other side said in the handshake (JSON): the phone's name and whether it pairs,
    /// or the computer's name and mode.
    pub payload: Vec<u8>,
}

impl<S> Session<S> {
    pub fn remote_static(&self) -> &Key {
        &self.keys.remote_static
    }

    /// The 6 digits both screens show while pairing.
    pub fn pairing_code(&self) -> String {
        noise::pairing_code(&self.keys.handshake_hash)
    }
}

struct Framed<S> {
    stream: S,
    reader: FrameReader,
}

impl<S: AsyncRead + AsyncWrite + Unpin> Framed<S> {
    async fn next<E>(&mut self) -> Result<BytesMut, HandshakeError<E>> {
        let read = async {
            loop {
                if let Some(frame) = self.reader.next_frame() {
                    return Ok(frame);
                }
                if self.reader.fill(&mut self.stream).await? == 0 {
                    return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "connection closed").into());
                }
            }
        };
        timeout(STEP_TIMEOUT, read).await.unwrap_or(Err(HandshakeError::TimedOut))
    }

    async fn write<E>(&mut self, message: &[u8]) -> Result<(), HandshakeError<E>> {
        let frame = encode_frame(message)?;
        let write = async {
            self.stream.write_all(&frame).await?;
            self.stream.flush().await
        };
        Ok(timeout(STEP_TIMEOUT, write).await.map_err(|_| HandshakeError::TimedOut)??)
    }

    fn done<E>(self, handshake: Handshake, payload: Vec<u8>) -> Result<Session<S>, HandshakeError<E>> {
        Ok(Session { stream: self.stream, reader: self.reader, keys: handshake.finish()?, payload })
    }
}

/// Runs the handshake as the computer. `final_payload` sees what the phone said and its static key
/// before this side says who it is, and may turn the phone away.
pub async fn initiate<S, E>(
    stream: S,
    key: &KeyPair,
    final_payload: impl FnOnce(&[u8], &Key) -> Result<Vec<u8>, E>,
) -> Result<Session<S>, HandshakeError<E>>
where
    S: AsyncRead + AsyncWrite + Unpin,
{
    let mut framed = Framed { stream, reader: FrameReader::default() };
    let mut handshake = Handshake::new(true, key.clone(), PROLOGUE);
    framed.write(&handshake.write_message(&[])?).await?;
    let payload = handshake.read_message(&framed.next().await?)?;
    let remote = handshake.remote_static().ok_or(NoiseError::BadKey)?;
    let answer = final_payload(&payload, &remote).map_err(HandshakeError::Rejected)?;
    framed.write(&handshake.write_message(&answer)?).await?;
    framed.done(handshake, payload)
}

/// Runs the handshake as the phone, which says `payload`.
pub async fn respond<S>(stream: S, key: &KeyPair, payload: &[u8]) -> Result<Session<S>, HandshakeError>
where
    S: AsyncRead + AsyncWrite + Unpin,
{
    let mut framed = Framed { stream, reader: FrameReader::default() };
    let mut handshake = Handshake::new(false, key.clone(), PROLOGUE);
    handshake.read_message(&framed.next().await?)?;
    framed.write(&handshake.write_message(payload)?).await?;
    let payload = handshake.read_message(&framed.next().await?)?;
    framed.done(handshake, payload)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn both_sides_learn_each_other_and_show_one_code() {
        let (computer, phone) = (KeyPair::generate(), KeyPair::generate());
        let (near, far) = tokio::io::duplex(1024);
        let (a, b) = tokio::join!(
            initiate(near, &computer, |said, key| {
                assert_eq!((said, key), (&b"{\"pairing\":true}"[..], &phone.public));
                Ok::<_, Infallible>(b"{\"mode\":\"pair\"}".to_vec())
            }),
            respond(far, &phone, b"{\"pairing\":true}"),
        );
        let (a, b) = (a.unwrap(), b.unwrap());
        assert_eq!(b.payload, b"{\"mode\":\"pair\"}");
        assert_eq!(b.remote_static(), &computer.public);
        assert_eq!(a.pairing_code(), b.pairing_code());
    }

    #[tokio::test(start_paused = true)]
    async fn a_phone_turned_away_sees_the_connection_close_and_a_silent_one_times_out() {
        let (near, far) = tokio::io::duplex(1024);
        let (key, phone) = (KeyPair::generate(), KeyPair::generate());
        let (a, b) = tokio::join!(initiate(near, &key, |_, _| Err("a different phone")), respond(far, &phone, b""));
        assert!(matches!(a, Err(HandshakeError::Rejected("a different phone"))));
        assert!(matches!(b, Err(HandshakeError::Io(_))));

        let (near, _far) = tokio::io::duplex(1024);
        let silent = initiate(near, &key, |_, _| Ok::<_, Infallible>(Vec::new())).await;
        assert!(matches!(silent, Err(HandshakeError::TimedOut)));
    }
}
