//! One vocabulary in the words people read.

#[test]
fn copy_has_one_spelling_of_wifi_no_em_dash_and_speaks_of_calmos() {
    let src = concat!(env!("CARGO_MANIFEST_DIR"), "/src");
    for entry in std::fs::read_dir(src).unwrap() {
        let path = entry.unwrap().path();
        let text = std::fs::read_to_string(&path).unwrap();
        for (at, line) in text.lines().enumerate() {
            // The update feed's address keeps the old name.
            let words = line.replace("https://ftw.ordinity.com", "");
            for odd in ["\u{2011}", "\u{2014}", "WiFi", "Wifi ", "ftw"] {
                assert!(!words.contains(odd), "{}:{}: {odd}", path.display(), at + 1);
            }
        }
    }
}
