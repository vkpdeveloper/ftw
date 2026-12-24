//! What a paired phone looks like from the windows, with the people and things of `scripts/fake-phone.ts`.

use calm_logic::time::local;
use calm_logic_host::settings::defaults_for;
use calm_logic_host::shortcuts::default_shortcut;
use calm_types::bridge::{OsName, ShortcutId};
use calm_types::protocol::Feature;
use calm_types::{Millis, Snapshot};
use rune::Pixels;
use serde_json::{Value, json};

pub const PHONE_ID: &str = "fake-pixel";

const MINUTE: Millis = 60_000;
const DAY: Millis = 86_400_000;

fn ago(now: Millis, minutes: Millis) -> Millis {
    now - minutes * MINUTE
}

/// The local day `days` from today, as the phone writes it.
fn day(now: Millis, days: Millis) -> String {
    local().date(now + days * DAY).to_string()
}

fn snapshot_from(value: Value) -> Snapshot {
    serde_json::from_value(value).expect("the fixture matches the contract")
}

fn base(now: Millis) -> Value {
    let settings = defaults_for(OsName::Linux, "0".repeat(32));
    let shortcuts: serde_json::Map<String, Value> = ShortcutId::ALL
        .iter()
        .map(|id| {
            let keys = default_shortcut(*id, OsName::Linux);
            (id.to_string(), json!({ "accelerator": keys, "on": !keys.is_empty(), "default": keys, "atDefault": true }))
        })
        .collect();
    json!({
        "os": "linux", "desktopName": "Studio", "keysAvailable": true, "phones": [], "candidates": [], "settings": settings,
        "nearby": { "state": "listening", "near": false },
        "unlock": {
            "unlockSupported": true, "sudoSupported": true, "unlockOn": false, "sudoOn": false, "authSupported": true, "authOn": false,
            "authStale": false, "phoneOffersUnlock": false, "phoneOffersSudo": false,
        },
        "transfers": [], "work": [], "shortcuts": shortcuts, "barShortcuts": [], "notes": {}, "version": "1.0.0",
        "fingerprint": "3f9a 1c02 77de b410", "extensionConnected": false, "usagePhoneOff": false,
        "mirror": { "open": false, "live": false, "control": false, "sound": false, "soundChoice": false },
        "routes": [], "held": [], "update": { "kind": "idle", "checked": true },
        "saveTo": { "label": "Downloads/CalmOS", "path": "/home/me/Downloads/CalmOS", "chosen": false, "missing": false },
        "agentServer": { "on": false, "url": "http://127.0.0.1:47813/mcp" }, "plainGlass": false,
        "relay": { "signingIn": false }, "now": now,
    })
}

/// No phone paired yet, and one waiting on the same Wi-Fi.
pub fn no_phone(now: Millis) -> Snapshot {
    let mut snap = base(now);
    snap["candidates"] =
        json!([{ "key": "lan:pixel", "name": "Fake Pixel", "host": "192.168.1.20", "port": 47811, "path": "lan", "paired": false }]);
    snapshot_from(snap)
}

/// One phone, connected on Wi-Fi, that offers everything.
pub fn connected(now: Millis) -> Snapshot {
    let list = |items: Value| json!({ "items": items, "at": now });
    let mut snap = base(now);
    snap["phones"] = json!([{ "id": PHONE_ID, "name": "Fake Pixel", "path": "lan", "lastSeen": now, "connected": true }]);
    snap["transfers"] = json!([
        { "id": "f1", "name": "trip-notes.pdf", "size": 2_400_000, "done": 2_400_000, "direction": "in", "state": "done", "path": "/home/me/Downloads/CalmOS/trip-notes.pdf" },
        { "id": "f2", "name": "holiday.mp4", "size": 84_000_000, "done": 31_000_000, "direction": "out", "state": "running" },
    ]);
    snap["unlock"]["phoneName"] = json!("Fake Pixel");
    snap["unlock"]["phoneOffersUnlock"] = json!(true);
    snap["unlock"]["phoneOffersSudo"] = json!(true);
    snap["phone"] = json!({
        "id": PHONE_ID, "name": "Fake Pixel", "connected": true, "path": "lan", "features": Feature::ALL,
        "appearance": { "theme": "dark", "ink": "#d5dde2", "font": "system" },
        "device": { "battery": 76, "charging": false, "ringer": "normal", "dnd": false },
        "media": {
            "playing": true, "title": "Weightless", "artist": "Marconi Union", "appName": "Spotify", "pkg": "com.spotify.music",
            "position": 61_000, "duration": 480_000,
        },
        "liveUpdates": [], "deep": { "active": false },
        "profile": { "id": "personal", "name": "Personal", "profiles": [{ "id": "personal", "name": "Personal" }, { "id": "work", "name": "Work" }] },
        "notifications": notifications(now), "recentCalls": [],
        "sync": { "tasks": list(tasks(now)), "spends": list(spends(now)), "habits": list(habits(now)), "notes": list(notes(now)) },
    });
    snapshot_from(snap)
}

