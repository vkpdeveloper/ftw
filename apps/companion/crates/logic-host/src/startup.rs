//! What a phone that just connected is asked for, and when.

/// The lists the bar searches (apps, chats, photos, contacts, calls, texts) wait until every request of
/// the first burst (notifications, battery, Deep, sync) has answered or failed, so those small answers
/// come first. A phone that answers none of them still gets its lists after this long. The windows ask for
/// apps, chats, photos and texts themselves within this time (`WARM_DELAY` in calm-ui), and the bar gets
/// those answers; only what they did not ask for by then is asked for after it.
pub const LISTS_AFTER_MS: u64 = 2500;
