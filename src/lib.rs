#![cfg(target_os = "android")]
use jni::{
    objects::{JByteArray, JClass},
    JNIEnv,
};
use std::{
    io::Write,
    os::{
        android::net::SocketAddrExt,
        fd::AsRawFd,
        unix::net::{SocketAddr, UnixListener, UnixStream},
    },
    sync::Mutex,
    time::Duration,
};
static SERVER: Mutex<Option<(UnixListener, Option<UnixStream>)>> = Mutex::new(None);
fn authorized(s: &UnixStream) -> bool {
    let mut c: libc::ucred = unsafe { std::mem::zeroed() };
    let mut size = std::mem::size_of_val(&c) as libc::socklen_t;
    unsafe {
        libc::getsockopt(
            s.as_raw_fd(),
            libc::SOL_SOCKET,
            libc::SO_PEERCRED,
            &mut c as *mut _ as _,
            &mut size,
        ) == 0
            && matches!(c.uid, 0 | 2000)
    }
}
#[no_mangle]
pub extern "system" fn Java_dev_cat_loupe_Lens_poll(_: JNIEnv, _: JClass) -> i32 {
    if let Some(h) = peer() {
        if h.live.load(SeqCst) {
            return h.cmd.swap(1, SeqCst) as i32
                | ((h.avc.load(SeqCst) as i32) << 24)
                | (1 << 25)
                | ((h.count() as i32) << 27)
                | ((h.pressure.load(SeqCst) as i32) << 26);
        }
        if h.paired() {
            return -1;
        }
    }
    let mut guard = SERVER.lock().unwrap();
    if guard.is_none() {
        let Ok(addr) = SocketAddr::from_abstract_name(b"dev.cat.loupe.v1") else {
            return -2;
        };
        let Ok(l) = UnixListener::bind_addr(&addr) else {
            return -2;
        };
        if l.set_nonblocking(true).is_err() {
            return -2;
        }
        *guard = Some((l, None));
    }
    let (l, client) = guard.as_mut().unwrap();
    if client.is_none() {
        let Ok((s, _)) = l.accept() else { return -1 };
        if !authorized(&s)
            || s.set_write_timeout(Some(Duration::from_millis(250)))
                .is_err()
        {
            return -1;
        }
        *client = Some(s)
    }
    let mut cmd = [0u8; 3];
    let n = unsafe {
        libc::recv(
            client.as_ref().unwrap().as_raw_fd(),
            cmd.as_mut_ptr().cast(),
            3,
            libc::MSG_DONTWAIT | libc::MSG_PEEK,
        )
    };
    if n > 0 {
        let len = if matches!(cmd[0], 4 | 13) { 3 } else { 1 };
        if n < len {
            return 0;
        }
        let got = unsafe {
            libc::recv(
                client.as_ref().unwrap().as_raw_fd(),
                cmd.as_mut_ptr().cast(),
                len as usize,
                libc::MSG_DONTWAIT,
            )
        };
        if got != len {
            *client = None;
            return -1;
        }
        return if len == 1 {
            cmd[0] as i32
        } else {
            i32::from_le_bytes([cmd[0], cmd[1], cmd[2], 0])
        };
    }
    if n == 0 || std::io::Error::last_os_error().kind() != std::io::ErrorKind::WouldBlock {
        *client = None;
        return -1;
    }
    0
}
#[no_mangle]
pub extern "system" fn Java_dev_cat_loupe_Lens_frame(
    env: JNIEnv,
    _: JClass,
    bytes: JByteArray,
    size: i32,
    flags: i32,
) {
    if !(4..1 << 21).contains(&size) || env.get_array_length(&bytes).unwrap_or(0) < size {
        return;
    }
    let direct = peer().filter(|h| h.live.load(SeqCst));
    if flags < 0 && direct.is_none() {
        return;
    }
    let offset = if direct.is_some() { 4 } else { 0 };
    let mut data = vec![0u8; offset + size as usize];
    // JNI byte arrays have signed elements with the same bit representation.
    let dst = unsafe {
        std::slice::from_raw_parts_mut(data[offset..].as_mut_ptr().cast::<i8>(), size as usize)
    };
    if env.get_byte_array_region(&bytes, 0, dst).is_err() {
        return;
    }
    if let Some(h) = direct {
        data[..4].copy_from_slice(&flags.to_le_bytes());
        h.put(data);
        return;
    }
    if let Some((_, client)) = SERVER.lock().unwrap().as_mut() {
        if let Some(s) = client {
            let header = ((flags as u32) << 24
                | (((flags as u32 >> 8) & 1) << 21)
                | (((flags as u32 >> 16) & 1) << 22)
                | (((flags as u32 >> 9) & 1) << 23)
                | data.len() as u32)
                .to_be_bytes();
            if s.write_all(&header)
                .and_then(|_| s.write_all(&data))
                .is_err()
            {
                *client = None
            }
        }
    }
}
#[no_mangle]
pub extern "system" fn Java_dev_cat_loupe_Lens_close(_: JNIEnv, _: JClass) {
    *SERVER.lock().unwrap() = None;
}

