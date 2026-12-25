use super::*;
#[cfg(unix)]
use crate::testing::until;
use crate::testing::{FakeFrames, FakePeer, Scratch};
use serde_json::json;

struct Fake {
    peer: Arc<FakePeer>,
    frames: Arc<FakeFrames>,
    copies: Mutex<bool>,
    said: Mutex<Vec<String>>,
    offers: Mutex<Vec<FileOffer>>,
    video: Mutex<Vec<u8>>,
}

impl CameraHost for Fake {
    fn peer(&self) -> Option<Phone> {
        Some(self.peer.clone())
    }
    fn show_window(&self) {}
    fn receive(&self, _: &Phone, offer: FileOffer) -> Boxed<Option<PathBuf>> {
        let path = Path::new("/saved").join(&offer.name);
        lock(&self.offers).push(offer);
        Box::pin(async move { Some(path) })
    }
    fn copy_image(&self, _: &Path) -> Boxed<bool> {
        let copies = *lock(&self.copies);
        Box::pin(async move { copies })
    }
    fn copy_file(&self, file: &Path) -> Boxed<bool> {
        self.copy_image(file)
    }
    fn save_folder(&self) -> String {
        "Downloads/CalmOS".to_owned()
    }
    fn notice(&self, title: &str, body: &str, _: &Path) {
        lock(&self.said).push(format!("{title}: {body}"));
    }
    fn used(&self, feature: UsageFeature, _: UsageSource) {
        lock(&self.said).push(feature.to_string());
    }
    fn push(&self, event: PushEvent) {
        lock(&self.said).push(format!("{event:?}"));
    }
    fn video(&self, bytes: &[u8]) {
        lock(&self.video).extend_from_slice(bytes);
    }
    fn frames(&self) -> Arc<dyn FrameSource> {
        self.frames.clone()
    }
}

fn bench(dir: &Scratch, ffmpeg: &str) -> (PhoneCamera, Arc<Fake>, Phone) {
    let peer = FakePeer::new(1);
    let started = json!({
        "rotation": 90, "facing": "back", "torch": false, "hasTorch": true, "canSwitch": true, "stream": 5, "width": 1280, "height": 720,
        "codec": "h264", "keyFrames": true,
    });
    peer.answer("camera.start", started);
    let phone: Phone = peer.clone();
    let host = Arc::new(Fake {
        peer,
        frames: Arc::default(),
        copies: Mutex::new(true),
        said: Mutex::default(),
        offers: Mutex::default(),
        video: Mutex::default(),
    });
    (PhoneCamera::new(host.clone(), VirtualCamera::fake(dir, ffmpeg)), host, phone)
}

fn said(host: &Fake) -> Vec<String> {
    std::mem::take(&mut *lock(&host.said))
}

#[test]
fn a_capture_is_only_ever_a_jpeg_or_a_pdf() {
    for (mode, name, mime, file) in [
        (ShotMode::Photo, "IMG_1.jpg", "image/jpeg", Some("IMG_1.jpg")),
        (ShotMode::Photo, "../../run me.sh", "image/jpeg", Some("run me.jpg")),
        (ShotMode::Photo, "", "image/jpeg", Some("Photo.jpg")),
        (ShotMode::Photo, "a.pdf", "application/pdf", None),
        (ShotMode::Document, "Bill: “März”.pdf", "application/pdf", Some("Bill_ _März_.pdf")),
        (ShotMode::Document, "..", "application/pdf", Some("Scan.pdf")),
        (ShotMode::Document, "x.svg", "image/svg+xml", None),
    ] {
        assert_eq!(capture_file(mode, name, mime).as_deref(), file, "{name}");
    }
}