/// The same phone, gone for twenty minutes: its lists stay, nothing answers.
pub fn away(now: Millis) -> Snapshot {
    let mut snap = connected(now);
    let summary = &mut snap.phones[0];
    (summary.connected, summary.path, summary.last_seen) = (false, None, Some(ago(now, 20)));
    if let Some(phone) = &mut snap.phone {
        (phone.connected, phone.path) = (false, None);
    }
    snap.transfers.clear();
    snap
}

fn notifications(now: Millis) -> Value {
    let at = |minutes| ago(now, minutes);
    json!([
        {
            "key": "n1", "pkg": "com.whatsapp", "appName": "WhatsApp", "title": "Ananya", "text": "Are we still on for dinner?", "time": at(3),
            "canReply": true, "actions": [{ "id": "read", "title": "Mark as read" }], "silent": false,
            "messages": [
                { "sender": "Ananya", "text": "Hey!", "time": at(5) },
                { "sender": "Ananya", "text": "Are we still on for dinner?", "time": at(3) },
            ],
        },
        {
            "key": "n2", "pkg": "com.google.android.gm", "appName": "Gmail", "title": "Your order has shipped",
            "text": "Arriving Thursday. Track your package.", "time": at(22), "actions": [{ "id": "archive", "title": "Archive" }],
        },
        {
            "key": "n3", "pkg": "com.google.android.calendar", "appName": "Calendar", "title": "Design review", "text": "In 30 min, Room 4",
            "time": at(40), "silent": true,
        },
        {
            "key": "n4", "pkg": "com.slack", "appName": "Slack", "title": "#launch", "text": "Rahul: build is green, shipping at 5",
            "time": at(70), "canReply": true,
        },
    ])
}

fn tasks(now: Millis) -> Value {
    let task = |id: &str, text: &str, days: Millis, order: Millis, time: Option<&str>, done: Option<Millis>| {
        let mut task = json!({
            "id": id, "text": text, "done": done.is_some(), "createdAt": ago(now, 300 - order), "completedAt": done.map(|minutes| ago(now, minutes)),
            "order": order, "rolledFrom": null, "rolledTo": null, "date": day(now, days),
        });
        if let Some(time) = time {
            task["time"] = json!(time);
        }
        task
    };
    let long = "Reply to the landlord about the lease renewal and ask whether the parking spot is still included";
    json!([
        task("k1", "Send the invoice", 0, 0, Some("11:00"), None),
        task("k2", "Book train tickets", 0, 1, None, None),
        task("k3", "Water the plants", 0, 2, None, Some(30)),
        task("k4", long, 0, 3, None, None),
        task("k5", "Pick up dry cleaning", 0, 4, None, Some(90)),
        task("k6", "Call mom", 1, 0, Some("21:00"), None),
        task("k7", "Dentist", 3, 0, Some("16:00"), None),
        task("k8", "Pay credit card bill", 3, 1, None, None),
        task("k9", "Plan the weekend trip", 6, 0, None, None),
    ])
}

