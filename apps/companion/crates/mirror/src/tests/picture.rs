//! The picture: that it is really drawn, and that a frame or a pointer move costs no view commit.

use calm_types::WindowKind;

use super::phone::{Phone, quiet_prefs, started, stream};

fn is_near(pixel: [u8; 3], color: [u8; 3]) -> bool {
    pixel.iter().zip(color).all(|(a, b)| a.abs_diff(b) < 24)
}

#[test]
fn a_frame_reaches_the_screen_without_a_view_commit() {
    let Some(red) = stream("color=c=0xc81e1e:size=320x704:rate=60", 6) else { return };
    let Some(blue) = stream("color=c=0x1e3cc8:size=320x704:rate=60", 24) else { return };
    let mut phone = Phone::open();
    phone.show(&red);
    let screen = phone.screen();
    let middle = (screen.x + screen.width / 2.0, screen.y + screen.height / 2.0);
    if let Some(drawn) = phone.draw() {
        let pixel = drawn.at(middle.0, middle.1);
        assert!(is_near(pixel, [0xc8, 0x1e, 0x1e]), "the picture is drawn: {pixel:?}");
    }
    // The bar over a blank top is worked out from the first pictures, which may commit once more.
    phone.live.wait(std::time::Duration::from_secs(3));
    std::thread::sleep(std::time::Duration::from_millis(700));
    phone.live.settle();

    let (commits, pictures) = (phone.live.present_view_commits(), phone.pictures());
    for unit in &blue {
        phone.send(std::slice::from_ref(unit));
        phone.live.frame(1.0 / 60.0);
    }
    assert_eq!(phone.pictures() - pictures, blue.len() as u64);
    // Reading the new colour of the top may restyle the drawn bar; that is two looks at most, never one per frame.
    let spent = phone.live.present_view_commits() - commits;
    assert!(spent <= 2, "{spent} commits for {} frames", blue.len());
    if let Some(drawn) = phone.draw() {
        let pixel = drawn.at(middle.0, middle.1);
        assert!(is_near(pixel, [0x1e, 0x3c, 0xc8]), "the newest picture is drawn: {pixel:?}");
    }
}

#[test]
fn a_black_screen_keeps_the_last_good_picture_up() {
    let Some(red) = stream("color=c=0xc81e1e:size=320x704:rate=60", 6) else { return };
    let Some(black) = stream("color=c=black:size=320x704:rate=60", 6) else { return };
    let mut phone = Phone::open();
    phone.show(&red);
    phone.until("the red is read", |phone| phone.page().watch.as_ref().unwrap().still().is_some());
    assert!(phone.page().watch.as_ref().unwrap().kept().is_none(), "its pixels wait for a black picture");
    phone.send(&black);
    phone.until("the black is seen", |phone| phone.page().share.picture.held);
    let kept = phone.page().watch.as_ref().unwrap().kept().expect("ready before the window hears of the black");
    assert_eq!(kept.size(), (320, 704));
    let screen = phone.screen();
    if let Some(drawn) = phone.draw() {
        let pixel = drawn.at(screen.x + screen.width / 2.0, screen.y + screen.height / 2.0);
        assert!(is_near(pixel, [0xc8, 0x1e, 0x1e]), "the red still shows: {pixel:?}");
    }
}

#[test]
fn a_drag_goes_to_the_phone_without_view_commits() {
    let Some(units) = stream("testsrc2=size=320x704:rate=60", 4) else { return };
    let mut phone = Phone::open();
    phone.show(&units);
    let screen = phone.screen();
    let (x, y) = ((screen.x + screen.width / 2.0) as f32, (screen.y + screen.height * 0.7) as f32);
    phone.live.pointer_move(x, y);
    phone.live.settle();
    phone.live.pointer_down(x, y);
    phone.live.settle();

    let commits = phone.live.present_view_commits();
    for step in 1..=40 {
        phone.live.pointer_move(x, y - step as f32 * 4.0);
        phone.live.frame(1.0 / 60.0);
        std::thread::sleep(std::time::Duration::from_millis(2));
    }
    assert_eq!(phone.live.present_view_commits(), commits, "a move commits nothing");
    let dot = &phone.page().hands.marks[0];
    let at = dot.at.get();
    assert!((f64::from(at[1]) - (f64::from(y) - 160.0 - screen.y)).abs() < 1.5, "the dot follows: {at:?}");

    phone.live.pointer_up(x, y - 160.0);
    phone.live.settle();
    let touches = phone.live.host.did("ControlTouch");
    assert!(touches.len() > 5, "{touches:?}");
    assert!(touches.last().unwrap().contains("Up"), "{touches:?}");
    assert_eq!(
        phone.live.host.asked::<calm_types::requests::ControlTouchDown>().len() + touches.iter().filter(|t| t.contains("Down")).count(),
        1
    );
}

#[test]
fn a_picture_turned_by_hand_is_drawn_turned() {
    // Red above, blue below.
    let two = "color=c=0xc81e1e:size=320x704:rate=60,drawbox=y=352:h=352:color=0x1e3cc8:t=fill";
    let Some(units) = stream(two, 4) else { return };
    let mut phone = Phone::with(quiet_prefs(), started(320, 704));
    phone.show(&units);
    phone
        .live
        .rt
        .update(|ui, tx| ui.take_push(WindowKind::Mirror, &calm_types::PushEvent::MirrorDo(calm_types::bridge::MirrorDo::Rotate), tx));
    phone.live.set_viewport((760.0, 440.0), 2.0);
    phone.live.settle();
    phone.send(&units);
    phone.live.settle();
    let screen = phone.screen();
    assert!(screen.width > screen.height, "{screen:?}");
    let (left, right, y) = (screen.x + screen.width * 0.25, screen.x + screen.width * 0.75, screen.y + screen.height * 0.5);
    let Some(drawn) = phone.draw() else { return };
    // Turned clockwise, what was on top is on the right.
    assert!(is_near(drawn.at(right, y), [0xc8, 0x1e, 0x1e]), "{:?} {:?}", drawn.at(left, y), drawn.at(right, y));
    assert!(is_near(drawn.at(left, y), [0x1e, 0x3c, 0xc8]), "{:?}", drawn.at(left, y));
}
