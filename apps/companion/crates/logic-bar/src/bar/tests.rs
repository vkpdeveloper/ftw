use std::time::{Duration, Instant};

use calm_types::bar::*;
use calm_types::protocol::*;

use super::*;
use crate::memory::change_memory;
use crate::row::{Press, Pressed, Tab};
use crate::testing::{DAY, NOW, away, bar_data, contact, rates, utc};

const MINUTE: i64 = 60_000;

/// A phone that lists every feature, with a little of everything on it.
fn full() -> BarData {
    BarData {
        device: Some(DeviceStatus {
            battery: Some(82),
            charging: false,
            ringer: Ringer::Normal,
            dnd: false,
            dnd_show: None,
            dnd_sync: None,
        }),
        device_at: NOW - 12 * MINUTE,
        apps: vec![app("com.whatsapp", "WhatsApp"), app("com.instagram.android", "Instagram")],
        tasks: vec![task("t1", "Buy milk", false), task("t2", "Old task", true)],
        notes: vec![BarNote { id: "n1".into(), text: "Packing list\nsocks".into() }],
        habits: vec![BarHabit { id: "h1".into(), name: "Read".into(), done_today: false }],
        chats: vec![chat("c1", "Trip to Goa", NOW)],
        ..bar_data(Feature::ALL)
    }
}

fn app(pkg: &str, label: &str) -> PhoneApp {
    PhoneApp { pkg: pkg.into(), label: label.into() }
}

fn task(id: &str, text: &str, done: bool) -> BarTask {
    BarTask { id: id.into(), text: text.into(), done, date: None }
}

fn chat(id: &str, title: &str, updated: Millis) -> ChatSummary {
    serde_json::from_value(serde_json::json!({ "id": id, "title": title, "updated": updated })).unwrap()
}

fn with(features: &[Feature], data: BarData) -> BarData {
    BarData { phone: bar_data(features).phone, ..data }
}

fn rows(data: &BarData) -> Vec<PaletteRow> {
    all_rows(data, &utc(), NOW)
}

fn ids(rows: &[PaletteRow]) -> Vec<&str> {
    rows.iter().map(|r| r.id.as_str()).collect()
}

fn row(data: &BarData, id: &str) -> PaletteRow {
    find_row(data, id, &utc(), NOW).unwrap_or_else(|| panic!("no {id}"))
}

fn bar(data: BarData) -> Bar {
    Bar::new(Arc::new(data), utc(), NOW)
}

fn first(data: BarData, text: &str) -> PaletteRow {
    let rows = bar(data).rows(text, NOW);
    rows.first().map(|r| PaletteRow::clone(r)).unwrap_or_else(|| panic!("nothing for {text}"))
}

fn run(row: &PaletteRow) -> BarAction {
    row.run().map(|r| r.action.clone()).unwrap_or_else(|| panic!("{} runs nothing", row.id))
}

fn system(command: SystemCommand, mirror: Option<bool>) -> BarAction {
    BarAction::System { command, mirror }
}

#[test]
fn rows_follow_what_the_phone_lists() {
    let all = rows(&full());
    for id in [
        "cmd:ring",
        "cmd:dnd",
        "cmd:ringer:silent",
        "answer:battery",
        "cmd:volume:up",
        "cmd:deep:25",
        "cmd:photo",
        "cmd:scan",
        "cmd:media:play",
        "cmd:mirror",
        "cmd:sendClipboard",
        "cmd:sendFinder",
        "cmd:clipLink",
        "cmd:copyCode",
        "cmd:lastPhoto",
        "cmd:torch",
        "cmd:lock",
        "cmd:screenshot",
        "cmd:system:quick_settings",
        "cmd:system:wifi_panel",
        "launcher:apps",
    ] {
        assert!(ids(&all).contains(&id), "{id}");
    }
    let few = rows(&with(&[Feature::Device], full()));
    assert!(ids(&few).contains(&"cmd:ring"));
    let phones =
        ["cmd:deep", "cmd:photo", "cmd:media", "cmd:mirror", "cmd:clipLink", "cmd:volume", "cmd:torch", "cmd:system", "launcher:", "app:"];
    assert!(!ids(&few).iter().any(|id| phones.iter().any(|p| id.starts_with(p))), "{:?}", ids(&few));
    // CalmOS's own pages need no phone, and the Finder is a Mac thing.
    assert!(!row(&empty_bar_data(OsName::Darwin), "page:settings").on_phone);
    assert!(!ids(&rows(&BarData { os: OsName::Linux, ..full() })).contains(&"cmd:sendFinder"));
}

