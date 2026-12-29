// Keep the production Noise transport and one-frame mailbox shared with Mac and Android.
#[allow(dead_code)]
#[path = "../../src/lan.rs"]
mod lan;
use std::{
    ffi::{c_char, CStr},
    sync::{atomic::Ordering::SeqCst, Arc, Mutex},
};
static RECEIVER: Mutex<Option<Arc<lan::Hub>>> = Mutex::new(None);

#[no_mangle]
pub unsafe extern "C" fn loupe_start(dir: *const c_char) {
    if dir.is_null() {
        return;
    }
    if let Ok(s) = CStr::from_ptr(dir).to_str() {
        RECEIVER
            .lock()
            .unwrap()
            .get_or_insert_with(|| lan::Hub::new(s.into(), false));
    }
}
#[no_mangle]
pub extern "C" fn loupe_stop() {
    if let Some(h) = RECEIVER.lock().unwrap().take() {
        h.cancel();
        h.stop()
    }
}
#[no_mangle]
pub extern "C" fn loupe_forget() {
    if let Some(h) = RECEIVER.lock().unwrap().as_ref() {
        h.forget()
    }
}
#[no_mangle]
pub extern "C" fn loupe_state() -> i32 {
    let guard = RECEIVER.lock().unwrap();
    let Some(h) = guard.as_ref() else { return -1 };
    if h.live.load(SeqCst) {
        2
    } else if h.failed.load(SeqCst) {
        -2
    } else if h.paired() {
        1
    } else {
        0
    }
}
#[no_mangle]
pub unsafe extern "C" fn loupe_invite(dst: *mut u8, cap: usize) -> usize {
    let guard = RECEIVER.lock().unwrap();
    let Some(h) = guard.as_ref() else { return 0 };
    if dst.is_null() || h.paired() {
        return 0;
    }
    let code = h.invite();
    if code.len() > cap || code.starts_with("loupe:1::") {
        h.cancel();
        return 0;
    }
    std::ptr::copy_nonoverlapping(code.as_ptr(), dst, code.len());
    code.len()
}
#[no_mangle]
pub extern "C" fn loupe_command(command: u32) {
    if !matches!(command&255,2..=6|10..=13) {
        return;
    }
    if let Some(h) = RECEIVER.lock().unwrap().as_ref() {
        if h.live.load(SeqCst) {
            h.cmd.store(command, SeqCst);
        }
    }
}
// The synchronous callback copies or decodes the JPEG before the Vec drops.
// No socket or mailbox lock is held during Swift image processing.
#[no_mangle]
pub extern "C" fn loupe_take(consume: extern "C" fn(*const u8, usize)) {
    let data = RECEIVER
        .lock()
        .unwrap()
        .as_ref()
        .and_then(|h| h.frame.lock().unwrap().take());
    if let Some(bytes) = data {
        consume(bytes.as_ptr(), bytes.len())
    }
}

#[cfg(test)]
mod bridge_tests {
    use super::*;
    use std::{thread, time::Duration};
    fn wait(f: impl Fn() -> bool) {
        for _ in 0..200 {
            if f() {
                return;
            }
            thread::sleep(Duration::from_millis(25))
        }
        panic!("receiver timeout")
    }
    static SAMPLE: Mutex<Vec<u8>> = Mutex::new(Vec::new());
    extern "C" fn copy_frame(p: *const u8, n: usize) {
        *SAMPLE.lock().unwrap() = unsafe { std::slice::from_raw_parts(p, n) }.to_vec();
    }
    #[test]
    fn receives_and_remembers() {
        let dir = std::env::temp_dir().join(format!("tablet-{}", std::process::id()));
        let path = std::ffi::CString::new(dir.to_str().unwrap()).unwrap();
        unsafe { loupe_start(path.as_ptr()) };
        let mut invite = [0; 256];
        let n = unsafe { loupe_invite(invite.as_mut_ptr(), invite.len()) };
        let camera = lan::Hub::new(dir.clone(), true);
        assert!(camera.scan(std::str::from_utf8(&invite[..n]).unwrap()));
        wait(|| loupe_state() == 2 && camera.live.load(SeqCst));
        loupe_command(4 | 33 << 8 | 201 << 16);
        let jpg = vec![131, 7, 1, 0, 255, 216, 1, 2, 255, 217];
        camera.put(jpg.clone());
        wait(|| {
            loupe_take(copy_frame);
            !SAMPLE.lock().unwrap().is_empty()
        });
        assert_eq!(*SAMPLE.lock().unwrap(), jpg);
        wait(|| camera.cmd.load(SeqCst) == 4 | 33 << 8 | 201 << 16);
        camera.stop();
        loupe_stop();
        unsafe { loupe_start(path.as_ptr()) };
        assert_eq!(loupe_state(), 1);
        loupe_forget();
        assert_eq!(loupe_state(), 0);
        loupe_stop();
        camera.forget();
        let _ = std::fs::remove_dir(dir);
    }
}
