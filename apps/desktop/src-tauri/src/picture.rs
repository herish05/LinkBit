//! Pictures on the clipboard, as PNG or JPEG files.

use image::codecs::jpeg::JpegEncoder;
use image::{DynamicImage, ImageFormat, RgbaImage};
use mdlink_core::wire::MAX_PICTURE;
use std::hash::{DefaultHasher, Hasher};
use std::io::Cursor;
use tauri::AppHandle;
use tauri_plugin_clipboard_manager::ClipboardExt;

fn mark(p: &RgbaImage) -> u64 {
    let mut h = DefaultHasher::new();
    h.write_u32(p.width());
    h.write(p);
    h.finish()
}

/// The copied picture and a number that tells it from others. Not for the main thread.
pub fn read(app: &AppHandle) -> Option<(RgbaImage, u64)> {
    let i = app.clipboard().read_image().ok()?;
    let p = RgbaImage::from_raw(i.width(), i.height(), i.rgba().to_vec()).filter(|p| !p.is_empty())?;
    let m = mark(&p);
    Some((p, m))
}

/// Exact as PNG when that fits, otherwise JPEG, smaller if it must be.
pub fn pack(p: RgbaImage) -> Option<Vec<u8>> {
    let mut p = DynamicImage::from(p);
    let mut out = Vec::new();
    p.write_to(&mut Cursor::new(&mut out), ImageFormat::Png).ok()?;
    while out.len() > MAX_PICTURE {
        out.clear();
        p.to_rgb8().write_with_encoder(JpegEncoder::new_with_quality(&mut out, 88)).ok()?;
        p = p.thumbnail(p.width() * 2 / 3, p.height() * 2 / 3);
    }
    Some(out)
}

/// Opens a received picture. A tiny file can claim to be enormous, so its size is limited first.
pub fn unpack(data: &[u8]) -> Option<RgbaImage> {
    let mut r = image::ImageReader::new(Cursor::new(data)).with_guessed_format().ok()?;
    let mut l = image::Limits::default();
    (l.max_image_width, l.max_image_height, l.max_alloc) = (Some(16_384), Some(16_384), Some(256 << 20));
    r.limits(l);
    Some(r.decode().ok()?.into_rgba8())
}

/// Returns the picture's number, so it is not sent back.
pub fn write(app: &AppHandle, p: &RgbaImage) -> Option<u64> {
    app.clipboard().write_image(&tauri::image::Image::new(p, p.width(), p.height())).ok()?;
    Some(mark(p))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn small_pictures_stay_exact_and_large_ones_fit() {
        let p = RgbaImage::from_fn(60, 40, |x, y| image::Rgba([x as u8, y as u8, 7, 255]));
        assert_eq!(unpack(&pack(p.clone()).unwrap()).unwrap(), p);
        let mut n = 1u32;
        let noise = RgbaImage::from_fn(1900, 1300, |_, _| { n = n.wrapping_mul(1_664_525).wrapping_add(1_013_904_223); image::Rgba([(n >> 24) as u8, (n >> 16) as u8, (n >> 8) as u8, 255]) });
        let b = pack(noise).unwrap();
        assert!(b.len() <= MAX_PICTURE);
        assert!(unpack(&b).is_some());
        assert!(unpack(b"\x89PNG\r\n\x1a\nrest").is_none());
    }
}