fn spends(now: Millis) -> Value {
    [
        (450, "Food", "Blue Tokai", "Coffee", 0, 9),
        (1299, "Shopping", "Amazon", "", 0, 12),
        (220, "Travel", "Uber", "Ride home", 1, 20),
        (860, "Food", "Swiggy", "Dinner", 2, 21),
        (2400, "Bills", "Airtel", "Broadband", 4, 13),
        (180, "Travel", "Namma Metro", "", 6, 9),
        (3200, "Groceries", "BigBasket", "", 8, 13),
        (540, "Food", "Blue Tokai", "", 9, 10),
        (1500, "Health", "Apollo Pharmacy", "", 12, 13),
        (999, "Shopping", "", "Gift", 15, 13),
        (7600, "Bills", "BESCOM", "Electricity", 18, 13),
        (650, "Food", "Swiggy", "", 22, 20),
        (300, "Travel", "Uber", "", 27, 13),
    ]
    .iter()
    .enumerate()
    .map(|(i, (amount, category, merchant, remark, days, hour))| {
        json!({
            "id": format!("s{}", i + 1), "amount": amount, "currency": "INR", "category": category, "merchant": merchant, "remark": remark,
            "day": day(now, -days), "time": now - days * DAY - (13 - hour) * 60 * MINUTE,
        })
    })
    .collect()
}

fn habits(now: Millis) -> Value {
    let every = [1, 2, 3, 4, 5, 6, 7];
    let today = i64::from(local().date(now).weekday().to_monday_one_offset());
    let other: Vec<i64> = (1..=5).filter(|day| *day != today).collect();
    let habit = |id: &str, name: &str, order: i32, days: Value, done: bool, can_tap: bool, (did, of): (i32, i32)| {
        json!({
            "id": id, "name": name, "startDate": day(now, -Millis::from(of)), "enabled": true, "order": order, "daysOfWeek": days,
            "doneToday": done, "canTapToday": can_tap, "doneDays": did, "elapsedDays": of,
        })
    };
    let mut paused = habit("h5", "Journal", 4, json!(every), false, false, (9, 30));
    paused["enabled"] = json!(false);
    json!([
        habit("h1", "Read 20 pages", 0, json!(every), false, true, (28, 40)),
        habit("h2", "Walk", 1, json!(every), true, false, (25, 31)),
        habit("h3", "No phone after 10", 2, json!([today]), false, true, (3, 3)),
        habit("h4", "Stretch", 3, json!(other), false, false, (12, 18)),
        paused,
    ])
}

fn notes(now: Millis) -> Value {
    json!([
        { "id": "2026-11-08-201500.md", "text": "Wi-Fi at the studio: calm-guest", "updated": ago(now, 60 * 30) },
        { "id": "2026-11-10-091000.md", "text": "Gift ideas: a plant, a good pen, the blue notebook", "updated": ago(now, 60 * 3) },
        { "id": "2026-11-05-180000.md", "text": "Books to read\n- The Overstory\n- Piranesi\n- Four Thousand Weeks", "updated": ago(now, 60 * 24 * 5) },
    ])
}

const APPS: [(&str, &str); 12] = [
    ("com.whatsapp", "WhatsApp"),
    ("com.google.android.gm", "Gmail"),
    ("com.spotify.music", "Spotify"),
    ("com.google.android.apps.maps", "Maps"),
    ("com.android.chrome", "Chrome"),
    ("com.google.android.calendar", "Calendar"),
    ("in.swiggy.android", "Swiggy"),
    ("com.ubercab", "Uber"),
    ("org.telegram.messenger", "Telegram"),
    ("com.google.android.youtube", "YouTube"),
    ("com.google.android.apps.photos", "Photos"),
    ("com.slack", "Slack"),
];

const ROOT: &str = "/storage/emulated/0";

fn entry(now: Millis, folder: &str, name: &str, size: u64, mime: Option<&str>, minutes: Millis) -> Value {
    json!({ "name": name, "path": format!("{folder}/{name}"), "dir": mime.is_none(), "size": size, "modified": ago(now, minutes), "mime": mime })
}

fn listing(now: Millis, path: &str) -> Vec<Value> {
    let folder = |name, minutes| entry(now, path, name, 0, None, minutes);
    let file = |name, size, mime, minutes| entry(now, path, name, size, Some(mime), minutes);
    match path.strip_prefix(ROOT) {
        Some("") => {
            vec![folder("DCIM", 200), folder("Documents", 900), folder("Download", 90), folder("Music", 9000), folder("Pictures", 4000)]
        }
        Some("/Download") => vec![
            folder("Invoices", 3000),
            file("notes.txt", 35, "text/plain", 90),
            file("trip.csv", 47, "text/csv", 400),
            file("archive.bin", 6 * 1024 * 1024, "application/octet-stream", 1500),
        ],
        Some("/Documents") => vec![file("readme.md", 72, "text/markdown", 900), file("ticket.pdf", 48_200, "application/pdf", 2000)],
        Some("/DCIM") => (0..6).map(|i| entry(now, path, &photo_name(i), 2_400_000, Some("image/jpeg"), i * 170 + 8)).collect(),
        _ => Vec::new(),
    }
}

