use mdlink_hand::eye::{Eye, Picture};
use mdlink_hand::gesture::{pose, Act, Machine, Pose, Seen};
use serde_json::Value;

fn read(name: &str) -> (usize, usize, Vec<u8>) {
    let i = image::open(format!("{}/pictures/{name}.jpg", env!("CARGO_MANIFEST_DIR"))).unwrap().to_rgb8();
    (i.width() as usize, i.height() as usize, i.into_raw())
}

#[test]
fn reads_hands_in_real_pictures() {
    let mut e = Eye::new().unwrap();
    for (name, want) in [("open", Pose::Open), ("fist", Pose::Fist), ("victory", Pose::Two), ("pointing_up", Pose::Other), ("thumb_up", Pose::Fist)] {
        let (w, h, rgb) = read(name);
        let p = Picture { w, h, rgb: &rgb };
        // A hand that was here before must not keep the new one from being found.
        for turn in 0..3 {
            let got = e.look(&p).unwrap().map(|h| pose(&h.reach));
            if turn > 0 { assert_eq!(got, Some(want), "{name}, look {turn}") }
        }
        // Leaning towards the camera, which makes a hand look shorter.
        let low = image::imageops::resize(&image::RgbImage::from_raw(w as u32, h as u32, rgb.clone()).unwrap(), w as u32, h as u32 * 6 / 10, image::imageops::Triangle);
        assert_eq!(Eye::new().unwrap().look(&Picture { w, h: low.height() as usize, rgb: low.as_raw() }).unwrap().map(|h| pose(&h.reach)), Some(want), "{name} leaning");
        // Upside down and sideways, because phones are held in every way.
        let flip: Vec<u8> = rgb.chunks(3).rev().flatten().copied().collect();
        let mut f = Eye::new().unwrap();
        assert_eq!(f.look(&Picture { w, h, rgb: &flip }).unwrap().map(|h| pose(&h.reach)), Some(want), "{name} upside down");
    }
    assert!(Eye::new().unwrap().look(&Picture { w: 640, h: 480, rgb: &vec![90; 640 * 480 * 3] }).unwrap().is_none());
    assert!(e.look(&Picture { w: 640, h: 480, rgb: &[1, 2, 3] }).unwrap().is_none());
}

#[test]
fn one_hidden_finger_does_not_matter() {
    for (r, want) in [([1.0, 0.6, 0.6, 0.7], Pose::Fist), ([1.05, 1.3, 1.3, 1.3], Pose::Open), ([1.35, 0.6, 0.6, 0.7], Pose::Other), ([1.3, 1.3, 1.0, 1.0], Pose::Other), ([1.3, 1.3, 0.7, 0.7], Pose::Two)] {
        assert_eq!(pose(&r), want, "{r:?}");
    }
}

#[test]
fn shared_gestures() {
    let v: Value = serde_json::from_str(include_str!("../../../packages/protocol/gestures.json")).unwrap();
    for s in v["scenarios"].as_array().unwrap() {
        let mut m = Machine::default();
        let mut got = vec![];
        for step in s["steps"].as_array().unwrap() {
            let pose = match step[1].as_str() { None => None, Some("open") => Some(Pose::Open), Some("fist") => Some(Pose::Fist), Some("two") => Some(Pose::Two), _ => Some(Pose::Other) };
            let seen = pose.map(|pose| Seen { pose, x: step[2].as_f64().unwrap() as f32, y: 0.4, size: s["size"].as_f64().unwrap_or(0.15) as f32 });
            let t = step[0].as_u64().unwrap();
            if let Some(a) = m.step(t, seen, s["holding"] == true, s["more"] == true) {
                let a = match a { Act::Grab => "grab", Act::Drop => "drop", Act::Two => "two", Act::Left => "left", Act::Right => "right" };
                got.push(serde_json::json!([t, a]));
            }
        }
        assert_eq!(Value::from(got), s["want"], "{}", s["name"]);
    }
}

/// How long reading takes, and which poor pictures are still read. Run: cargo test --release -p mdlink-hand speed -- --ignored --nocapture
#[test]
#[ignore]
fn speed() {
    let t = std::time::Instant::now();
    Eye::new().unwrap();
    println!("loading {:?}", t.elapsed());
    for name in ["open", "fist"] {
        let (w, h, rgb) = read(name);
        let i = image::RgbImage::from_raw(w as u32, h as u32, rgb).unwrap();
        // As from a webcam: the hand is a part of the picture.
        let i = image::DynamicImage::from(i).resize(300, 300, image::imageops::Triangle).to_rgb8();
        let mut room = image::RgbImage::from_pixel(640, 480, image::Rgb([90; 3]));
        image::imageops::overlay(&mut room, &i, 170, 90);
        for blur in [0., 2., 4., 6., 8.] {
            let b = if blur > 0. { image::imageops::blur(&room, blur) } else { room.clone() };
            let p = Picture { w: 640, h: 480, rgb: b.as_raw() };
            let mut fresh = Eye::new().unwrap();
            let first = fresh.look(&p).unwrap().map(|h| (pose(&h.reach), h.score, h.reach));
            // The same picture after a clear one, so the place of the hand is known.
            let mut e = Eye::new().unwrap();
            e.look(&Picture { w: 640, h: 480, rgb: room.as_raw() }).unwrap();
            let t = std::time::Instant::now();
            let known = e.look(&p).unwrap().map(|h| (pose(&h.reach), h.score));
            let took = t.elapsed();
            println!("{name} blur {blur}: new {first:?}; known {known:?} in {took:?}");
        }
    }
    let empty = vec![90; 640 * 480 * 3];
    let mut e = Eye::new().unwrap();
    let t = std::time::Instant::now();
    for _ in 0..10 { e.look(&Picture { w: 640, h: 480, rgb: &empty }).unwrap(); }
    println!("nobody there: {:?} each", t.elapsed() / 10);
}