#[tokio::test]
async fn a_photo_is_saved_and_copied_and_a_scan_says_its_pages() {
    let dir = Scratch::new();
    let (camera, host, _) = bench(&dir, "");
    let shot =
        |mime: &str, mode: &str, pages: u32| json!({ "stream": 4, "name": "a", "size": 9, "mime": mime, "mode": mode, "pages": pages });
    host.peer.answer("camera.capture", shot("image/jpeg", "photo", 1));
    let saved = camera.shot(ShotMode::Photo, UsageSource::Main).await.unwrap();
    assert_eq!(
        saved,
        ShotSaved { name: "a.jpg".into(), path: Path::new("/saved").join("a.jpg").display().to_string(), copied: Some("image".into()) }
    );
    assert_eq!(said(&host), ["camera_photo", "Photo copied: Paste it anywhere. It is in Downloads/CalmOS too."]);

    host.peer.answer("camera.capture", shot("application/pdf", "document", 3));
    camera.shot(ShotMode::Document, UsageSource::Main).await.unwrap();
    assert_eq!(said(&host)[1], "3-page scan saved: In Downloads/CalmOS, and copied to paste into a folder.");
    *lock(&host.copies) = false;
    assert_eq!(camera.shot(ShotMode::Document, UsageSource::Main).await.unwrap().copied, None);
    assert_eq!(said(&host)[1], "3-page scan saved: In Downloads/CalmOS");

    host.peer.answer("camera.capture", shot("text/html", "photo", 1));
    let refused = camera.shot(ShotMode::Photo, UsageSource::Main).await.unwrap_err();
    assert_eq!(refused.msg, "The phone sent something other than a photo or scan");
    assert_eq!(lock(&host.offers).len(), 3);
}

#[tokio::test]
async fn the_live_camera_goes_to_its_window_until_either_side_ends_it() {
    let dir = Scratch::new();
    let (camera, host, phone) = bench(&dir, "");
    let start = || camera.start(Some(Facing::Front), Some(1280), UsageSource::Camera);
    // The window closed while the phone asked.
    assert_eq!(start().await.unwrap_err().msg, "The camera window is closed");
    assert!(host.peer.heard_t("camera.stop"));

    camera.open();
    start().await.unwrap();
    assert!(camera.busy_with(&phone));
    assert_eq!(host.peer.heard().last().unwrap()["params"], json!({ "facing": "front", "maxSize": 1280 }));
    host.peer.feed(5, b"video");
    assert_eq!(*lock(&host.video), b"video");
    said(&host);

    let turned = json!({ "t": "camera.state", "rotation": 270, "facing": "front", "torch": false, "hasTorch": true, "canSwitch": true });
    camera.on_message(&(FakePeer::new(2) as Phone), &turned);
    assert!(said(&host).is_empty());
    camera.on_message(&phone, &turned);
    assert!(said(&host)[0].contains("rotation: 270"));
    camera.on_message(&phone, &json!({ "t": "camera.stop" }));
    assert_eq!(said(&host), ["VideoStop"]);
    assert!(!camera.busy_with(&phone));

    start().await.unwrap();
    camera.closed();
    assert!(!said(&host).iter().any(|line| line.contains("VideoStop")));
    assert_eq!(host.peer.heard().last().unwrap(), &json!({ "t": "camera.stop" }));
}

#[cfg(unix)]
#[tokio::test]
async fn meeting_apps_get_the_camera_while_it_is_live() {
    let dir = Scratch::new();
    let (camera, host, phone) = bench(&dir, r#"[ "$2" = -version ] && exit 0; echo "$*" >> "$root/args"; cat > /dev/null"#);
    assert!(camera.set_virtual(true).await.on);
    assert!(!host.frames.watched());
    camera.open();
    camera.start(None, None, UsageSource::Camera).await.unwrap();
    assert!(host.frames.watched());
    host.frames.send(1);
    until("ffmpeg", || dir.join("args").exists()).await;
    let args = std::fs::read_to_string(dir.join("args")).unwrap();
    assert!(args.contains("transpose=clock,") && args.trim().ends_with("dev/video10"));
    camera.on_message(&phone, &json!({ "t": "camera.stop" }));
    assert!(!host.frames.watched());

    // ffmpeg quitting turns it off, and says why.
    std::fs::write(dir.join("ffmpeg.sh"), "[ \"$2\" = -version ] && exit 0; echo 'Device busy' >&2; exit 1").unwrap();
    camera.start(None, None, UsageSource::Camera).await.unwrap();
    said(&host);
    until("the failure", || {
        host.frames.send(1);
        !lock(&host.said).is_empty()
    })
    .await;
    assert_eq!(said(&host), [r#"VirtualCamera { on: false, error: Some("Device busy") }"#]);
}