fn photo_name(i: Millis) -> String {
    format!("IMG_2026110{}_{}.jpg", i % 9 + 1, 1000 + i)
}

fn sms(now: Millis) -> [Value; 6] {
    let text = |id: &str, thread: &str, address: &str, body: &str, minutes, out: bool| json!({ "id": id, "threadId": thread, "address": address, "body": body, "time": ago(now, minutes), "out": out });
    let (mom, rahul) = ("+919800000001", "+919800000002");
    [
        text("m1", "t1", mom, "Did you eat?", 60, false),
        text("m2", "t1", mom, "Yes, just now", 55, true),
        text("m3", "t1", mom, "Call me when you are free", 12, false),
        text("m4", "t2", "AX-HDFCBK", "Rs 450.00 spent on your card at Blue Tokai", 95, false),
        text("m5", "t3", rahul, "Dinner tomorrow?", 60 * 27, true),
        text("m6", "t3", rahul, "See you at 7", 60 * 26, false),
    ]
}

fn calls(now: Millis) -> Value {
    json!([
        { "callId": "c1", "number": "+91 98000 00011", "name": "Mom", "type": "missed", "time": ago(now, 20), "duration": 0, "new": true },
        { "callId": "c2", "number": "+91 98000 00011", "name": "Mom", "type": "missed", "time": ago(now, 25), "duration": 0 },
        { "callId": "c3", "number": "555 0100", "type": "out", "time": ago(now, 180), "duration": 252_000 },
        { "callId": "c4", "number": "", "hidden": true, "type": "rejected", "time": ago(now, 26 * 60), "duration": 0 },
        { "callId": "c5", "number": "555 0177", "name": "Ben", "type": "in", "time": ago(now, 50 * 60), "duration": 45_000, "video": true },
    ])
}

fn chat(now: Millis, id: &str) -> Option<Value> {
    let (first, then) = (ago(now, 60 * 5), ago(now, 60 * 30));
    match id {
        "c1" => Some(json!([
            {
                "role": "user", "text": "Ideas for a quiet weekend near Bangalore? This is the view I liked last time.", "time": first - 9000,
                "attachments": [
                    { "id": "a1.jpg", "kind": "image", "name": "IMG_2041.jpg", "mime": "image/jpeg", "size": 412_000, "w": 1600, "h": 1200 },
                    { "id": "a2.md", "kind": "file", "name": "packing.md", "mime": "text/markdown", "size": 56 },
                ],
            },
            {
                "role": "step", "kind": "thought", "label": "Picking calm places", "detail": "Short drives, little crowd, cool weather.",
                "state": "done", "time": first - 7200,
            },
            { "role": "step", "kind": "tool", "label": "Checked the web", "state": "done", "time": first - 3000 },
            { "role": "assistant", "text": "ooh that view is lovely. three easy picks:", "time": first },
            {
                "role": "assistant",
                "text": "- **Coorg** for coffee estates and slow mornings\n- **Kabini** for a river stay and a safari\n- **Chikmagalur** for short hikes and cool air",
                "time": first, "sources": ["https://www.karnatakatourism.org/"],
            },
        ])),
        "c2" => Some(json!([
            { "role": "user", "text": "Simple pasta for two with what is in the fridge: spinach, garlic, cheese", "time": then - MINUTE },
            {
                "role": "assistant", "time": then,
                "text": "Boil 200 g pasta. Soften 3 cloves of garlic in olive oil, wilt the spinach, toss in the pasta with a splash of its water and the cheese. Pepper and done.",
            },
        ])),
        _ => None,
    }
}

