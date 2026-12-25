//! USB mode: the same encrypted link, carried over the cable.
//!
//! When the phone is plugged in with USB debugging on and this computer has adb (Android
//! platform-tools), `adb forward tcp:0 tcp:47811` opens a local port that ends at the phone's own
//! link port. The computer dials that port like any other address and runs the same handshake, so
//! the phone's key is checked exactly as over Wi-Fi: the cable alone proves nothing. adb is only
//! looked for, never downloaded, and without it nothing changes.

mod routes;

use std::collections::HashMap;

use calm_logic::routes::CableState;
use calm_logic_host::address::PHONE_PORT;
use calm_types::bridge::OsName;

pub use self::routes::UsbRoutes;

const USB_PREFIX: &str = "usb:";

/// A dial address that means "the forwarded port `port` on this computer".
pub fn usb_host(port: u16) -> String {
    format!("{USB_PREFIX}{port}")
}

pub fn is_usb_host(host: &str) -> bool {
    host.starts_with(USB_PREFIX)
}

/// The socket address to connect to for `host`: a USB host is the forwarded port on this
/// computer's loopback.
pub fn endpoint_of(host: &str, port: u16) -> (&str, u16) {
    match host.strip_prefix(USB_PREFIX) {
        Some(forwarded) => ("127.0.0.1", forwarded.parse().ok().filter(|port| *port > 0).unwrap_or(port)),
        None => (host, port),
    }
}

/// Where adb may live, tried in order until one answers. An app opened from Finder, the Dock, at
/// login or from the Start menu does not get the shell's PATH, so the usual install spots are
/// listed by full path: the SDK named by ANDROID_HOME or ANDROID_SDK_ROOT, Android Studio's SDK,
/// Homebrew, the system package, then whatever PATH has.
pub fn adb_commands(os: OsName, env: impl Fn(&str) -> Option<String>, home: &str) -> Vec<String> {
    let env = |name| env(name).filter(|value| !value.is_empty());
    let mut sdks: Vec<String> = ["ANDROID_HOME", "ANDROID_SDK_ROOT"].into_iter().filter_map(env).collect();
    let (exe, separator, system) = match os {
        OsName::Darwin => ("adb", "/", ["/opt/homebrew/bin/adb", "/usr/local/bin/adb"].as_slice()),
        OsName::Linux => ("adb", "/", ["/usr/bin/adb", "/usr/local/bin/adb"].as_slice()),
        OsName::Win32 => ("adb.exe", "\\", [].as_slice()),
    };
    sdks.push(match os {
        OsName::Darwin => format!("{home}/Library/Android/sdk"),
        OsName::Linux => format!("{home}/Android/Sdk"),
        OsName::Win32 => format!("{}\\Android\\Sdk", env("LOCALAPPDATA").unwrap_or_else(|| format!("{home}\\AppData\\Local"))),
    });
    let from_sdk = sdks.iter().map(|sdk| [sdk.trim_end_matches(['/', '\\']), "platform-tools", exe].join(separator));
    crate::hosts::unique(from_sdk.chain(system.iter().map(|path| path.to_string())).chain([exe.to_owned()]))
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AdbDevice {
    pub serial: String,
    /// device, unauthorized, offline, no permissions, ...
    pub state: String,
    pub model: Option<String>,
}

impl AdbDevice {
    /// Whether this is a phone on a cable. Wireless debugging (an address or an mDNS name as the
    /// serial) already goes over Wi-Fi, and an emulator is no cable, so neither counts.
    pub fn is_cabled(&self) -> bool {
        let serial = &self.serial;
        !serial.starts_with("emulator-") && ![":", "._adb-tls-", "._adb._tcp"].iter().any(|wireless| serial.contains(wireless))
    }
}

/// The devices in `adb devices -l` (or `adb devices`) output.
pub fn parse_devices(output: &str) -> Vec<AdbDevice> {
    let device = |line: &str| {
        let line = line.trim();
        if ["List of devices", "*", "adb "].iter().any(|other| line.starts_with(other)) {
            return None;
        }
        let (serial, rest) = line.split_once(char::is_whitespace)?;
        let (serial, rest) = (serial.to_owned(), rest.trim_start());
        if rest.starts_with("no permissions") {
            return Some(AdbDevice { serial, state: "no permissions".into(), model: None });
        }
        let mut words = rest.split_whitespace();
        let state = words.next()?.into();
        let model = words.find_map(|word| word.strip_prefix("model:")).map(|model| model.replace('_', " "));
        Some(AdbDevice { serial, state, model })
    };
    output.lines().filter_map(device).collect()
}

/// Local port per serial of the forwards to the phone's link port, from `adb forward --list`.
pub fn parse_forwards(output: &str) -> HashMap<String, u16> {
    let link_port = format!("tcp:{PHONE_PORT}");
    let mut ports = HashMap::new();
    for line in output.lines() {
        let mut words = line.split_whitespace();
        let (Some(serial), Some(local), Some(remote)) = (words.next(), words.next(), words.next()) else { continue };
        if let Some(Ok(port)) = local.strip_prefix("tcp:").map(str::parse)
            && remote == link_port
        {
            ports.entry(serial.to_owned()).or_insert(port);
        }
    }
    ports
}

/// The local port `adb forward tcp:0 ...` printed.
pub fn parse_forward_port(output: &str) -> Option<u16> {
    output.split_whitespace().next()?.parse().ok().filter(|port| *port > 0)
}

/// A phone on the cable whose link port is forwarded.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct UsbPhone {
    pub serial: String,
    /// The phone's name from its handshake, or adb's model name until that is read.
    pub name: String,
    /// The dial address, [`usb_host`] of the forwarded port.
    pub host: String,
    /// The phone's key fingerprint, once a peek read it; how it is told apart from another phone.
    pub fingerprint: Option<String>,
}