mod lan;
use jni::objects::JString;
use jni::sys::{jbyteArray, jstring};
use std::sync::{atomic::Ordering::SeqCst, Arc};
static PEER: Mutex<Option<Arc<lan::Hub>>> = Mutex::new(None);
fn peer() -> Option<Arc<lan::Hub>> {
    PEER.lock().unwrap().clone()
}
#[no_mangle]
pub extern "system" fn Java_dev_cat_loupe_Pair_link(
    mut env: JNIEnv,
    _: JClass,
    op: i32,
    text: JString,
) -> jstring {
    let value: String = env.get_string(&text).map(|x| x.into()).unwrap_or_default();
    let mut answer = String::new();
    match op {
        0 | 1 | 2 | 9 => {
            let mut guard = PEER.lock().unwrap();
            if let Some(old) = guard.take() {
                old.stop()
            }
            if op != 0 {
                *guard = Some(lan::Hub::setup(value.into(), op != 2, op != 9))
            }
        }
        _ => {
            if let Some(h) = peer() {
                match op {
                    3 => answer = h.invite(),
                    4 => {
                        h.stop();
                        h.forget()
                    }
                    5 => {
                        if h.scan(&value) {
                            answer = "ok".into()
                        }
                    }
                    6 => {
                        answer = if h.live.load(SeqCst) {
                            "live"
                        } else if h.failed.load(SeqCst) && !h.paired() {
                            "error"
                        } else if h.paired() {
                            "known"
                        } else {
                            "idle"
                        }
                        .into()
                    }
                    12 => h.decoder_failed.store(true, SeqCst),
                    10 => answer = h.displays(),
                    11 => {
                        if value.parse().is_ok_and(|id| h.remove_display(id)) {
                            answer = "ok".into()
                        }
                    }
                    7 => h.cancel(),
                    8 => h.cmd.store(value.parse().unwrap_or(1), SeqCst),
                    _ => {}
                }
            }
        }
    }
    env.new_string(answer)
        .map_or(std::ptr::null_mut(), |s| s.into_raw())
}
#[no_mangle]
pub extern "system" fn Java_dev_cat_loupe_Pair_take(env: JNIEnv, _: JClass) -> jbyteArray {
    let Some(data) = peer().and_then(|h| h.frame.lock().unwrap().take()) else {
        return std::ptr::null_mut();
    };
    env.byte_array_from_slice(&data)
        .map_or(std::ptr::null_mut(), |a| a.into_raw())
}

#[no_mangle]
pub extern "system" fn Java_dev_cat_loupe_Pair_route(
    mut env: JNIEnv,
    _: JClass,
    network: i64,
    host: JString,
    prefix: i32,
) {
    let addr: String = env.get_string(&host).map(|s| s.into()).unwrap_or_default();
    *lan::WIFI_ROUTE.lock().unwrap() = if network != 0 {
        addr.parse()
            .ok()
            .map(|ip| (network as u64, ip, prefix as u8))
    } else {
        None
    };
}

// Copy strided YUV_420_888 chroma without a million Java DirectByteBuffer
// accesses per frame. The Image owns both buffers until this call returns.
#[no_mangle]
pub extern "system" fn Java_dev_cat_loupe_Lens_chroma(
    env: JNIEnv,
    _: JClass,
    u: jni::objects::JByteBuffer,
    v: jni::objects::JByteBuffer,
    stride: i32,
    step: i32,
    width: i32,
    height: i32,
    out: JByteArray,
) -> u8 {
    if !(2..=1920).contains(&width)
        || !(2..=1080).contains(&height)
        || width % 2 != 0
        || height % 2 != 0
        || !(width / 2..=16384).contains(&stride)
        || !(1..=4).contains(&step)
    {
        return 0;
    }
    let (stride, step) = (stride as usize, step as usize);
    let (w, h) = (width as usize, height as usize);
    let needed = (h / 2 - 1) * stride + (w / 2 - 1) * step + 1;
    if stride < (w / 2 - 1) * step + 1
        || env.get_direct_buffer_capacity(&u).unwrap_or(0) < needed
        || env.get_direct_buffer_capacity(&v).unwrap_or(0) < needed
    {
        return 0;
    }
    let (Ok(up), Ok(vp)) = (
        env.get_direct_buffer_address(&u),
        env.get_direct_buffer_address(&v),
    ) else {
        return 0;
    };
    if env.get_array_length(&out).unwrap_or(0) < width * height * 3 / 2 {
        return 0;
    }
    thread_local! {static CHROMA:std::cell::RefCell<Vec<i8>>=std::cell::RefCell::new(Vec::new());}
    CHROMA.with(|scratch| {
        let mut tmp = scratch.borrow_mut();
        tmp.resize(w * h / 2, 0i8);
        let (us, vs) = unsafe {
            (
                std::slice::from_raw_parts(up, needed),
                std::slice::from_raw_parts(vp, needed),
            )
        };
        for (y, line) in tmp.chunks_exact_mut(w).enumerate() {
            let base = y * stride;
            for (x, dst) in line.chunks_exact_mut(2).enumerate() {
                let i = base + x * step;
                dst[0] = vs[i] as i8;
                dst[1] = us[i] as i8;
            }
        }
        env.set_byte_array_region(&out, width * height, &tmp)
            .is_ok() as u8
    })
}

