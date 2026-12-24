//! Asking the phone for its lists without sending again the notes this computer already has.

use std::collections::BTreeMap;

use calm_types::protocol::{SyncItem, SyncKind};
use serde_json::Value;

/// Note id to the revision held here.
pub type Known = BTreeMap<String, String>;

fn text<'a>(item: &'a SyncItem, field: &str) -> Option<&'a str> {
    item.fields.get(field).and_then(Value::as_str)
}

/// What this computer already has of a phone's notes, for `sync.list`'s `known`. `None` when
/// nothing is worth naming (an older phone sends no `rev`), so the request stays as it always was.
pub fn known_notes(cached: &[SyncItem]) -> Option<Known> {
    let named = |item: &SyncItem| {
        text(item, "text")?;
        Some((item.id.clone(), text(item, "rev").filter(|rev| !rev.is_empty())?.to_owned()))
    };
    let known: Known = cached.iter().filter_map(named).collect();
    (!known.is_empty()).then_some(known)
}

/// The phone's list with the words of the notes it left out (unchanged since `cached`) put back. It
/// is still the whole list, so a note missing from it is gone, and a phone that ignores `known`
/// replaces the cache as before. `None` when a note came without words this computer doesn't have.
pub fn merge_notes(cached: &[SyncItem], incoming: Vec<SyncItem>) -> Option<Vec<SyncItem>> {
    let merge = |mut item: SyncItem| {
        if text(&item, "text").is_none() {
            let rev = text(&item, "rev")?;
            let kept = cached.iter().rfind(|kept| kept.id == item.id).filter(|kept| text(kept, "rev") == Some(rev))?;
            item.fields.insert("text".into(), text(kept, "text")?.into());
        }
        Some(item)
    };
    incoming.into_iter().map(merge).collect()
}

/// The items in a `sync.list` answer, without anything that is no item. `None` with no list.
pub fn items_of(answer: &Value) -> Option<Vec<SyncItem>> {
    let items = answer.get("items")?.as_array()?;
    Some(items.iter().filter_map(|item| serde_json::from_value(item.clone()).ok()).collect())
}

/// One kind's items from the phone. `ask` sends `sync.list` for that kind with `known`, and gives
/// its answer as [`items_of`] reads it. For notes it names what `cached` already holds, and asks
/// for the whole list again if the answer can't be put together.
pub async fn list_sync<E>(
    ask: impl AsyncFn(Option<Known>) -> Result<Option<Vec<SyncItem>>, E>,
    kind: SyncKind,
    cached: &[SyncItem],
) -> Result<Option<Vec<SyncItem>>, E> {
    let known = if kind == SyncKind::Notes { known_notes(cached) } else { None };
    if known.is_none() {
        return ask(None).await;
    }
    let Some(items) = ask(known).await? else { return Ok(None) };
    match merge_notes(cached, items) {
        Some(merged) => Ok(Some(merged)),
        None => ask(None).await,
    }
}

#[cfg(test)]
mod tests {
    use std::cell::RefCell;
    use std::collections::VecDeque;
    use std::convert::Infallible;
    use std::pin::pin;
    use std::task::{Context, Poll, Waker};

    use serde_json::json;

    use super::*;

    fn note(id: &str, text: Option<&str>, rev: Option<&str>) -> SyncItem {
        let mut item = json!({ "id": id, "updated": 1 });
        if let Some(text) = text {
            item["text"] = text.into();
        }
        if let Some(rev) = rev {
            item["rev"] = rev.into();
        }
        serde_json::from_value(item).unwrap()
    }

    #[test]
    fn names_only_notes_with_a_rev_and_their_words() {
        let cached = [note("a.md", Some("A"), Some("1:1")), note("b.md", Some("B"), None), note("c.md", None, Some("3:3"))];
        assert_eq!(known_notes(&cached), Some(Known::from([("a.md".into(), "1:1".into())])));
        assert_eq!(known_notes(&cached[1..]), None);
    }

    #[test]
    fn puts_back_the_words_of_unchanged_notes_in_the_phones_order() {
        let cached = [note("a.md", Some("old A"), Some("1:1")), note("b.md", Some("B"), Some("2:2"))];
        let fresh = note("c.md", Some("new C"), Some("9:9"));
        let merged = merge_notes(&cached, vec![fresh.clone(), note("b.md", None, Some("2:2"))]);
        assert_eq!(merged, Some(vec![fresh, cached[1].clone()]));
        // A whole list from an older phone replaces the cache.
        let whole = vec![note("a.md", Some("A2"), None), note("d.md", Some("D"), None)];
        assert_eq!(merge_notes(&cached, whole.clone()), Some(whole));
    }

    #[test]
    fn words_it_can_not_put_back_are_no_list() {
        let cached = [note("a.md", Some("A"), Some("1:1"))];
        assert_eq!(merge_notes(&[], vec![note("a.md", None, Some("1:1"))]), None);
        assert_eq!(merge_notes(&cached, vec![note("a.md", None, Some("2:2"))]), None);
        assert_eq!(merge_notes(&cached, vec![note("a.md", None, None)]), None);
    }

    /// Runs `list_sync` against a phone that gives `replies` in turn. The items, and what `known` each ask named.
    fn sync(kind: SyncKind, cached: &[SyncItem], replies: &[Value]) -> (Option<Vec<SyncItem>>, Vec<Option<Known>>) {
        let replies = RefCell::new(replies.iter().cloned().collect::<VecDeque<_>>());
        let asked = RefCell::new(vec![]);
        let ask = async |known| {
            asked.borrow_mut().push(known);
            Ok::<_, Infallible>(items_of(&replies.borrow_mut().pop_front().unwrap()))
        };
        let done = pin!(list_sync(ask, kind, cached)).poll(&mut Context::from_waker(Waker::noop()));
        let Poll::Ready(Ok(items)) = done else { panic!("the phone answers at once") };
        (items, asked.into_inner())
    }

    #[test]
    fn asks_with_what_it_has_and_whole_again_when_the_answer_does_not_fit() {
        let a = note("a.md", Some("A"), Some("1:1"));
        let b = note("b.md", Some("B"), Some("2:2"));
        let named = Some(Known::from([("a.md".into(), "1:1".into())]));
        let cached = std::slice::from_ref(&a);

        let merged = sync(SyncKind::Notes, cached, &[json!({ "items": [note("a.md", None, Some("1:1")), b.clone()] })]);
        assert_eq!(merged, (Some(vec![a.clone(), b]), vec![named.clone()]));

        let newer = note("a.md", Some("A7"), Some("7:7"));
        let replies = [json!({ "items": [note("a.md", None, Some("7:7"))] }), json!({ "items": [newer.clone()] })];
        assert_eq!(sync(SyncKind::Notes, cached, &replies), (Some(vec![newer]), vec![named.clone(), None]));

        assert_eq!(sync(SyncKind::Notes, &[], &[json!({ "items": [a.clone()] })]), (Some(vec![a.clone()]), vec![None]));
        assert_eq!(sync(SyncKind::Notes, cached, &[json!({})]), (None, vec![named]));

        // Other kinds are asked as before, and what is no item is left out.
        let (items, asked) = sync(SyncKind::Tasks, cached, &[json!({ "items": [{ "id": "t1" }, null, { "id": 2 }] })]);
        assert_eq!(items.unwrap().iter().map(|i| i.id.as_str()).collect::<Vec<_>>(), ["t1"]);
        assert_eq!(asked, [None]);
    }
}