/// What adb sees.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct UsbState {
    pub adb: bool,
    pub devices: Vec<AdbDevice>,
}

impl UsbState {
    /// The cable as Home words it while the phone is away.
    pub fn cable(&self) -> CableState {
        if !self.adb {
            return CableState::NoAdb;
        }
        let any = |state: &str| self.devices.iter().any(|device| device.is_cabled() && device.state == state);
        match () {
            () if any("device") => CableState::Device,
            () if any("unauthorized") => CableState::Unauthorized,
            () if any("no permissions") => CableState::NoPermissions,
            () if any("offline") => CableState::Offline,
            () => CableState::None,
        }
    }

    /// One line for Settings on how to use the cable, or how it is going.
    pub fn note(&self) -> &'static str {
        match self.cable() {
            CableState::NoAdb => {
                "For the shortest delay, plug the phone in with USB debugging on. Needs adb (Android platform-tools) on this computer."
            }
            CableState::Device => "Phone plugged in: used ahead of Wi-Fi and Tailscale.",
            CableState::Unauthorized => "Allow USB debugging on the phone to use the cable.",
            CableState::NoPermissions => "adb cannot open the phone. Check its USB permissions (udev rules on Linux).",
            CableState::Offline | CableState::None => {
                "For the shortest delay, plug the phone in with USB debugging on (Developer options)."
            }
        }
    }
}

/// Reads the stream `adb track-devices` prints: each message is four hex digits giving its length
/// in bytes, then that many bytes, the device list as `adb devices -l` prints it without its
/// header. The first message is the list as it is; another follows each change. Anything that is
/// not a length (an old adb's "* daemon started" line) is skipped up to its newline.
#[derive(Default)]
struct TrackParser {
    buffer: Vec<u8>,
}