#[test]
fn rows_say_how_things_are_now() {
    let deep = DeepState { active: true, goal: Some("Write".into()), ends_at: Some(NOW + 20 * MINUTE), started_at: None };
    let writing = BarData { deep: Some(deep), ..full() };
    assert_eq!(row(&writing, "cmd:deepEnd").detail.as_deref(), Some("20 min left, Write"));
    assert!(!ids(&rows(&writing)).contains(&"cmd:deep:25"));

    let battery = row(&away(full()), "answer:battery");
    assert_eq!(
        (battery.title.as_str(), battery.detail.as_deref(), battery.on_phone),
        ("Battery 82%", Some("Nord, as of 12 min ago"), false)
    );

    let open = rows(&full()).into_iter().filter(|r| matches!(r.kind, RowKind::Note | RowKind::Chat)).map(|r| (r.id, r.title));
    let kept = [("task:t1", "Buy milk"), ("note:n1", "Packing list"), ("chat:c1", "Trip to Goa")];
    assert_eq!(open.collect::<Vec<_>>(), kept.map(|(id, title)| (id.to_owned(), title.to_owned())));
}

#[test]
fn an_app_opens_with_the_phone_screen_and_with_alt_on_the_phone_only() {
    let open = |mirror| BarAction::App { pkg: "com.whatsapp".into(), shortcut_id: None, mirror };
    let whatsapp = row(&full(), "app:com.whatsapp");
    assert_eq!(whatsapp.press(Press::Enter), Pressed::Run(&open(true)));
    assert_eq!(whatsapp.press(Press::Alt), Pressed::Run(&open(false)));
    assert_eq!(whatsapp.tab, Some(Tab::App { pkg: "com.whatsapp".into(), label: "WhatsApp".into() }));
    let no_screen = row(&with(&[Feature::Apps], full()), "app:com.whatsapp");
    assert_eq!((no_screen.press(Press::Enter), no_screen.press(Press::Alt)), (Pressed::Run(&open(false)), Pressed::Nothing));

    let wifi = row(&full(), "cmd:system:wifi_panel");
    assert_eq!(wifi.press(Press::Enter), Pressed::Run(&system(SystemCommand::WifiPanel, Some(true))));
    assert_eq!(wifi.press(Press::Alt), Pressed::Run(&system(SystemCommand::WifiPanel, Some(false))));
}

#[test]
fn the_torch_row_says_what_enter_does() {
    for (torch, title, command) in [
        (Some(true), "Torch off", SystemCommand::TorchOff),
        (Some(false), "Torch on", SystemCommand::TorchOn),
        (None, "Torch on or off", SystemCommand::TorchToggle),
    ] {
        let row = row(&BarData { torch, ..full() }, "cmd:torch");
        assert_eq!((row.title.as_str(), run(&row)), (title, system(command, None)));
    }
}

/// What typed text runs with Enter.
#[test]
fn typed_text_makes_rows_of_its_own() {
    let task = |text: &str, date: &str| BarAction::Task { text: text.into(), date: date.into(), time: None };
    for (text, title, action) in [
        ("18% of 2450", "441", BarAction::Copy { text: "441".into() }),
        ("deep 50 finish the deck", "", BarAction::DeepStart { minutes: 50, goal: Some("finish the deck".into()) }),
        ("add task call the bank tomorrow", "", task("call the bank", "2026-12-14")),
        ("todo water plants", "", task("water plants", "2026-12-13")),
        ("spent 250 on lunch", "", BarAction::Spend { amount: 250.0, note: Some("lunch".into()) }),
        ("done read", "", BarAction::Habit { id: "h1".into() }),
        ("torch on", "", system(SystemCommand::TorchOn, None)),
        ("turn off the flashlight", "", system(SystemCommand::TorchOff, None)),
        (
            "alarm 6:45 for run",
            "Alarm at 6:45 AM: run",
            BarAction::Clock { set: ClockSet::Alarm { hour: Some(6), minute: Some(45), in_minutes: None, label: Some("run".into()) } },
        ),
        ("timer 10 min", "", BarAction::Clock { set: ClockSet::Timer { seconds: 600, label: None } }),
        // Rows the bar keeps, found by name.
        ("wifi", "Wi-Fi panel", system(SystemCommand::WifiPanel, Some(true))),
        ("lock", "Lock phone", system(SystemCommand::Lock, None)),
        ("screenshot", "Take a screenshot", system(SystemCommand::Screenshot, None)),
    ] {
        let row = first(full(), text);
        assert_eq!(run(&row), action, "{text}");
        assert!(title.is_empty() || row.title == title, "{text}: {}", row.title);
    }
    // Nothing that would only fail on this phone.
    let mut few = bar(with(&[Feature::Device], full()));
    for text in ["spent 250 on lunch", "alarm 7am", "torch on"] {
        assert!(!few.rows(text, NOW).iter().any(|r| r.id.starts_with("q:")), "{text}");
    }
    // "alarm" alone offers to type the rest.
    assert_eq!(row(&full(), "cmd:alarm").press(Press::Enter), Pressed::Type("alarm "));
}