// MediaCodec and Camera2 may each expose planar or interleaved direct buffers.
// Use individual byte accesses for interleaved planes (including aliased chroma).
#[no_mangle]
pub extern "system" fn Java_dev_cat_loupe_AvcEncoder_plane(
    env: JNIEnv,
    _: JClass,
    src: jni::objects::JByteBuffer,
    ss: i32,
    sp: i32,
    dst: jni::objects::JByteBuffer,
    ds: i32,
    dp: i32,
    w: i32,
    h: i32,
    curve: JByteArray,
) -> u8 {
    if !(1..=1920).contains(&w) || !(1..=1080).contains(&h) {
        return 0;
    }
    let valid = |s: i32, p: i32, cap: usize| {
        (1..=4).contains(&p)
            && ((w - 1) * p + 1..=16384).contains(&s)
            && ((h - 1) * s + (w - 1) * p + 1) as usize <= cap
    };
    if !valid(ss, sp, env.get_direct_buffer_capacity(&src).unwrap_or(0))
        || !valid(ds, dp, env.get_direct_buffer_capacity(&dst).unwrap_or(0))
    {
        return 0;
    }
    let (Ok(a), Ok(b)) = (
        env.get_direct_buffer_address(&src),
        env.get_direct_buffer_address(&dst),
    ) else {
        return 0;
    };
    let mut lut = [0i8; 256];
    let tone = !curve.is_null();
    if tone && env.get_byte_array_region(&curve, 0, &mut lut).is_err() {
        return 0;
    }
    // Both images stay acquired until return. Source and encoder own distinct buffers.
    for y in 0..h {
        unsafe {
            let from = a.add((y * ss) as usize);
            let to = b.add((y * ds) as usize);
            if sp == 1 && dp == 1 && !tone {
                std::ptr::copy(from, to, w as usize);
                continue;
            }
            for x in 0..w {
                let v = *from.add((x * sp) as usize);
                *to.add((x * dp) as usize) = if tone { lut[v as usize] as u8 } else { v };
            }
        }
    }
    1
}

// Flexible YUV420 decoder output -> reusable Android ARGB_8888 bitmap storage.
#[no_mangle]
pub extern "system" fn Java_dev_cat_loupe_AvcDecoder_rgba(
    env: JNIEnv,
    _: JClass,
    y: jni::objects::JByteBuffer,
    u: jni::objects::JByteBuffer,
    v: jni::objects::JByteBuffer,
    dst: jni::objects::JByteBuffer,
    ys: i32,
    cs: i32,
    step: i32,
    w: i32,
    h: i32,
) -> u8 {
    if !(2..=1920).contains(&w)
        || !(2..=1080).contains(&h)
        || w % 2 != 0
        || h % 2 != 0
        || !(1..=4).contains(&step)
        || !(w..=16384).contains(&ys)
        || !((w / 2 - 1) * step + 1..=16384).contains(&cs)
    {
        return 0;
    }
    let read = |b: &jni::objects::JByteBuffer, n: i32| {
        if env.get_direct_buffer_capacity(b).ok()? < n as usize {
            return None;
        }
        env.get_direct_buffer_address(b).ok()
    };
    let cn = (h / 2 - 1) * cs + (w / 2 - 1) * step + 1;
    let (Some(yp), Some(up), Some(vp), Some(out)) = (
        read(&y, (h - 1) * ys + w),
        read(&u, cn),
        read(&v, cn),
        read(&dst, w * h * 4),
    ) else {
        return 0;
    };
    let byte = |n: i32| ((n + 128) >> 8).clamp(0, 255) as u8;
    // All four direct buffers are held by the caller. The destination is separate
    // from the decoder, with four bytes per pixel and no row padding.
    for row in 0..h {
        for col in 0..w {
            unsafe {
                let ci = (row / 2 * cs + col / 2 * step) as usize;
                let cb = *up.add(ci) as i32 - 128;
                let cr = *vp.add(ci) as i32 - 128;
                let l = (*yp.add((row * ys + col) as usize) as i32 - 16) * 298;
                let pixel = [
                    byte(l + 409 * cr),
                    byte(l - 100 * cb - 208 * cr),
                    byte(l + 516 * cb),
                    255,
                ];
                std::ptr::copy_nonoverlapping(
                    pixel.as_ptr(),
                    out.add(((row * w + col) * 4) as usize),
                    4,
                );
            }
        }
    }
    1
}
