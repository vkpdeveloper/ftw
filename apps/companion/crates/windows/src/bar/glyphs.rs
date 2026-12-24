//! What a row's glyph draws, and the bar's own two shapes.

use calm_logic_bar::Glyph;
use calm_ui::icons::*;
use rune::Icon;

/// The phone bar's spark: a four-point star.
pub static SPARK: Icon = Icon {
    name: "spark",
    view: 16.0,
    body: r#"<path d="M8 0Q9.76 6.24 16 8Q9.76 9.76 8 16Q6.24 9.76 0 8Q6.24 6.24 8 0Z" fill="currentColor"/>"#,
};

/// Hugeicons' `Clipboard`, which the kit has no copy of.
static CLIPBOARD: Icon = Icon {
    name: "clipboard",
    view: 24.0,
    body: r#"<path d="M17.0235 3.03358L16.0689 2.77924C13.369 2.05986 12.019 1.70018 10.9555 2.31074C9.89196 2.9213 9.53023 4.26367 8.80678 6.94841L7.78366 10.7452C7.0602 13.4299 6.69848 14.7723 7.3125 15.8298C7.92652 16.8874 9.27651 17.247 11.9765 17.9664L12.9311 18.2208C15.631 18.9401 16.981 19.2998 18.0445 18.6893C19.108 18.0787 19.4698 16.7363 20.1932 14.0516L21.2163 10.2548C21.9398 7.57005 22.3015 6.22768 21.6875 5.17016C21.0735 4.11264 19.7235 3.75295 17.0235 3.03358Z" stroke="currentColor" stroke-width="1.5" fill="none"/><path d="M16.8538 7.43306C16.8538 8.24714 16.1901 8.90709 15.3714 8.90709C14.5527 8.90709 13.889 8.24714 13.889 7.43306C13.889 6.61898 14.5527 5.95904 15.3714 5.95904C16.1901 5.95904 16.8538 6.61898 16.8538 7.43306Z" stroke="currentColor" stroke-width="1.5" fill="none"/><path d="M12 20.9463L11.0477 21.2056C8.35403 21.9391 7.00722 22.3059 5.94619 21.6833C4.88517 21.0608 4.52429 19.6921 3.80253 16.9547L2.78182 13.0834C2.06006 10.346 1.69918 8.97731 2.31177 7.89904C2.84167 6.96631 4 7.00027 5.5 7.00015" stroke="currentColor" stroke-linecap="round" stroke-width="1.5" fill="none"/>"#,
};

pub fn icon_of(glyph: Glyph) -> &'static Icon {
    match glyph {
        Glyph::Ring | Glyph::Phone => &SMART_PHONE_01,
        Glyph::Dnd => &MOON_02,
        Glyph::Ringer => &VIBRATE,
        Glyph::Deep => &TARGET_02,
        Glyph::Camera => &CAMERA_01,
        Glyph::Scan => &DOCUMENT_VALIDATION,
        Glyph::Volume => &VOLUME_HIGH,
        Glyph::Media => &MUSIC_NOTE_01,
        Glyph::Profile => &USER_CIRCLE,
        Glyph::Page => &HOME_01,
        Glyph::Screen => &COMPUTER_PHONE_SYNC,
        Glyph::Clipboard => &CLIPBOARD,
        Glyph::File => &FILE_01,
        Glyph::Code => &KEY_01,
        Glyph::Photo => &IMAGE_01,
        Glyph::Link => &LINK_01,
        Glyph::Notification => &NOTIFICATION_03,
        Glyph::Note => &NOTE_01,
        Glyph::Task => &TASK_DONE_01,
        Glyph::Chat => &BUBBLE_CHAT,
        Glyph::Spend => &MONEY_01,
        Glyph::Habit => &CHECKMARK_CIRCLE_02,
        Glyph::Calc => &CALCULATOR_01,
        Glyph::Battery => &BATTERY_FULL,
        Glyph::Time => &CLOCK_01,
        Glyph::Call => &CALL_02,
        Glyph::Ponshi => &AI_BRAIN_01,
        Glyph::Pin => &PIN,
        Glyph::Copy => &COPY_01,
        Glyph::Hide => &VIEW_OFF,
        Glyph::Torch => &FLASHLIGHT,
        Glyph::Lock => &SQUARE_LOCK_01,
        Glyph::Screenshot => &CROP,
        Glyph::Panel => &SLIDERS_HORIZONTAL,
        Glyph::Recents => &LAYERS_01,
        Glyph::Wifi => &WIFI_01,
        Glyph::Bluetooth => &BLUETOOTH,
        Glyph::Internet => &GLOBE,
        Glyph::Alarm => &ALARM_CLOCK,
        Glyph::Timer => &TIMER_02,
        Glyph::Steps => &FOOTPRINTS,
        Glyph::Contact => &CONTACT_01,
        Glyph::Folder => &FOLDER_01,
        Glyph::Text => &MESSAGE_01,
        Glyph::Reply => &MAIL_REPLY_01,
        Glyph::Missed => &CALL_MISSED_01,
        Glyph::Keyboard => &KEYBOARD,
    }
}