#[test]
fn answers_from_the_glance() {
    let glance = |next_alarm, steps, at| BarData { glance: Some(BarGlance { next_alarm, steps, at }), ..full() };
    let set = glance(Some(NOW + 180 * MINUTE), Some(4210), NOW);
    assert_eq!(row(&set, "answer:alarm").title, "Next alarm 3:00 PM");
    assert_eq!(row(&set, "answer:steps").title, "Steps today 4,210");
    let none = glance(None, None, NOW);
    assert_eq!(row(&none, "answer:alarm").title, "No alarm set");
    assert!(!ids(&rows(&none)).contains(&"answer:steps"));
    // While away: "as of", and an alarm time that passed is not shown.
    let old = away(glance(Some(NOW - MINUTE), Some(100), NOW - 30 * MINUTE));
    assert_eq!(row(&old, "answer:steps").detail.as_deref(), Some("Nord, as of 30 min ago"));
    assert!(!ids(&rows(&old)).contains(&"answer:alarm"));
}

#[test]
fn ponshi_comes_last_and_says_why_it_cannot_be_asked() {
    let ranked = bar(full()).rows("what is the weather?", NOW);
    assert!(!ranked.iter().any(|r| r.id == "q:ponshi"));
    for (data, why) in [
        (full(), None),
        (away(full()), Some("Nord is away")),
        (with(&[Feature::Device], full()), Some(ASSISTANT_OFF)),
        (empty_bar_data(OsName::Darwin), Some(NO_PHONE)),
    ] {
        let list = bar(data).list(" what is on today ", &Found::default(), NOW);
        let last = list.last().unwrap();
        assert_eq!((last.title.as_str(), last.detail.as_deref()), ("Ask Ponshi: what is on today", why));
        assert_eq!((last.press(Press::Enter), last.press(Press::Command)), (Pressed::AskPonshi, Pressed::ContinueChat));
    }
}

#[test]
fn files_show_only_for_their_own_text_and_history_until_its_next_answer() {
    let mut bar = bar(full());
    let file = |path: &str| {
        let entry =
            PhoneEntry { name: "invoice.pdf".into(), path: path.into(), dir: false, size: 245_000, modified: NOW, added: None, mime: None };
        Arc::new(bar.file_row(&entry))
    };
    let found = Found {
        history: vec![Arc::new(PaletteRow::new("n:h1", RowKind::Notification, "Ananya", Glyph::Notification))],
        files: ("invoice".into(), vec![file("/storage/emulated/0/Download/invoice.pdf")]),
        ..Found::default()
    };
    let titles = |rows: Vec<Arc<PaletteRow>>| rows.iter().map(|r| r.title.clone()).collect::<Vec<_>>();
    assert_eq!(titles(bar.list("invoice", &found, NOW)), ["Ananya", "invoice.pdf", "Ask Ponshi: invoice"]);
    assert_eq!(titles(bar.list("invoices", &found, NOW)), ["Ananya", "Ask Ponshi: invoices"]);
}

fn after(changes: impl IntoIterator<Item = MemoryChange>) -> PaletteMemory {
    changes.into_iter().fold(PaletteMemory::default(), |memory, change| change_memory(&memory, &change, &utc()))
}

fn pin(id: &str) -> MemoryChange {
    MemoryChange::Pin { id: id.into(), on: true }
}

