use std::slice::from_ref;

use super::*;

fn entry(id: &str, edit: impl FnOnce(&mut StoredEntry)) -> StoredEntry {
    let line = r#"{"id":"","p":"p1","pn":"Pixel","pkg":"com.example.chat","app":"Chat","ti":"","tx":"","t":0,"f":0}"#;
    let mut entry: StoredEntry = serde_json::from_str(line).unwrap();
    entry.id = id.into();
    edit(&mut entry);
    entry
}

fn text(id: &str, tx: &str, t: Millis) -> StoredEntry {
    entry(id, |entry| (entry.tx, entry.t) = (tx.into(), t))
}

fn query(text: &str) -> HistoryQuery {
    HistoryQuery { text: text.into(), pkg: None, phone_id: None, offset: None, limit: None }
}

fn found(index: &mut HistoryIndex, query: &HistoryQuery) -> Vec<String> {
    index.search(query).items.into_iter().map(|item| item.id).collect()
}

fn dinners() -> HistoryIndex {
    HistoryIndex::new(vec![
        text("exact-old", "dinner at eight", 1),
        text("exact-new", "dinner is ready", 5),
        text("prefix", "dinnerware on sale", 9),
        text("typo", "diner by the road", 10),
        entry("head", |entry| (entry.ti, entry.tx, entry.t) = ("Dinner club".into(), "see you".into(), 2)),
        entry("mail", |entry| {
            (entry.pkg, entry.app) = ("com.example.mail".into(), "Mail".into());
            (entry.tx, entry.t) = ("dinner invoice attached".into(), 3);
        }),
        entry("other-phone", |entry| (entry.p, entry.tx, entry.t) = ("p2".into(), "team dinner friday".into(), 4)),
        text("accents", "Café crème at noon", 6),
    ])
}

#[test]
fn exact_and_prefix_matches_come_first_newest_first_then_close_ones() {
    let mut index = dinners();
    let mut rows = |text: &str| {
        let items = index.search(&query(text)).items;
        items.into_iter().map(|item| (item.id, item.close.is_some())).collect::<Vec<_>>()
    };
    let row = |(id, close): (&str, bool)| (id.to_owned(), close);
    let good = ["prefix", "exact-new", "other-phone", "mail", "head", "exact-old"].map(|id| (id, false));
    assert_eq!(rows("dinner"), good.into_iter().chain([("typo", true)]).map(row).collect::<Vec<_>>());
    // With two words, both must match without a typo to come first ("road" is close to "ready").
    assert_eq!(rows("diner road"), [("typo", false), ("exact-new", true)].map(row));
    assert_eq!(rows("dinner eigth"), [("exact-old", true)].map(row));
}

#[test]
fn a_search_finds_what_a_person_means() {
    let mut index = dinners();
    // One typo, a swap of two letters, a word typed partway, and one with a typo in it.
    let near = [("dinnr", "exact-new"), ("dinenr", "exact-new"), ("idnner", "exact-new"), ("dinn", "exact-new"), ("dinnre", "prefix")];
    for (typed, want) in near {
        assert!(found(&mut index, &query(typed)).contains(&want.to_owned()), "{typed}");
    }
    let everything = ["typo", "prefix", "accents", "exact-new", "other-phone", "mail", "head", "exact-old"];
    let in_app = |pkg: &str| HistoryQuery { pkg: Some(pkg.into()), ..query("dinner") };
    let on_phone = |id: &str| HistoryQuery { phone_id: Some(id.into()), ..query("dinner") };
    let cases = [
        (query("dinner friday"), &["other-phone"][..]),
        (query("dinner nothinglikethis"), &[]),
        (in_app("com.example.mail"), &["mail"]),
        (in_app("com.example.none"), &[]),
        (on_phone("p2"), &["other-phone"]),
        (query("cafe creme"), &["accents"]),
        (query("CAFÉ"), &["accents"]),
        (query(""), &everything),
    ];
    for (query, want) in cases {
        assert_eq!(found(&mut index, &query), want, "{query:?}");
    }
}

#[test]
fn both_wifi_spellings_are_the_same() {
    let mut index = HistoryIndex::new(vec![text("plain", "Connected to Wi-Fi at home", 1), text("nonbreaking", "Wi\u{2011}Fi is off", 2)]);
    for typed in ["Wi-Fi", "wi\u{2011}fi"] {
        assert_eq!(found(&mut index, &query(typed)), ["nonbreaking", "plain"]);
    }
}

