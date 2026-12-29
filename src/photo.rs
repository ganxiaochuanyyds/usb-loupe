use super::*;
use base64::{engine::general_purpose::STANDARD, Engine};
use std::{fs, path::PathBuf, sync::OnceLock};
pub static EVENTS: OnceLock<tao::event_loop::EventLoopProxy<i32>> = OnceLock::new();
extern "C" fn notify(n: i32) {
    if let Some(p) = EVENTS.get() {
        let _ = p.send_event(-n);
    }
}
fn folder() -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        if let Some(home) = std::env::var_os("USERPROFILE") {
            return PathBuf::from(home).join("Pictures").join("微镜");
        }
        crate::app_data_dir().join("Pictures")
    }
    #[cfg(not(target_os = "windows"))]
    {
        PathBuf::from(std::env::var_os("HOME").unwrap()).join("Pictures/微镜")
    }
}
pub fn reveal() {
    let path = folder();
    if fs::create_dir_all(&path).is_ok() {
        #[cfg(target_os = "windows")]
        let _ = Command::new("explorer").arg(path).spawn();
        #[cfg(not(target_os = "windows"))]
        let _ = Command::new("open").arg(path).spawn();
    }
}
pub fn save(b64: &str) {
    // WebView IPC runs on the UI main thread. Put image data (not a path)
    // on the clipboard, and report disk and clipboard failures separately.
    let Ok(jpeg) = STANDARD.decode(b64) else {
        notify(21);
        return;
    };
    if !jpeg.starts_with(&[255, 216]) || !jpeg.ends_with(&[255, 217]) || jpeg.len() > 18_000_000 {
        notify(21);
        return;
    }
    let copied = copy_image(&jpeg);
    let saved = write(&folder(), &jpeg).is_ok();
    notify(match (saved, copied) {
        (true, true) => 20,
        (true, false) => 22,
        (false, true) => 23,
        _ => 21,
    });
}
#[cfg(target_os = "macos")]
fn copy_image(jpeg: &[u8]) -> bool {
    use objc2::AnyThread;
    use objc2_app_kit::{NSImage, NSPasteboard, NSPasteboardTypeTIFF};
    use objc2_foundation::NSData;
    let Some(image) = NSImage::initWithData(NSImage::alloc(), &NSData::with_bytes(jpeg)) else {
        return false;
    };
    let Some(data) = image.TIFFRepresentation() else {
        return false;
    };
    let board = NSPasteboard::generalPasteboard();
    board.clearContents();
    board.setData_forType(Some(&data), unsafe { NSPasteboardTypeTIFF })
}
#[cfg(target_os = "windows")]
fn copy_image(jpeg: &[u8]) -> bool {
    let Ok(img) = image::load_from_memory(jpeg) else {
        return false;
    };
    let rgba = img.into_rgba8();
    let (width, height) = rgba.dimensions();
    let Ok(mut board) = arboard::Clipboard::new() else {
        return false;
    };
    board
        .set_image(arboard::ImageData {
            width: width as usize,
            height: height as usize,
            bytes: std::borrow::Cow::Owned(rgba.into_raw()),
        })
        .is_ok()
}
fn write(dir: &std::path::Path, jpeg: &[u8]) -> io::Result<()> {
    fs::create_dir_all(dir)?;
    let name = chrono::Local::now()
        .format("微镜-%Y%m%d-%H%M%S-%3f.jpg")
        .to_string();
    let path = dir.join(name);
    let mut opts = fs::OpenOptions::new();
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    let mut file = opts.write(true).create_new(true).open(&path)?;
    if let Err(e) = file.write_all(jpeg).and_then(|_| file.sync_all()) {
        let _ = fs::remove_file(path);
        return Err(e);
    }
    Ok(())
}