fn empty(data: BarData) -> Vec<String> {
    bar(data).rows("  ", NOW).iter().map(|r| r.id.clone()).collect()
}

#[test]
fn the_empty_bar_shows_pinned_then_live_then_recent() {
    let code = |time| Some(Otp { code: "123456".into(), app_name: "Bank".into(), time });
    let deep = Some(DeepState { active: true, goal: None, ends_at: None, started_at: None });
    let memory = after([MemoryChange::Pick { id: "app:com.whatsapp".into(), prefix: "wh".into(), at: NOW - 5000 }, pin("cmd:mirror")]);
    let shown = empty(BarData { memory, deep: deep.clone(), otp: code(NOW - MINUTE), ..full() });
    assert_eq!(shown[..4], ["cmd:mirror", "cmd:copyCode", "cmd:deepEnd", "app:com.whatsapp"]);

    // At most two live rows lead; Stop ringing waits its turn as a suggestion.
    assert_eq!(empty(BarData { ringing: true, deep, otp: code(NOW), ..full() })[..2], ["cmd:copyCode", "cmd:deepEnd"]);
    let many = [
        "cmd:dnd",
        "cmd:photo",
        "cmd:scan",
        "cmd:media:play",
        "cmd:mirror",
        "cmd:clipLink",
        "cmd:lastPhoto",
        "answer:battery",
        "page:home",
        "page:files",
    ];
    assert_eq!(empty(BarData { memory: after(many.map(pin)), ..full() }).len(), SLOTS);

    // A first open still suggests something; hidden rows stay out.
    assert!(!empty(full()).is_empty());
    let hidden = after([pin("cmd:mirror"), MemoryChange::Hide { id: "cmd:mirror".into() }]);
    assert!(!empty(BarData { memory: hidden, ..full() }).contains(&"cmd:mirror".to_owned()));
}

#[test]
fn a_rows_own_actions() {
    let titles = |bar: &Bar, row: &PaletteRow, key| bar.actions(row, key).iter().map(|r| r.title.clone()).collect::<Vec<_>>();
    let pinned = bar(BarData { memory: after([pin("cmd:ring")]), ..full() });
    let ring = row(&full(), "cmd:ring");
    assert_eq!(titles(&bar(full()), &ring, None), ["Pin", "Set shortcut", "Copy", "Hide from results"]);
    assert_eq!(titles(&pinned, &ring, Some("F6")), ["Unpin", "Change shortcut", "Remove shortcut", "Copy", "Hide from results"]);
    // A row made from the text is gone with it: nothing to pin or hide.
    assert_eq!(titles(&pinned, &first(full(), "18% of 2450"), None), ["Copy"]);
}

#[test]
fn a_phone_file_opens_here_or_shows_in_its_folder() {
    let entry = |name: &str, path: &str, dir| PhoneEntry {
        name: name.into(),
        path: path.into(),
        dir,
        size: 245_000,
        modified: NOW,
        added: None,
        mime: None,
    };
    let invoice = entry("invoice.pdf", "/storage/emulated/0/Download/invoice.pdf", false);
    let mac = bar(full()).file_row(&invoice);
    assert_eq!(mac.detail.as_deref(), Some("Download, 239 KB, Dec 13, 2026"));
    assert_eq!(mac.press(Press::Enter), Pressed::Run(&BarAction::PhoneFile { entry: invoice.clone(), reveal: false }));
    assert_eq!(mac.press(Press::Command), Pressed::Run(&BarAction::PhoneFile { entry: invoice, reveal: true }));
    let trip = entry("Trip", "/storage/emulated/0/DCIM/Trip", true);
    let place = |os| bar(BarData { os, ..full() }).file_row(&trip).third.map(|t| t.label);
    assert_eq!((place(OsName::Darwin), place(OsName::Win32)), (Some("Show in Finder"), Some("Show in Explorer")));
}

// ---- Speed

const WORDS: &str = "apple bank call dinner email family garden holiday invoice journal kitchen lunch meeting notes office party quarter \
                     receipt school travel umbrella visit weekend yoga zoom budget doctor flight grocery hotel insurance laptop mortgage \
                     parcel recipe salary ticket";
const FIRST: &str = "Aabha Anna Arjun Bela Chetan Divya Esha Farhan Gauri Harsh Isha Jay Kavya Lalit Meera Mom Nikhil Om Priya Rahul Sana \
                     Tara Uday Vikram Zoya";
