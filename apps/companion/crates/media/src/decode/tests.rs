use std::time::Instant;

use super::*;
use crate::picture::Turn;
use crate::record::encode::PictureEncoder;
use crate::sps;
use crate::testing::Folder;
use crate::unit::{AccessUnit, parameter_sets};

fn opened(kind: Kind, units: &[AccessUnit]) -> Box<dyn Decoder> {
    let sets = parameter_sets(&units[0].data);
    open(kind, &sets, sps::read(&sets).unwrap()).unwrap()
}

/// The last picture as ffmpeg writes one: Y, then Cb, then Cr.
fn planar(decoder: &dyn Decoder) -> Vec<u8> {
    let picture = decoder.copy().unwrap();
    let [mut out, uv] = picture.planes;
    out.extend(uv.iter().step_by(2));
    out.extend(uv.iter().skip(1).step_by(2));
    out
}

#[test]
fn every_picture_comes_out_at_once_and_exactly() {
    let Some(folder) = Folder::new() else { return };
    // The second has a size that is not whole macroblocks.
    for (size, len, profile) in [("320x480", 320 * 480 * 3 / 2, "baseline"), ("270x602", 270 * 602 * 3 / 2, "high")] {
        let (units, raw) = folder.video(size, 40, 15, profile);
        assert_eq!((units.len(), raw.len()), (40, 40 * len));
        for kind in [Kind::System, Kind::BuiltIn] {
            let mut decoder = opened(kind, &units);
            for (i, (unit, expected)) in units.iter().zip(raw.chunks(len)).enumerate() {
                assert_eq!(decoder.decode(&unit.data), Ok(true), "{} {profile} {i}", decoder.name());
                assert!(planar(&*decoder) == expected, "{} {profile} {i} differs", decoder.name());
            }
        }
    }
}

#[test]
fn a_broken_picture_is_an_error() {
    let Some(folder) = Folder::new() else { return };
    let (units, _) = folder.video("320x480", 10, 60, "baseline");
    for kind in [Kind::System, Kind::BuiltIn] {
        let mut decoder = opened(kind, &units);
        assert_eq!(decoder.decode(&units[0].data), Ok(true));
        let mut broken = units[1].data.clone();
        // From the slice header on. Garbage further in can read as a picture.
        broken[5..].fill(0xa5);
        assert!(decoder.decode(&broken).is_err(), "{}", decoder.name());
    }
}

/// Not a check: prints how long a picture takes on this computer.
/// `cargo test -p calm-media --config 'profile.dev.package.calm-media.opt-level=3' speed -- --ignored --nocapture`
#[test]
#[ignore = "a measurement"]
fn speed() {
    let Some(folder) = Folder::new() else { return };
    for profile in ["baseline", "high"] {
        let (units, _) = folder.video("1080x2400", 300, 120, profile);
        let mut encoder = PictureEncoder::open(1080, 2400, sps::read(&parameter_sets(&units[0].data)).unwrap().color).unwrap();
        let mut encodes = Vec::new();
        for kind in [Kind::System, Kind::BuiltIn] {
            let mut decoder = opened(kind, &units);
            let mut planes = Default::default();
            let (mut decodes, mut copies) = (Vec::new(), Vec::new());
            for (i, unit) in units.iter().enumerate() {
                decodes.push(timed(|| assert_eq!(decoder.decode(&unit.data), Ok(true))));
                copies.push(timed(|| decoder.look(&mut |view| view.copy_nv12(&mut planes))));
                if kind == Kind::System {
                    let picture = decoder.copy().unwrap();
                    encodes.push(timed(|| drop(encoder.encode(&picture, Turn::None, false, i as u64 * 16_667).unwrap())));
                }
            }
            say(&format!("{} {profile}, decode", decoder.name()), decodes);
            say("  copy for the screen", copies);
        }
        say("  encode for a recording", encodes);
    }
}

fn timed(work: impl FnOnce()) -> f64 {
    let start = Instant::now();
    work();
    start.elapsed().as_secs_f64() * 1000.0
}

fn say(what: &str, mut times: Vec<f64>) {
    times.sort_by(f64::total_cmp);
    let at = |part: usize| times[(times.len() - 1) * part / 100];
    println!("{what}: median {:.2} ms, 95% {:.2} ms, worst {:.2} ms", at(50), at(95), at(100));
}