impl TrackParser {
    /// The complete messages in `chunk` and what came before it.
    fn push(&mut self, chunk: &[u8]) -> Vec<String> {
        self.buffer.extend_from_slice(chunk);
        let mut out = Vec::new();
        while let Some(head) = self.buffer.first_chunk::<4>() {
            if !head.iter().all(u8::is_ascii_hexdigit) {
                match self.buffer.iter().position(|byte| *byte == b'\n') {
                    Some(newline) => drop(self.buffer.drain(..=newline)),
                    None => {
                        if self.buffer.len() > 64 * 1024 {
                            self.buffer.clear();
                        }
                        break;
                    }
                }
                continue;
            }
            let size = str::from_utf8(head).ok().and_then(|digits| usize::from_str_radix(digits, 16).ok()).unwrap_or_default();
            let Some(message) = self.buffer.get(4..4 + size) else { break };
            out.push(String::from_utf8_lossy(message).into_owned());
            self.buffer.drain(..4 + size);
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEVICES: &str = "* daemon not running; starting now at tcp:5037
* daemon started successfully
List of devices attached
0A1B2C3D4E5F6          device usb:1-1 product:oriole model:Pixel_6 device:oriole transport_id:3
R58M12ABCDE            unauthorized usb:1-2 transport_id:4
ZY22ABCD               no permissions (missing udev rules? user is in the plugdev group); see [http://developer.android.com/tools/device.html]
192.168.1.20:5555      device product:oriole model:Pixel_6 device:oriole transport_id:5
adb-0A1B2C3D-xyz._adb-tls-connect._tcp device product:oriole model:Pixel_6 device:oriole transport_id:6
emulator-5554          device product:sdk_gphone64 model:sdk_gphone64_arm64 device:emu64a transport_id:7
WIN0SERIAL\tdevice product:a52q model:SM_A525F device:a52q transport_id:8

";

    #[test]
    fn adb_is_looked_for_in_the_sdk_the_usual_spots_and_path() {
        for (os, env, home, commands) in [
            (
                OsName::Darwin,
                None,
                "/Users/me",
                ["/Users/me/Library/Android/sdk/platform-tools/adb", "/opt/homebrew/bin/adb", "/usr/local/bin/adb", "adb"].as_slice(),
            ),
            (
                OsName::Win32,
                Some(("LOCALAPPDATA", "D:\\Local")),
                "C:\\Users\\me",
                &["D:\\Local\\Android\\Sdk\\platform-tools\\adb.exe", "adb.exe"],
            ),
            (OsName::Win32, None, "C:\\Users\\me", &["C:\\Users\\me\\AppData\\Local\\Android\\Sdk\\platform-tools\\adb.exe", "adb.exe"]),
            (
                OsName::Linux,
                Some(("ANDROID_SDK_ROOT", "/sdk")),
                "/home/me",
                &["/sdk/platform-tools/adb", "/home/me/Android/Sdk/platform-tools/adb", "/usr/bin/adb", "/usr/local/bin/adb", "adb"],
            ),
        ] {
            let found = adb_commands(os, |name| env.filter(|(key, _)| *key == name).map(|(_, value)| value.into()), home);
            assert_eq!(found, commands, "{os:?}");
        }
    }

    #[test]
    fn devices_are_parsed_and_only_phones_on_a_cable_count() {
        let devices = parse_devices(DEVICES);
        let all: Vec<_> = devices.iter().map(|d| (d.serial.as_str(), d.state.as_str(), d.model.as_deref(), d.is_cabled())).collect();
        assert_eq!(
            all,
            [
                ("0A1B2C3D4E5F6", "device", Some("Pixel 6"), true),
                ("R58M12ABCDE", "unauthorized", None, true),
                ("ZY22ABCD", "no permissions", None, true),
                ("192.168.1.20:5555", "device", Some("Pixel 6"), false),
                ("adb-0A1B2C3D-xyz._adb-tls-connect._tcp", "device", Some("Pixel 6"), false),
                ("emulator-5554", "device", Some("sdk gphone64 arm64"), false),
                ("WIN0SERIAL", "device", Some("SM A525F"), true),
            ]
        );
        assert_eq!(parse_devices(""), []);
    }

    #[test]
    fn forwards_to_the_link_port_are_read_per_serial() {
        let list = "0A1B2C3D4E5F6 tcp:41234 tcp:47811\nR58M12ABCDE tcp:5000 tcp:8080\nWIN0SERIAL tcp:41300 tcp:47811\r\n";
        assert_eq!(parse_forwards(list), HashMap::from([("0A1B2C3D4E5F6".into(), 41234), ("WIN0SERIAL".into(), 41300)]));
        assert_eq!(parse_forward_port("41234\n"), Some(41234));
        assert_eq!(parse_forward_port("error: device offline\n"), None);
    }

    #[test]
    fn a_usb_address_dials_the_forwarded_port_on_this_computer() {
        assert_eq!(endpoint_of(&usb_host(41234), PHONE_PORT), ("127.0.0.1", 41234));
        assert_eq!(endpoint_of("192.168.1.20", PHONE_PORT), ("192.168.1.20", PHONE_PORT));
    }

    #[test]
    fn the_cable_as_home_and_settings_word_it() {
        let with = |devices: &[(&str, &str)]| UsbState {
            adb: true,
            devices: devices
                .iter()
                .map(|(serial, state)| AdbDevice { serial: serial.to_string(), state: state.to_string(), model: None })
                .collect(),
        };
        for (state, cable, note) in [
            (UsbState::default(), CableState::NoAdb, "Needs adb"),
            (with(&[]), CableState::None, "Developer options"),
            (with(&[("A", "offline")]), CableState::Offline, "Developer options"),
            (with(&[("A", "no permissions")]), CableState::NoPermissions, "udev rules"),
            (with(&[("A", "no permissions"), ("B", "unauthorized")]), CableState::Unauthorized, "Allow USB debugging"),
            (with(&[("A", "unauthorized"), ("B", "device")]), CableState::Device, "used ahead of Wi-Fi"),
            // Wireless debugging is not the cable.
            (with(&[("10.0.0.2:5555", "device")]), CableState::None, "Developer options"),
        ] {
            assert_eq!(state.cable(), cable, "{state:?}");
            assert!(state.note().contains(note), "{state:?}");
        }
    }

    /// One `adb track-devices` message: four hex digits of length in bytes, then the list.
    pub(super) fn message(list: &str) -> Vec<u8> {
        format!("{:04x}{list}", list.len()).into_bytes()
    }

    #[test]
    fn the_track_devices_stream_is_read_message_by_message() {
        // The length counts bytes, and an empty list is a message too: the last phone was unplugged.
        let lists = ["AAA\tdevice model:Pixel_6\n", "", "ÄÖÜ\tdevice model:Téléphone\n"];
        let all = lists.map(message).concat();
        let mut parser = TrackParser::default();
        let one_by_one: Vec<String> = all.iter().flat_map(|byte| parser.push(&[*byte])).collect();
        assert_eq!(one_by_one, lists);
        assert_eq!(TrackParser::default().push(&all), lists);
    }

    #[test]
    fn a_stray_line_in_the_track_devices_stream_is_skipped() {
        let mut parser = TrackParser::default();
        let stray = b"* daemon not running; starting now at tcp:5037\n* daemon started successfully\n";
        assert_eq!(parser.push(&[stray.as_slice(), &message("AAA\tdevice\n")].concat()), ["AAA\tdevice\n"]);
        assert!(parser.push(b"* half").is_empty());
        assert_eq!(parser.push(&[b" a line\n".as_slice(), &message("")].concat()), [""]);
    }
}
