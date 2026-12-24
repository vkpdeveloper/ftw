//! The connected phone as this crate uses it. The app implements these over `calm_core::Peer`.

use std::future::Future;
use std::pin::Pin;
use std::sync::Arc;
use std::time::Duration;

use calm_types::bridge::Refused;
use calm_types::protocol::Feature;
use calm_types::requests::Request;
use serde_json::Value;

pub type Boxed<T> = Pin<Box<dyn Future<Output = T> + Send>>;

pub type OnBytes = Box<dyn FnMut(&[u8]) + Send>;

/// Where the bytes of a stream from the phone go.
pub struct StreamTo {
    pub data: OnBytes,
    /// `false` for a cancel or a bad checksum.
    pub end: Box<dyn FnOnce(bool) + Send>,
}

/// One connection to a phone.
pub trait PhonePeer: Send + Sync {
    /// The same for every handle to one connection, and never reused for another.
    fn connection(&self) -> u64;
    fn request(&self, t: &'static str, params: Value, timeout: Duration) -> Boxed<Result<Value, Refused>>;
    /// A message with no fields and no answer.
    fn send(&self, t: &'static str);
    fn reply(&self, id: i64, fields: Value);
    fn reply_error(&self, id: i64, code: &str, msg: &str);
    /// Call while handling the message that announces `stream`. `ack_every`: for a live stream.
    fn accept_stream(&self, stream: u32, to: StreamTo, ack_every: Option<usize>);
    /// Ends the stream's [`StreamTo`] with `false` too, when it is still open.
    fn cancel_incoming(&self, stream: u32);
    fn cancel_outgoing(&self, stream: u32);
    fn alloc_stream(&self) -> u32;
    /// Live bytes, sent without waiting for acks.
    fn send_raw_chunk(&self, stream: u32, bytes: &[u8]);
    /// Bytes still waiting to leave this computer.
    fn pending_bytes(&self) -> usize;
}

pub type Phone = Arc<dyn PhonePeer>;

pub(crate) fn same_phone(a: &Phone, b: &Phone) -> bool {
    a.connection() == b.connection()
}

/// A paired phone, connected or not.
pub trait PhoneLink: Send + Sync {
    fn name(&self) -> String;
    fn peer(&self) -> Option<Phone>;
    /// Whether the phone's last hello listed `feature`.
    fn has(&self, feature: Feature) -> bool;
}

pub type Link = Arc<dyn PhoneLink>;

/// A request with its answer read into its type.
pub(crate) async fn ask<R: Request>(phone: &Phone, request: R, timeout: Duration) -> Result<R::Answer, Refused> {
    let failed = |_| Refused { code: "failed".to_owned(), msg: "Something went wrong".to_owned() };
    let params = serde_json::to_value(request).map_err(failed)?;
    let answer = phone.request(R::T, params, timeout).await?;
    serde_json::from_value(answer).map_err(failed)
}

/// The id a message wants an answer under.
pub(crate) fn request_id(message: &Value) -> Option<i64> {
    message.get("id")?.as_i64()
}

pub(crate) fn text_of<'a>(message: &'a Value, field: &str) -> Option<&'a str> {
    message.get(field)?.as_str()
}