/// Minutes per app on `days` days, today last; the same day gives the same numbers.
fn screen_time(now: Millis, days: Millis) -> Value {
    const USED: [(&str, &str, i64); 5] = [
        ("com.whatsapp", "WhatsApp", 38),
        ("com.google.android.youtube", "YouTube", 52),
        ("com.android.chrome", "Chrome", 24),
        ("com.spotify.music", "Spotify", 12),
        ("com.slack", "Slack", 18),
    ];
    let on = |back: Millis| {
        let date = local().date(now - back * DAY);
        let wobble = |n: i64| (n * (6 + (i64::from(date.day()) * 13 + n) % 9) / 10).max(1);
        let apps: Vec<_> = USED.iter().map(|(pkg, label, n)| json!({ "pkg": pkg, "label": label, "minutes": wobble(*n) })).collect();
        json!({ "date": date.to_string(), "apps": apps })
    };
    (0..days).rev().map(on).collect()
}

/// What the phone says to a request, or `None` when it does not know it. Changes answer without changing anything.
pub(super) fn answer(t: &str, params: &Value, now: Millis) -> Option<Value> {
    let text = |name: &str| params[name].as_str().unwrap_or_default();
    let limit = |or: u64| params["limit"].as_u64().unwrap_or(or) as usize;
    Some(match t {
        "notif.list" => json!({ "items": notifications(now) }),
        "sms.threads" => json!({ "threads": [
            { "threadId": "t1", "address": "+919800000001", "name": "Mom", "snippet": "Call me when you are free", "time": ago(now, 12), "unread": true },
            { "threadId": "t2", "address": "AX-HDFCBK", "snippet": "Rs 450.00 spent on your card at Blue Tokai", "time": ago(now, 95), "unread": false },
            { "threadId": "t3", "address": "+919800000002", "name": "Rahul", "snippet": "See you at 7", "time": ago(now, 60 * 26), "unread": false },
        ] }),
        "sms.messages" => {
            let ours: Vec<_> = sms(now).into_iter().filter(|message| message["threadId"] == text("threadId")).collect();
            json!({ "messages": ours })
        }
        "sms.read" => json!({ "how": "app" }),
        "contacts.search" => {
            let asked = text("q").to_lowercase();
            let people = [
                ("Ananya Rao", vec!["+91 98000 00011"]),
                ("Mom", vec!["+91 98000 00001"]),
                ("Rahul Mehta", vec!["+91 98000 00002", "+91 22 4000 0002"]),
                ("Riya", vec!["+91 98000 00013"]),
            ];
            let found = people.iter().filter(|(name, _)| name.to_lowercase().contains(&asked));
            json!({ "contacts": found.map(|(name, numbers)| json!({ "name": name, "numbers": numbers })).collect::<Vec<_>>() })
        }
        "calllog.list" => json!({ "calls": calls(now) }),
        "photos.recent" => {
            let before = params["before"].as_i64().unwrap_or(Millis::MAX);
            let photos = (0..18).map(|i| {
                json!({ "id": format!("p{}", i + 1), "name": photo_name(i), "time": ago(now, i * 170 + 8), "width": 1600, "height": 1200, "size": 2_400_000 })
            });
            let video = json!({
                "id": "video:1", "name": "VID_20261113_0915.mp4", "time": ago(now, 95), "width": 1280, "height": 720, "size": 9_000_000,
                "kind": "video", "duration": 12_000, "mime": "video/mp4",
            });
            let mut all: Vec<Value> = photos.chain([video]).filter(|photo| photo["time"].as_i64() < Some(before)).collect();
            all.sort_by_key(|photo| std::cmp::Reverse(photo["time"].as_i64()));
            all.truncate(limit(60));
            json!({ "photos": all })
        }
        "files.roots" => {
            json!({ "roots": [{ "path": ROOT, "name": "Internal storage", "free": 41_200_000_000_u64, "total": 128_000_000_000_u64 }] })
        }
        "files.list" => json!({ "path": text("path"), "entries": listing(now, text("path")) }),
        "files.recent" => {
            let mut files = [listing(now, &format!("{ROOT}/Download")), listing(now, &format!("{ROOT}/Documents"))].concat();
            files.retain(|file| file["dir"] == false);
            json!({ "entries": files })
        }
        "files.search" => {
            let asked = text("q").to_lowercase();
            let mut files = ["", "/Download", "/Documents", "/DCIM"].map(|folder| listing(now, &format!("{ROOT}{folder}"))).concat();
            files.retain(|file| file["name"].as_str().is_some_and(|name| name.to_lowercase().contains(&asked)));
            json!({ "entries": files })
        }
        "files.usage" => json!({
            "path": text("path"), "total": 86_800_000_000_u64, "trash": 0, "biggest": listing(now, &format!("{ROOT}/DCIM")),
            "items": listing(now, ROOT).into_iter().zip([41_u64, 1, 12, 9, 23]).map(|(mut item, gigabytes)| {
                item["size"] = json!(gigabytes * 1_000_000_000);
                item["files"] = json!(gigabytes * 100);
                item
            }).collect::<Vec<_>>(),
        }),
        "files.trashed" => json!({ "items": [] }),
        "device.status" => json!({ "battery": 76, "charging": false, "ringer": "normal", "dnd": false }),
        "device.volume" => json!({ "level": 7, "min": 0, "max": 15 }),
        "device.glance" => json!({ "nextAlarm": now + 9 * 60 * MINUTE, "steps": 6240, "battery": 76, "charging": false, "deep": false }),
        "launcher.caps" => json!({ "screens": ["notifications", "apps", "search", "tasks", "settings"], "dndAccess": true }),
        "apps.list" => json!({ "apps": APPS.map(|(pkg, label)| json!({ "pkg": pkg, "label": label })) }),
        "app.shortcuts" => match text("pkg") {
            "com.whatsapp" => json!({ "shortcuts": [{ "id": "ananya", "label": "Ananya" }, { "id": "camera", "label": "Camera" }] }),
            "com.google.android.apps.maps" => {
                json!({ "shortcuts": [{ "id": "home", "label": "Home" }, { "id": "work", "label": "Work" }] })
            }
            _ => json!({ "shortcuts": [] }),
        },
        "deep.state" => json!({ "active": false }),
        "sync.list" => json!({ "items": match text("kind") {
            "tasks" => tasks(now),
            "spends" => spends(now),
            "habits" => habits(now),
            _ => notes(now),
        } }),
        "sync.upsert" => json!({ "item": params["item"] }),
        "screentime.days" => json!({ "days": screen_time(now, params["days"].as_i64().unwrap_or(7).min(7)) }),
        "assistant.ask" => json!({ "text": "Here you go." }),
        "chats.list" => json!({ "bot": "Ponshi", "chats": [
            { "id": "c1", "title": "Weekend trip ideas", "updated": ago(now, 60 * 5) },
            { "id": "c2", "title": "Pasta for two", "updated": ago(now, 60 * 30) },
        ] }),
        "chats.get" => json!({ "messages": chat(now, text("chatId"))? }),
        "notif.reply" | "notif.action" | "sms.send" | "mms.send" | "call.answer" | "call.decline" | "call.dial" | "ringer.set"
        | "dnd.set" | "find.ring" | "media.control" | "app.open" | "launcher.open" | "deep.start" | "deep.end" | "profile.set"
        | "sync.delete" => json!({}),
        _ => return None,
    })
}

