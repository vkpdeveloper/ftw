//! Real streams for the tests, made by ffmpeg in a folder of their own. A computer without ffmpeg
//! skips the tests that need one.

use std::path::PathBuf;
use std::process::Command;
use std::sync::atomic::{AtomicU32, Ordering};

use crate::unit::{AccessUnit, NAL_IDR, NAL_SPS, nal_kind, nal_units};

pub(crate) struct Folder(PathBuf);

impl Folder {
    /// `None` without ffmpeg.
    pub fn new() -> Option<Self> {
        static NEXT: AtomicU32 = AtomicU32::new(0);
        if Command::new("ffmpeg").arg("-version").output().is_err() {
            eprintln!("skipped: no ffmpeg");
            return None;
        }
        let path = std::env::temp_dir().join(format!("calm-media-{}-{}", std::process::id(), NEXT.fetch_add(1, Ordering::Relaxed)));
        std::fs::create_dir_all(&path).unwrap();
        Some(Self(path))
    }

    pub fn write(&self, name: &str, bytes: &[u8]) {
        std::fs::write(self.0.join(name), bytes).unwrap();
    }

    /// Runs a tool here and gives what it printed. It must have nothing to complain about.
    pub fn run(&self, tool: &str, args: &str) -> Vec<u8> {
        let out = Command::new(tool).args(["-v", "error"]).args(args.split_whitespace()).current_dir(&self.0).output().unwrap();
        assert!(out.status.success() && out.stderr.is_empty(), "{tool} {args}: {}", String::from_utf8_lossy(&out.stderr));
        out.stdout
    }

    /// A moving test picture at 60 a second, with a key frame every `gop`, and what each frame decodes to (4:2:0).
    pub fn video(&self, size: &str, frames: u32, gop: u32, profile: &str) -> (Vec<AccessUnit>, Vec<u8>) {
        let encode = format!(
            "-y -f lavfi -i testsrc2=size={size}:rate=60 -frames:v {frames} -pix_fmt yuv420p -c:v libx264 -profile:v {profile} \
             -preset veryfast -b:v 8M -g {gop} -bf 0 -x264-params aud=1:slices=1:scenecut=0:repeat-headers=1 -f h264 video.h264"
        );
        self.run("ffmpeg", &encode);
        let stream = std::fs::read(self.0.join("video.h264")).unwrap();
        let raw = self.run("ffmpeg", "-i video.h264 -f rawvideo -pix_fmt yuv420p -");
        (split(&stream), raw)
    }

    /// A tone in stereo as AAC-LC, each frame a unit, the first one the config as the phone sends it.
    pub fn sound(&self, seconds: f64) -> Vec<AccessUnit> {
        self.run(
            "ffmpeg",
            &format!("-y -f lavfi -i sine=frequency=440:sample_rate=48000:duration={seconds} -ac 2 -c:a aac -f adts sound.aac"),
        );
        let stream = std::fs::read(self.0.join("sound.aac")).unwrap();
        let mut units = vec![AccessUnit { key: false, config: true, pts_us: 0, data: vec![0x11, 0x90] }];
        let mut rest = &stream[..];
        while rest.len() > 7 {
            let len = usize::from(rest[3] & 3) << 11 | usize::from(rest[4]) << 3 | usize::from(rest[5] >> 5);
            let pts_us = (units.len() as u64 - 1) * 1024 * 1_000_000 / 48_000;
            units.push(AccessUnit { key: false, config: false, pts_us, data: rest[7..len].to_vec() });
            rest = &rest[len..];
        }
        units
    }
}

impl Drop for Folder {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

/// Access units, each starting with a delimiter, flagged as the phone flags them.
pub(crate) fn split(stream: &[u8]) -> Vec<AccessUnit> {
    let mut units: Vec<AccessUnit> = Vec::new();
    for nal in nal_units(stream) {
        if nal_kind(nal) == 9 {
            let pts_us = units.len() as u64 * 1_000_000 / 60;
            units.push(AccessUnit { key: false, config: false, pts_us, data: Vec::new() });
            continue;
        }
        let unit = units.last_mut().unwrap();
        unit.key |= nal_kind(nal) == NAL_IDR;
        unit.config |= nal_kind(nal) == NAL_SPS;
        unit.data.extend_from_slice(&[0, 0, 0, 1]);
        unit.data.extend_from_slice(nal);
    }
    units
}
