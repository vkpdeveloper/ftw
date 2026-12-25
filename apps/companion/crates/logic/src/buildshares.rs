//! What a phone's build of CalmOS can't share at all, as opposed to what is only switched off.
//!
//! The Play build leaves texts, call history and phone files out: it lists none of them in hello,
//! and asking for one answers `unsupported` before anything else, while a full build with the
//! switch off answers `denied`.

use calm_types::View;
use calm_types::bridge::Unshared;
use calm_types::protocol::Feature;

/// What hello lists when the phone shares it.
pub const fn feature_of(kind: Unshared) -> Feature {
    match kind {
        Unshared::Texts => Feature::Sms,
        Unshared::Calllog => Feature::Calllog,
        Unshared::Phonefiles => Feature::Phonefiles,
    }
}

/// The cheap request that answers `unsupported` when the phone's build can't: its name and params.
pub fn probe_of(kind: Unshared) -> (&'static str, serde_json::Value) {
    match kind {
        Unshared::Texts => ("sms.threads", serde_json::json!({ "limit": 1 })),
        Unshared::Calllog => ("calllog.list", serde_json::json!({ "limit": 1 })),
        Unshared::Phonefiles => ("files.roots", serde_json::json!({})),
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ProbeOutcome {
    /// Hello lists it, or the phone answered: anything but `unsupported` means the build has it, maybe switched off.
    Shared,
    Unsupported,
    /// No answer worth keeping (away, timed out, busy).
    Unknown,
}

/// The outcome of a probe's error code, or of a reply when there is none.
pub fn outcome_of(code: Option<&str>) -> ProbeOutcome {
    match code {
        None | Some("denied" | "not_found") => ProbeOutcome::Shared,
        Some("unsupported") => ProbeOutcome::Unsupported,
        Some(_) => ProbeOutcome::Unknown,
    }
}

/// What hello lists, which is shared, and what it leaves out, to ask about now.
pub fn to_probe(features: &[Feature]) -> (Vec<Unshared>, Vec<Unshared>) {
    Unshared::ALL.iter().partition(|&&kind| features.contains(&feature_of(kind)))
}

/// `current` after learning `outcome` for `kind`; `None` when nothing changed.
pub fn next_unshared(current: &[Unshared], kind: Unshared, outcome: ProbeOutcome) -> Option<Vec<Unshared>> {
    let leaves_out = match outcome {
        ProbeOutcome::Unknown => return None,
        outcome => outcome == ProbeOutcome::Unsupported,
    };
    if current.contains(&kind) == leaves_out {
        return None;
    }
    Some(Unshared::ALL.iter().copied().filter(|&k| if k == kind { leaves_out } else { current.contains(&k) }).collect())
}

/// Pages to leave out of the dock and the View menu.
pub fn hidden_views(unshared: &[Unshared]) -> Vec<View> {
    unshared
        .iter()
        .filter_map(|kind| match kind {
            Unshared::Texts => Some(View::Messages),
            Unshared::Phonefiles => Some(View::Files),
            Unshared::Calllog => None,
        })
        .collect()
}

/// Where a page that can't work for this phone lands instead.
pub fn land_on(view: View, unshared: &[Unshared]) -> View {
    if hidden_views(unshared).contains(&view) { View::Home } else { view }
}

/// Whether "Text back" can work: only a build that shares texts.
pub fn can_text_back(unshared: &[Unshared]) -> bool {
    !unshared.contains(&Unshared::Texts)
}

/// The one line under the phone in Settings > Phones, or `None` when its build shares everything.
pub fn unshared_note(unshared: &[Unshared]) -> Option<String> {
    let names: Vec<_> = Unshared::ALL
        .iter()
        .filter(|kind| unshared.contains(kind))
        .map(|kind| match kind {
            Unshared::Texts => "texts",
            Unshared::Calllog => "call history",
            Unshared::Phonefiles => "phone files",
        })
        .collect();
    let list = match names.as_slice() {
        [] => return None,
        [one] => (*one).to_owned(),
        [first @ .., last] => format!("{} or {last}", first.join(", ")),
    };
    Some(format!("This build of CalmOS doesn't share {list}."))
}

#[cfg(test)]
mod tests {
    use super::*;
    use Unshared::*;

    const PLAY: &[Unshared] = &[Texts, Calllog, Phonefiles];

    #[test]
    fn only_an_unsupported_answer_means_the_build_leaves_it_out() {
        let cases = [
            (Some("unsupported"), ProbeOutcome::Unsupported),
            // Switched off or not allowed on a full build: it has the feature.
            (Some("denied"), ProbeOutcome::Shared),
            (None, ProbeOutcome::Shared),
            (Some("failed"), ProbeOutcome::Unknown),
            (Some("busy"), ProbeOutcome::Unknown),
        ];
        for (code, want) in cases {
            assert_eq!(outcome_of(code), want);
        }
    }

    #[test]
    fn hello_settles_what_it_lists_and_the_rest_is_asked_about() {
        assert_eq!(to_probe(&[Feature::Notifications, Feature::Sms, Feature::Calls]), (vec![Texts], vec![Calllog, Phonefiles]));
        assert_eq!(to_probe(&[]), (vec![], PLAY.to_vec()));
    }

    #[test]
    fn learning_adds_clears_and_keeps_the_order() {
        let one = next_unshared(&[], Phonefiles, ProbeOutcome::Unsupported).unwrap();
        let two = next_unshared(&one, Texts, ProbeOutcome::Unsupported).unwrap();
        assert_eq!(two, [Texts, Phonefiles]);
        assert_eq!(next_unshared(&two, Texts, ProbeOutcome::Unknown), None);
        assert_eq!(next_unshared(&two, Texts, ProbeOutcome::Unsupported), None);
        // An updated phone that lists texts again, or answers denied, has them.
        assert_eq!(next_unshared(&two, Texts, ProbeOutcome::Shared).unwrap(), [Phonefiles]);
    }

    #[test]
    fn a_hidden_page_lands_on_home() {
        assert_eq!(hidden_views(PLAY), [View::Messages, View::Files]);
        assert_eq!(hidden_views(&[Calllog]), []);
        assert_eq!(land_on(View::Messages, PLAY), View::Home);
        assert_eq!(land_on(View::Calls, PLAY), View::Calls);
        assert_eq!(land_on(View::Messages, &[]), View::Messages);
        assert!(!can_text_back(PLAY) && can_text_back(&[Phonefiles]));
    }

    #[test]
    fn one_line_names_what_is_missing() {
        let note = |unshared: &[Unshared]| unshared_note(unshared);
        assert_eq!(note(PLAY).unwrap(), "This build of CalmOS doesn't share texts, call history or phone files.");
        assert_eq!(note(&[Phonefiles, Texts]).unwrap(), "This build of CalmOS doesn't share texts or phone files.");
        assert_eq!(note(&[Calllog]).unwrap(), "This build of CalmOS doesn't share call history.");
        assert_eq!(note(&[]), None);
    }
}