/// A picture for an image id: an app's rounded square, or a soft photo, always the same for the same id.
pub(super) fn picture(id: &str, app: bool) -> Vec<u8> {
    let hue = id.bytes().fold(7_u32, |hue, byte| (hue * 31 + u32::from(byte)) % 360) as f32;
    let (w, h) = if app { (96_u32, 96_u32) } else { (256, 192) };
    let mut rgba = Vec::with_capacity((w * h * 4) as usize);
    for (x, y) in (0..h).flat_map(|y| (0..w).map(move |x| (x as f32, y as f32))) {
        let (dx, dy) = ((x - 48.0) / 44.0, (y - 48.0) / 44.0);
        rgba.extend(match app {
            true if dx.powi(4) + dy.powi(4) > 1.0 => [0; 4],
            true if dx.hypot(dy) < 0.44 => [255, 255, 255, 235],
            true => hsl(hue, 0.5, 0.45),
            false => hsl(hue + x / w as f32 * 40.0, 0.45, 0.35 + y / h as f32 * 0.3),
        });
    }
    Pixels::from_rgba(w, h, rgba).to_png().expect("a plain picture encodes")
}

fn hsl(hue: f32, s: f32, l: f32) -> [u8; 4] {
    let part = |n: f32| {
        let k = (n + hue / 30.0) % 12.0;
        ((l - s * l.min(1.0 - l) * (k - 3.0).min(9.0 - k).clamp(-1.0, 1.0)) * 255.0).round() as u8
    };
    [part(0.0), part(8.0), part(4.0), 255]
}