#[test]
fn the_matched_part_is_marked_where_it_shows() {
    let mut index = dinners();
    let items = index.search(&query("dinn")).items;
    let marks = |id: &str| items.iter().find(|item| item.id == id).unwrap().marks.clone().unwrap();
    assert_eq!((marks("exact-new").text, marks("exact-new").title), (Some(vec![(0, 4)]), None));
    assert_eq!(marks("head").title, Some(vec![(0, 4)]));
    // In characters, not bytes.
    assert_eq!(index.search(&query("creme")).items[0].marks.as_ref().unwrap().text, Some(vec![(5, 10)]));
}

#[test]
fn pages_have_the_total() {
    let mut index = dinners();
    let all = found(&mut index, &query("dinner"));
    for text in ["dinner", ""] {
        let page = |offset| HistoryQuery { limit: Some(2), offset: Some(offset), ..query(text) };
        let (first, second) = (index.search(&page(0)), index.search(&page(2)));
        assert_eq!(first.total, second.total);
        assert_eq!(first.total, if text.is_empty() { 8 } else { all.len() });
    }
    let second = HistoryQuery { limit: Some(2), offset: Some(2), ..query("dinner") };
    assert_eq!(found(&mut index, &second), all[2..4]);
    assert_eq!(found(&mut index, &HistoryQuery { offset: Some(usize::MAX), ..query("dinner") }), [""; 0]);
}

#[test]
fn what_comes_in_late_changes_or_goes_is_searched_as_it_is_now() {
    let mut index = HistoryIndex::new(vec![text("a", "apple pie", 1), text("b", "apple tart", 3)]);
    index.add(text("late", "apple juice", 2));
    assert_eq!(found(&mut index, &query("apple")), ["b", "late", "a"]);
    assert_eq!(index.at(2).map(|(doc, _)| doc).collect::<Vec<_>>(), [2]);
    index.replace(0, text("a", "cherry pie", 1));
    assert_eq!(found(&mut index, &query("apple")), ["b", "late"]);
    assert_eq!(found(&mut index, &query("cherry")), ["a"]);
    index.remove(1);
    assert_eq!((found(&mut index, &query("apple")), index.len()), (vec!["late".to_owned()], 2));
}

#[test]
fn a_long_text_is_cut_around_its_first_match() {
    let long = format!("{}needle here", "wörd ".repeat(200));
    let words = MarkedWords::from([("needle".into(), WHOLE)]);
    let (cut, marks) = snippet(&long, &mark_text(&long, &words)).unwrap();
    assert!(cut.starts_with("…wörd"), "{cut}");
    let [(start, end)] = marks[..] else { panic!("{marks:?}") };
    assert_eq!(cut.chars().skip(start).take(end - start).collect::<String>(), "needle");
    assert_eq!(snippet("short", from_ref(&(0, 5)).to_vec().as_ref()), None);
}

/// A made-up history with the shape of a real one: its word list grows with order numbers and amounts.
fn synthetic(count: usize) -> Vec<StoredEntry> {
    const APPS: [&str; 12] = ["Messages", "Chat", "Mail", "Bank", "Food", "Rides", "Shop", "Calendar", "Photos", "News", "Team", "Travel"];
    const NAMES: [&str; 20] = [
        "Priya", "Aabha", "Rahul", "Ananya", "Vikram", "Meera", "Arjun", "Kavya", "Rohan", "Isha", "Dev", "Nisha", "Sam", "Alex", "Jordan",
        "Taylor", "Mom", "Dad", "Neha", "Karan",
    ];
    const PHRASES: [&str; 10] = [
        "dinner tonight at eight?",
        "payment received for invoice",
        "your order has been delivered",
        "meeting tomorrow moved to 3 pm",
        "flight delayed by 40 minutes",
        "invoice due on friday",
        "the package is out for delivery",
        "reminder: pay the electricity bill",
        "boarding starts at gate 12",
        "salary credited to your account",
    ];
    const FILLER: &str = "quick update about the project schedule budget review design launch draft feedback notes coffee lunch evening morning traffic weather cricket match movie tickets groceries delivery address pickup charger laptop phone battery office home school exam results doctor appointment pharmacy gym workout yoga trip hotel train station airport taxi bill rent deposit transfer receipt discount sale coupon newsletter podcast episode playlist album concert festival holiday diwali wedding party gift cake recipe kitchen garden plants dog walk vet";
    let filler: Vec<_> = FILLER.split(' ').collect();
    // The same every run.
    let mut seed = 7_u64;
    let mut random = move |below: usize| {
        seed = seed.wrapping_mul(6_364_136_223_846_793_005).wrapping_add(1_442_695_040_888_963_407);
        (seed >> 33) as usize % below
    };
    let one = |at: usize| {
        let app = APPS[random(APPS.len())];
        let mut said = vec![PHRASES[random(PHRASES.len())].to_owned()];
        said.extend((0..3 + random(10)).map(|_| filler[random(filler.len())].to_owned()));
        if random(10) < 3 {
            said.push(format!("#{}", random(10_000_000)));
        }
        if random(10) < 2 {
            said.push(format!("rs {}{}", random(100_000), filler[random(filler.len())]));
        }
        entry(&format!("e{at}"), |entry| {
            (entry.pkg, entry.app) = (format!("com.example.{app}").into(), app.into());
            (entry.ti, entry.tx, entry.t) = (NAMES[random(NAMES.len())].into(), said.join(" "), at as Millis * 60_000);
        })
    };
    (0..count).map(one).collect()
}