const LAST: &str = "Shah Rao Iyer Khan Gupta Mehta Nair Das Sen Bose Pillai Reddy Joshi Kapoor Malhotra Verma Singh Patel Menon Kulkarni";

/// Made-up words, the same for the same seed.
fn made_up(seed: usize, count: usize) -> String {
    let words: Vec<_> = WORDS.split_whitespace().collect();
    let mut x = seed as u64;
    let next = |_| {
        x = (x * 1_103_515_245 + 12_345) % 2_147_483_648;
        let number = if x.is_multiple_of(7) { (x % 100).to_string() } else { String::new() };
        format!("{}{number}", words[x as usize % words.len()])
    };
    (0..count).map(next).collect::<Vec<_>>().join(" ")
}

fn big() -> BarData {
    let (firsts, lasts): (Vec<_>, Vec<_>) = (FIRST.split_whitespace().collect(), LAST.split_whitespace().collect());
    let person = |i: usize| BarContact {
        starred: i.is_multiple_of(50),
        times: i.is_multiple_of(9).then_some(i as i64 % 40),
        ..contact(
            &format!("k{i}"),
            &format!("{} {} {i}", firsts[i % firsts.len()], lasts[i * 7 % lasts.len()]),
            &[&format!("+91 98{:08}", 45_000_000 + i * 37)],
        )
    };
    let mut apps: Vec<_> = (0..600)
        .map(|i| app(&format!("com.vendor{i}.app{i}"), &format!("{} {}", made_up(i, 1), ["Pro", "Lite", "Go", "Plus"][i % 4])))
        .collect();
    apps.push(app("com.whatsapp", "WhatsApp"));
    apps.push(app("com.instagram.android", "Instagram"));
    BarData {
        apps,
        tasks: (0..1700).map(|i| task(&format!("t{i}"), &made_up(i * 3 + 1, 5), false)).collect(),
        notes: (0..2400)
            .map(|i| BarNote { id: format!("n{i}"), text: format!("{}\n{}", made_up(i * 5 + 2, 4), made_up(i * 5 + 3, 30)) })
            .collect(),
        habits: (0..20).map(|i| BarHabit { id: format!("h{i}"), name: made_up(i, 1), done_today: false }).collect(),
        chats: (0..280).map(|i| chat(&format!("c{i}"), &made_up(i * 11 + 5, 4), NOW - i as i64)).collect(),
        contacts: (0..1500).map(person).collect(),
        glance: Some(BarGlance { next_alarm: Some(NOW + DAY / 3), steps: Some(4210), at: NOW }),
        rates: Some(rates()),
        ..full()
    }
}

/// What one person types, key by key, with typos and sums.
const SESSION: &str = "w|wh|wha|what|whats|i|in|ins|inst|instg|instgr|m|me|mee|meet|meeting|meeting n|meeting no|meeting notes|r|re|rec|reci|\
    recip|recipe|gro|grocr|grocery|flihgt|insurnce|d|dn|dnd|deep 25|18% of 2450|5 km in mi|spent 250 on lunch|add task call bank tomorrow|b|ba|\
    ban|bank|bank rec|bank receipt|zzzzqx|sett|settings|yog|yoga|p|pa|par|parc|parcel|c|ca|cal|call|call m|call me|call mee|call meera|\
    call meera iy|pri|priya|priya sh|alarm 7|alarm 7am|alarm 7am for gym|timer 10 min|torch on|wifi|lock|steps";

/// A keystroke ranks over 5,000 rows well within a frame, even in a debug build.
#[test]
fn a_keystroke_over_5000_rows_stays_in_budget() {
    let mut bar = bar(big());
    assert!(bar.len() >= 5000);
    assert_eq!(bar.rows("whats", NOW)[0].id, "app:com.whatsapp");
    // The best of three rounds, so another program's busy moment doesn't count.
    let round = |bar: &mut Bar| {
        let start = Instant::now();
        for text in SESSION.split('|') {
            bar.rows(text, NOW);
        }
        start.elapsed() / SESSION.split('|').count() as u32
    };
    let average = (0..3).map(|_| round(&mut bar)).min().unwrap();
    println!("{} rows, {average:?} a keystroke", bar.len());
    assert!(average < Duration::from_millis(8), "{average:?}");
}
