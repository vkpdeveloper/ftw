//! What a phone that just connected is asked for, and when.

/// The lists the bar searches (apps, chats, photos, contacts, calls, texts) wait until every request of
/// the first burst (notifications, battery, Deep, sync) has answered or failed, so those small answers
/// come first. A phone that answers none of them still gets its lists after this long.
pub const LISTS_AFTER_MS: u64 = 2500;