/// Both find the same for every kind of search, in the same order, with the same marks.
fn assert_same(one: &mut HistoryIndex, other: &mut HistoryIndex) {
    for typed in ["", "dinner", "deli", "paymnet", "flight delayed", "invocie", "pri", "cherry", "mom diner"] {
        for pkg in [None, Some("com.example.Bank".to_owned())] {
            for offset in [0, 50] {
                let query = HistoryQuery { pkg: pkg.clone(), offset: Some(offset), ..query(typed) };
                let [one, other] = [&mut *one, &mut *other].map(|index| index.search(&query));
                assert_eq!((one.items, one.total), (other.items, other.total), "{query:?}");
            }
        }
    }
}

#[test]
fn words_read_at_the_first_search_find_what_words_read_at_the_start_do() {
    let (mut early, mut late) = (HistoryIndex::new(synthetic(600)), HistoryIndex::new(synthetic(600)));
    early.ready_words();
    // Some come in, at the time of others too, some read differently and some go.
    let change = |index: &mut HistoryIndex, round: u32| {
        for (at, tx) in ["dinner with cherry", "cherry dinner"].into_iter().enumerate() {
            index.add(text(&format!("new{round}-{at}"), tx, 300 * 60_000));
        }
        for doc in round * 50..round * 50 + 20 {
            index.remove(doc + 20);
            let before = StoredEntry::clone(index.entry(doc).unwrap());
            index.replace(doc, StoredEntry { tx: format!("cherry {}", before.tx.replace("dinner", "lunch")), ..before });
        }
    };
    for index in [&mut early, &mut late] {
        change(index, 0);
    }
    late.search(&query(""));
    assert!(!late.has_words);
    assert_same(&mut early, &mut late);
    assert!(late.has_words);
    for index in [&mut early, &mut late] {
        change(index, 1);
    }
    assert_same(&mut early, &mut late);

    assert!(!late.shed_dropped());
    for index in [&mut early, &mut late] {
        (300..450).for_each(|doc| index.remove(doc));
    }
    assert!(late.shed_dropped() && !late.has_words);
    assert_eq!(late.numbers() as usize, early.len());
    assert_same(&mut early, &mut late);
    for index in [&mut early, &mut late] {
        index.add(text("last", "one more dinner", 300 * 60_000));
    }
    assert_same(&mut early, &mut late);
}

#[test]
fn twenty_thousand_notifications_search_in_a_few_milliseconds() {
    let mut index = HistoryIndex::new(synthetic(20_000));
    let mut times = Vec::new();
    for typed in ["dinner", "deli", "paymnet", "flight delayed", "invocie", "pri"].repeat(3) {
        let page = index.search(&query(typed));
        assert!(page.total > 0 && page.items.len() == 50, "{typed}");
        times.push(page.ms);
    }
    times.sort_by(f64::total_cmp);
    eprintln!("median {:.2} ms, slowest {:.2} ms", times[times.len() / 2], times[times.len() - 1]);
    // Generous for slow machines.
    assert!(times[times.len() / 2] < 25.0, "{times:?}");
}
