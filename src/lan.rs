// One camera, independent authenticated display sessions. The QR bootstrap PSK is never persisted.
// A fresh reconnect credential travels only in the authenticated channel.
use std::{
    fs,
    io::{self, Read, Write},
    net::{Ipv4Addr, SocketAddr, TcpListener, TcpStream},
    path::{Path, PathBuf},
    sync::{
        atomic::{AtomicBool, AtomicU32, Ordering::*},
        Arc, Mutex,
    },
    thread,
    time::{Duration, Instant},
};
type Result<T> = std::result::Result<T, Box<dyn std::error::Error + Send + Sync>>;
#[cfg(not(test))]
const PORT: u16 = 42876;
#[cfg(test)]
const PORT: u16 = 42982;
const MAX: usize = 2_097_152;
type Key = [u8; 32];
fn key() -> Key {
    let mut k = [0; 32];
    getrandom::getrandom(&mut k).expect("OS randomness");
    k
}
fn hex(k: &Key) -> String {
    k.iter().map(|v| format!("{v:02x}")).collect()
}
fn parse(k: &str) -> Option<Key> {
    if k.len() != 64 || !k.is_ascii() {
        return None;
    }
    let mut a = [0; 32];
    for (i, b) in a.iter_mut().enumerate() {
        *b = u8::from_str_radix(&k[i * 2..i * 2 + 2], 16).ok()?
    }
    Some(a)
}
fn persist(path: &Path, data: &str) -> io::Result<()> {
    fs::create_dir_all(path.parent().unwrap())?;
    let tmp = path.with_extension("part");
    let mut opts = fs::OpenOptions::new();
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    let mut file = opts.write(true).create(true).truncate(true).open(&tmp)?;
    file.write_all(data.as_bytes())?;
    file.sync_all()?;
    fs::rename(tmp, path)
}

#[cfg(unix)]
fn socket_readable(stream: &TcpStream) -> io::Result<bool> {
    use std::os::fd::AsRawFd;
    let mut fd = libc::pollfd {
        fd: stream.as_raw_fd(),
        events: libc::POLLIN,
        revents: 0,
    };
    let ready = unsafe { libc::poll(&mut fd, 1, 0) };
    if ready < 0 {
        return Err(io::Error::last_os_error());
    }
    Ok(ready > 0)
}

#[cfg(windows)]
fn socket_readable(stream: &TcpStream) -> io::Result<bool> {
    stream.set_nonblocking(true)?;
    let mut probe = [0u8; 1];
    let res = stream.peek(&mut probe);
    let _ = stream.set_nonblocking(false);
    match res {
        Ok(_) => Ok(true),
        Err(e) if e.kind() == io::ErrorKind::WouldBlock => Ok(false),
        Err(e) => Err(e),
    }
}
fn ips() -> Vec<Ipv4Addr> {
    let mut list = vec![];
    if let Ok(networks) = if_addrs::get_if_addrs() {
        for it in networks {
            if let std::net::IpAddr::V4(a) = it.ip() {
                if a.is_private() && !list.contains(&a) {
                    list.push(a)
                }
            }
        }
    }
    list.sort_by_key(|a| a.octets()[0] != 192);
    list.truncate(4);
    list
}
fn decode(text: &str) -> Option<(Vec<Ipv4Addr>, Key)> {
    let (hosts, k) = text.strip_prefix("loupe:1:")?.split_once(':')?;
    let list: Vec<Ipv4Addr> = hosts
        .split(',')
        .map(|s| s.parse())
        .collect::<std::result::Result<_, _>>()
        .ok()?;
    if list.is_empty() || list.len() > 4 || list.iter().any(|ip| !ip.is_private()) {
        return None;
    }
    Some((list, parse(k)?))
}
fn packet(s: &mut TcpStream, b: &[u8]) -> io::Result<()> {
    let mut data = Vec::with_capacity(b.len() + 2);
    data.extend((b.len() as u16).to_be_bytes());
    data.extend(b);
    s.write_all(&data)
}
fn packet_in(s: &mut TcpStream) -> io::Result<Vec<u8>> {
    let mut n = [0; 2];
    s.read_exact(&mut n)?;
    let mut data = vec![0; u16::from_be_bytes(n) as usize];
    s.read_exact(&mut data)?;
    Ok(data)
}
struct Pipe(TcpStream, snow::TransportState, Vec<u8>);
impl Pipe {
    fn open(mut s: TcpStream, initiator: bool, psk: Key) -> Result<Self> {
        s.set_nodelay(true)?;
        s.set_read_timeout(Some(Duration::from_secs(3)))?;
        s.set_write_timeout(Some(Duration::from_secs(3)))?;
        let b = snow::Builder::new("Noise_NNpsk0_25519_ChaChaPoly_BLAKE2s".parse()?).psk(0, &psk);
        let mut h = if initiator {
            b.build_initiator()?
        } else {
            b.build_responder()?
        };
        let mut tmp = [0; 256];
        for write in [initiator, !initiator] {
            if write {
                let n = h.write_message(b"loupe-1", &mut tmp)?;
                packet(&mut s, &tmp[..n])?
            } else {
                let msg = packet_in(&mut s)?;
                if msg.len() > 128 {
                    return Err("handshake".into());
                }
                let n = h.read_message(&msg, &mut tmp)?;
                if &tmp[..n] != b"loupe-1" {
                    return Err("version".into());
                }
            }
        }
        Ok(Self(s, h.into_transport_mode()?, vec![0; 65537]))
    }
    fn send(&mut self, msg: &[u8]) -> Result<()> {
        if msg.len() > MAX {
            return Err("size".into());
        }
        let buf = &mut self.2;
        for part in msg.chunks(60000) {
            let n = self.1.write_message(part, &mut buf[2..])?;
            buf[..2].copy_from_slice(&(n as u16).to_be_bytes());
            self.0.write_all(&buf[..n + 2])?
        }
        Ok(())
    }
    fn recv(&mut self, n: usize) -> Result<Vec<u8>> {
        if n > MAX {
            return Err("size".into());
        }
        let mut buf = Vec::with_capacity(n);
        while buf.len() < n {
            self.0.read_exact(&mut self.2[..2])?;
            let count = u16::from_be_bytes([self.2[0], self.2[1]]) as usize;
            let data = &mut self.2[..count];
            let len = (n - buf.len()).min(60000);
            if data.len() != len + 16 {
                return Err("bad length".into());
            }
            self.0.read_exact(data)?;
            let prev = buf.len();
            buf.resize(prev + len, 0);
            self.1.read_message(data, &mut buf[prev..])?;
        }
        Ok(buf)
    }
}
#[derive(Default)]
struct Pair {
    pending: Option<(Instant, Key)>,
    trusted: Option<Key>,
}
impl Pair {
    fn code(&self) -> Option<Key> {
        self.pending
            .filter(|(t, _)| t.elapsed() < Duration::from_secs(600))
            .map(|(_, k)| k)
    }
}
// Keep one shared access unit and one replaceable slot per display. No network I/O
// while holding the registry lock. IDs are local handles, never pairing keys.
const MAX_DISPLAYS: usize = 8;
struct Display {
    id: u32,
    ip: Ipv4Addr,
    credential: Option<Key>,
    socket: Option<TcpStream>,
    latest: Option<Arc<Vec<u8>>>,
    slow: bool,
    avc: bool,
}
impl Drop for Display {
    fn drop(&mut self) {
        if let Some(s) = &self.socket {
            let _ = s.shutdown(std::net::Shutdown::Both);
        }
    }
}
#[derive(Default)]
pub struct Hub {
    pair: Mutex<Pair>,
    pub live: AtomicBool,
    pub cmd: AtomicU32,
    pub frame: Mutex<Option<Vec<u8>>>,
    pub changed: std::sync::Condvar,
    end: AtomicBool,
    pub failed: AtomicBool,
    pub pressure: AtomicBool,
    pub avc: AtomicBool,
    pub decoder_failed: AtomicBool,
    file: PathBuf,
    sender: bool,
    displays: Mutex<Vec<Display>>,
    socket: Mutex<Option<TcpStream>>,
}
impl Hub {
    pub fn new(dir: PathBuf, sender: bool) -> Arc<Self> {
        Self::setup(dir, sender, true)
    }
    pub fn setup(dir: PathBuf, sender: bool, restore: bool) -> Arc<Self> {
        let h = Arc::new(Self {
            file: dir.join(if sender { "display.key" } else { "camera.key" }),
            sender,
            ..Self::default()
        });
        if let Ok(s) = fs::read_to_string(&h.file) {
            if sender {
                // The original display.key is a valid single-record list.
                for (hosts, k) in s.lines().filter_map(decode).take(MAX_DISPLAYS) {
                    h.add_display(hosts, k, false, restore, PORT);
                }
            } else {
                h.pair.lock().unwrap().trusted = parse(&s)
            }
        }
        if !sender {
            let x = h.clone();
            thread::spawn(move || x.listen());
        }
        h
    }
    pub fn paired(&self) -> bool {
        if self.sender {
            return self
                .displays
                .lock()
                .unwrap()
                .iter()
                .any(|d| d.credential.is_some());
        }
        self.pair.lock().unwrap().trusted.is_some()
    }
    pub fn cancel(&self) {
        self.pair.lock().unwrap().pending = None;
    }
    pub fn invite(&self) -> String {
        let hosts = ips()
            .iter()
            .map(|ip| ip.to_string())
            .collect::<Vec<_>>()
            .join(",");
        if hosts.is_empty() || self.live.load(SeqCst) {
            return String::new();
        }
        let k = key();
        self.pair.lock().unwrap().pending = Some((Instant::now(), k));
        format!("loupe:1:{hosts}:{}", hex(&k))
    }
    pub fn forget(&self) {
        if self.sender {
            let mut list = self.displays.lock().unwrap();
            list.clear();
            self.summarize(&list);
            let _ = fs::remove_file(&self.file);
            return;
        }
        let mut p = self.pair.lock().unwrap();
        *p = Pair::default();
        let _ = fs::remove_file(&self.file);
        drop(p);
        self.cut()
    }
    fn cut(&self) {
        if let Some(s) = self.socket.lock().unwrap().take() {
            let _ = s.shutdown(std::net::Shutdown::Both);
        }
        self.live.store(false, SeqCst);
        self.frame.lock().unwrap().take();
        self.changed.notify_all();
    }
    pub fn stop(&self) {
        self.end.store(true, SeqCst);
        self.displays.lock().unwrap().clear();
        self.cut()
    }
    fn listen(&self) {
        let mut sock = None;
        while !self.end.load(SeqCst) {
            let active = {
                let p = self.pair.lock().unwrap();
                p.code().is_some() || p.trusted.is_some()
            };
            if !active {
                sock = None;
                thread::sleep(Duration::from_millis(100));
                continue;
            }
            if sock.is_none() {
                match TcpListener::bind(("0.0.0.0", PORT)) {
                    Ok(l) => {
                        let _ = l.set_nonblocking(true);
                        sock = Some(l);
                        self.failed.store(false, SeqCst)
                    }
                    Err(_) => {
                        self.failed.store(true, SeqCst);
                        thread::sleep(Duration::from_millis(300));
                        continue;
                    }
                }
            }
            if let Ok((s, addr)) = sock.as_ref().unwrap().accept() {
                if matches!(addr.ip(),std::net::IpAddr::V4(a) if a.is_private()||a.is_loopback()) {
                    if let Err(_e) = self.accept(s) {
                        eprintln!("direct receive stopped: {_e}");
                    }
                    self.cut();
                }
            } else {
                thread::sleep(Duration::from_millis(60))
            }
        }
    }
    fn accept(&self, mut s: TcpStream) -> Result<()> {
        s.set_nonblocking(false)?;
        s.set_read_timeout(Some(Duration::from_secs(2)))?;
        let mut kind = [0];
        s.read_exact(&mut kind)?;
        let fresh = kind[0] == 1;
        let k = {
            let p = self.pair.lock().unwrap();
            if fresh {
                p.code()
            } else if p.code().is_none() {
                p.trusted
            } else {
                None
            }
        }
        .ok_or("not invited")?;
        let mut net = Pipe::open(s, false, k)?;
        let next = if fresh { key() } else { k };
        net.send(&next)?;
        if net.recv(2)? != b"ok" {
            return Err("no ack".into());
        }
        {
            let mut p = self.pair.lock().unwrap();
            if self.end.load(SeqCst)
                || if fresh {
                    p.code() != Some(k)
                } else {
                    p.trusted != Some(k)
                }
            {
                return Err("revoked".into());
            }
            if fresh {
                persist(&self.file, &hex(&next))?;
                p.pending = None;
                p.trusted = Some(next)
            }
            self.attach(&net)?;
        }
        net.send(b"ok")?;
        self.receive(net)
    }
    fn attach(&self, net: &Pipe) -> Result<()> {
        *self.socket.lock().unwrap() = Some(net.0.try_clone()?);
        self.failed.store(false, SeqCst);
        self.cmd.store(1, SeqCst);
        self.live.store(true, SeqCst);
        Ok(())
    }
    fn receive(&self, mut net: Pipe) -> Result<()> {
        while !self.end.load(SeqCst) && self.live.load(SeqCst) {
            let head = net.recv(4)?;
            let size = u32::from_be_bytes(head[..].try_into()?) as usize;
            let msg = net.recv(size)?;
            // Bit 24 in an ACK advertises independent AVC access units. Old
            // cameras ignore the high byte. Never send AVC before the first ACK.
            let avc = msg.get(3).is_some_and(|b| b & 128 != 0);
            if avc && (msg.len() < 27 || msg[4..12] != [255, 216, 255, 239, 0, 10, 76, 69]) {
                return Err("invalid AVC".into());
            }
            if avc {
                #[cfg(target_vendor = "apple")]
                if let Some(decoded) = apple::decode(&msg) {
                    self.put(decoded);
                } else {
                    self.decoder_failed.store(true, SeqCst);
                }
                #[cfg(target_os = "android")]
                self.put(msg);
            } else {
                if msg.len() < 10 || msg[4..6] != [255, 216] || !msg.ends_with(&[255, 217]) {
                    return Err("jpeg".into());
                }
                self.put(msg);
            }
            let caps = if !self.decoder_failed.load(SeqCst)
                && cfg!(any(target_os = "android", target_vendor = "apple"))
            {
                1 << 24
            } else {
                0
            };
            net.send(&((self.cmd.swap(1, SeqCst) & 0xffffff) | caps).to_le_bytes())?;
        }
        Ok(())
    }
    pub fn put(&self, mut data: Vec<u8>) {
        if self.sender {
            let shared = Arc::new(data);
            for d in self
                .displays
                .lock()
                .unwrap()
                .iter_mut()
                .filter(|d| d.socket.is_some())
            {
                if shared[3] & 128 != 0 && !d.avc {
                    continue;
                }
                let mut next = shared.clone();
                if shared[2] & 1 == 0 && d.latest.as_ref().is_some_and(|old| old[2] & 1 != 0) {
                    Arc::make_mut(&mut next)[2] |= 1;
                }
                d.latest = Some(next);
            }
            self.changed.notify_all();
            return;
        }
        let mut slot = self.frame.lock().unwrap();
        if let Some(old) = slot.as_ref() {
            data[2] |= old[2] & 1
        }
        *slot = Some(data);
        self.changed.notify_one()
    }
    pub fn scan(self: &Arc<Self>, text: &str) -> bool {
        if !self.sender || self.end.load(SeqCst) {
            return false;
        }
        let Some((hosts, k)) = decode(text) else {
            return false;
        };
        self.add_display(hosts, k, true, true, PORT)
    }
    fn summarize(&self, list: &[Display]) {
        let mut active = list.iter().filter(|d| d.socket.is_some()).peekable();
        let live = active.peek().is_some();
        self.avc.store(
            live && list.iter().filter(|d| d.socket.is_some()).all(|d| d.avc),
            SeqCst,
        );
        self.pressure.store(live && active.all(|d| d.slow), SeqCst);
        if live && !self.live.load(SeqCst) {
            self.cmd.store(1, SeqCst);
        }
        self.live.store(live, SeqCst);
        self.failed
            .store(!live && list.iter().any(|d| d.credential.is_some()), SeqCst);
    }
    fn save_displays(&self, list: &[Display], except: Option<u32>) -> io::Result<()> {
        let lines = list
            .iter()
            .filter(|d| Some(d.id) != except)
            .filter_map(|d| {
                d.credential
                    .map(|k| format!("loupe:1:{}:{}", d.ip, hex(&k)))
            })
            .collect::<Vec<_>>();
        persist(&self.file, &lines.join("\n"))
    }
    pub fn displays(&self) -> String {
        self.displays
            .lock()
            .unwrap()
            .iter()
            .map(|d| {
                let state = if d.socket.is_some() {
                    "在线"
                } else if d.credential.is_some() {
                    "等待重连"
                } else {
                    "正在配对"
                };
                format!("{}|{}|{}", d.id, d.ip, state)
            })
            .collect::<Vec<_>>()
            .join("\n")
    }
    pub fn count(&self) -> usize {
        self.displays
            .lock()
            .unwrap()
            .iter()
            .filter(|d| d.socket.is_some())
            .count()
    }
    pub fn remove_display(&self, id: u32) -> bool {
        let mut list = self.displays.lock().unwrap();
        if !list.iter().any(|d| d.id == id) || self.save_displays(&list, Some(id)).is_err() {
            return false;
        }
        list.retain(|d| d.id != id);
        self.summarize(&list);
        self.changed.notify_all();
        true
    }
    fn add_display(
        self: &Arc<Self>,
        hosts: Vec<Ipv4Addr>,
        k: Key,
        fresh: bool,
        run: bool,
        port: u16,
    ) -> bool {
        static NEXT: AtomicU32 = AtomicU32::new(1);
        let id = NEXT.fetch_add(1, SeqCst);
        {
            let mut list = self.displays.lock().unwrap();
            if self.end.load(SeqCst)
                || list.len() >= MAX_DISPLAYS
                || list.iter().any(|d| {
                    if fresh {
                        d.credential.is_none()
                    } else {
                        d.ip == hosts[0]
                    }
                })
            {
                return false;
            }
            list.push(Display {
                id,
                ip: hosts[0],
                credential: (!fresh).then_some(k),
                socket: None,
                latest: None,
                slow: false,
                avc: false,
            });
        }
        if run {
            let h = self.clone();
            thread::spawn(move || h.connect(id, hosts, k, fresh, port));
        }
        true
    }
    fn connect(
        &self,
        id: u32,
        mut hosts: Vec<Ipv4Addr>,
        mut secret: Key,
        mut fresh: bool,
        port: u16,
    ) {
        let started = Instant::now();
        while !self.end.load(SeqCst) {
            for ip in hosts.clone() {
                if !self.displays.lock().unwrap().iter().any(|d| d.id == id) {
                    return;
                }
                let Ok((pipe, next)) = self.dial(ip, secret, fresh, port) else {
                    continue;
                };
                let Ok(socket) = pipe.0.try_clone() else {
                    continue;
                };
                let mut redial = false;
                {
                    let mut list = self.displays.lock().unwrap();
                    let Some(d) = list.iter_mut().find(|d| d.id == id) else {
                        return;
                    };
                    if fresh {
                        d.ip = ip;
                        d.credential = Some(next);
                        // Only replace an old address after authenticated pairing.
                        list.retain(|other| other.id == id || other.ip != ip);
                        if self.save_displays(&list, None).is_err() {
                            list.retain(|d| d.id != id);
                            self.summarize(&list);
                            return;
                        }
                        hosts = vec![ip];
                        secret = next;
                        fresh = false;
                        redial = prefer_wifi(ip);
                    }
                    if !redial {
                        let d = list.iter_mut().find(|d| d.id == id).unwrap();
                        d.socket = Some(socket);
                        d.slow = false;
                        d.avc = false;
                    }
                    self.summarize(&list);
                }
                if !redial {
                    let _ = self.push(id, pipe);
                    let mut list = self.displays.lock().unwrap();
                    let Some(d) = list.iter_mut().find(|d| d.id == id) else {
                        return;
                    };
                    d.socket = None;
                    d.latest = None;
                    self.summarize(&list);
                }
                break;
            }
            if fresh && started.elapsed() > Duration::from_secs(12) {
                let mut list = self.displays.lock().unwrap();
                list.retain(|d| d.id != id);
                self.summarize(&list);
                self.failed.store(!self.live.load(SeqCst), SeqCst);
                return;
            }
            thread::sleep(Duration::from_millis(850));
        }
    }
    fn dial(&self, ip: Ipv4Addr, secret: Key, fresh: bool, port: u16) -> Result<(Pipe, Key)> {
        let addr = SocketAddr::new(ip.into(), port);
        let system = || TcpStream::connect_timeout(&addr, Duration::from_millis(950));
        #[cfg(target_os = "android")]
        let mut s = if !fresh && self.paired() {
            if let Some(handle) = local_network(ip) {
                via_wifi(handle, addr).or_else(|_| system())?
            } else {
                system()?
            }
        } else {
            system()?
        };
        #[cfg(not(target_os = "android"))]
        let mut s = system()?;
        s.write_all(&[fresh as u8])?;
        let mut pipe = Pipe::open(s, true, secret)?;
        let next: Key = pipe.recv(32)?[..].try_into()?;
        if self.end.load(SeqCst) {
            return Err("closed".into());
        }
        pipe.send(b"ok")?;
        if pipe.recv(2)? != b"ok" {
            return Err("not accepted".into());
        }
        Ok((pipe, next))
    }
    fn push(&self, id: u32, mut pipe: Pipe) -> Result<()> {
        // Read controls as soon as they arrive. Limit in-flight frames and
        // keep only the latest unsent camera frame when the path is slow.
        let mut pending = 0;
        let mut pressured = 0u32;
        let mut last = Instant::now();

        while !self.end.load(SeqCst) && self.live.load(SeqCst) {
            let ready = socket_readable(&pipe.0)?;
            if pending > 0 && (ready || pending >= 7 || last.elapsed() > Duration::from_secs(2))
            {
                let c = u32::from_le_bytes(pipe.recv(4)?[..].try_into()?);
                let avc = c & (1 << 24) != 0;
                {
                    let mut list = self.displays.lock().unwrap();
                    let Some(d) = list.iter_mut().find(|d| d.id == id) else {
                        return Ok(());
                    };
                    if avc != d.avc {
                        d.avc = avc;
                        self.summarize(&list);
                    }
                }
                let c = c & 0xffffff;
                if matches!(c & 255, 2..=6 | 10..=13) {
                    let list = self.displays.lock().unwrap();
                    if !list.iter().any(|d| d.id == id) {
                        return Ok(());
                    }
                    self.cmd.store(c, SeqCst)
                }
                pending -= 1;
                last = Instant::now();
                continue;
            }
            if pending == 0 && ready {
                return Err("unexpected data or closed".into());
            }
            let msg = {
                let mut list = self.displays.lock().unwrap();
                let Some(d) = list.iter_mut().find(|d| d.id == id) else {
                    return Ok(());
                };
                let msg = d.latest.take();
                if msg.is_none() {
                    let wait = if pending == 0 { 100 } else { 4 };
                    drop(
                        self.changed
                            .wait_timeout(list, Duration::from_millis(wait))
                            .unwrap(),
                    );
                }
                msg
            };
            if let Some(data) = msg {
                if pending == 0 {
                    last = Instant::now()
                }
                pipe.send(&(data.len() as u32).to_be_bytes())?;
                pipe.send(&data)?;
                pending += 1;
                if pending > 4 {
                    pressured = 24
                } else {
                    pressured = pressured.saturating_sub(1)
                }
                let mut list = self.displays.lock().unwrap();
                if let Some(d) = list.iter_mut().find(|d| d.id == id) {
                    if d.slow != (pressured > 0) {
                        d.slow = pressured > 0;
                        self.summarize(&list);
                    }
                }
            }
        }
        Ok(())
    }
}

#[cfg(target_os = "android")]
fn prefer_wifi(ip: Ipv4Addr) -> bool {
    local_network(ip).is_some()
}
#[cfg(not(target_os = "android"))]
fn prefer_wifi(_: Ipv4Addr) -> bool {
    false
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn invalid_addresses() {
        let s = hex(&key());
        for a in [
            "localhost",
            "0.0.0.0",
            "127.0.0.1",
            "192.0.2.4",
            "169.254.1.1",
            "::1",
        ] {
            assert!(decode(&format!("loupe:1:{a}:{s}")).is_none());
        }
        assert!(decode(&format!("loupe:1:192.168.1.2:{s}")).is_some());
        let p = Pair {
            pending: Some((Instant::now() - Duration::from_secs(601), key())),
            trusted: None,
        };
        assert!(p.code().is_none());
    }
    fn until(test: impl Fn() -> bool) {
        for _ in 0..150 {
            if test() {
                return;
            }
            thread::sleep(Duration::from_millis(30))
        }
        panic!("timeout");
    }
    #[test]
    fn multiple_displays_independent_streams() {
        // Use different ephemeral ports on this host so no other service is contacted.
        let root = std::env::temp_dir().join(format!("loupe-multi-{}", std::process::id()));
        let camera = Hub::new(root.clone(), true);
        let host = ips()[0];
        let attach = |ip: Ipv4Addr, name: &str| {
            let listener = TcpListener::bind((ip, 0)).unwrap();
            let port = listener.local_addr().unwrap().port();
            let display = Arc::new(Hub {
                file: root.join(name),
                ..Hub::default()
            });
            let ticket = key();
            display.pair.lock().unwrap().pending = Some((Instant::now(), ticket));
            let server = display.clone();
            thread::spawn(move || {
                let (s, _) = listener.accept().unwrap();
                let _ = server.accept(s);
                server.cut();
            });
            assert!(camera.add_display(vec![ip], ticket, true, true, port));
            until(|| {
                display.live.load(SeqCst) && camera.displays().contains(&format!("{ip}|在线"))
            });
            display
        };
        let first = attach(host, "screen1");
        let second = attach(Ipv4Addr::LOCALHOST, "screen2");
        assert_eq!(camera.count(), 2);
        assert_eq!(fs::read_to_string(&camera.file).unwrap().lines().count(), 2);
        let mut jpeg = vec![0, 0, 1, 0, 255, 216];
        jpeg.resize(150000, 21);
        jpeg.extend([255, 217]);
        second.cmd.store(4 | (33 << 8), SeqCst);
        camera.put(jpeg.clone());
        for s in [&first, &second] {
            until(|| s.frame.lock().unwrap().is_some());
            assert!(s.frame.lock().unwrap().take().unwrap() == jpeg);
        }
        until(|| camera.cmd.load(SeqCst) == 4 | (33 << 8));
        #[cfg(target_vendor = "apple")]
        {
            until(|| camera.avc.load(SeqCst));
            if let Some(path) = std::env::var_os("LOUPE_TEST_AVC") {
                let mut access = vec![
                    0, 0, 0, 128, 255, 216, 255, 239, 0, 10, 76, 69, 1, 2, 3, 4, 0, 167, 7, 128, 4,
                    56,
                ];
                access.extend(fs::read(path).unwrap());
                camera.put(access.clone());
                for screen in [&first, &second] {
                    until(|| screen.frame.lock().unwrap().is_some());
                    let decoded = screen.frame.lock().unwrap().take().unwrap();
                    assert_eq!(decoded[..18], access[..18]);
                    assert!(decoded.ends_with(&[255, 217]));
                }
            }
            second.decoder_failed.store(true, SeqCst);
            camera.put(jpeg.clone());
            until(|| !camera.avc.load(SeqCst));
            until(|| first.frame.lock().unwrap().is_some());
            first.frame.lock().unwrap().take();
        }
        let id = camera.displays.lock().unwrap()[1].id;
        assert!(camera.remove_display(id));
        until(|| !second.live.load(SeqCst));
        assert_eq!(camera.count(), 1);
        #[cfg(target_vendor = "apple")]
        assert!(camera.avc.load(SeqCst));
        assert!(!camera.remove_display(id));
        first.cmd.store(10, SeqCst);
        jpeg[2] = 0;
        camera.put(jpeg.clone());
        until(|| camera.cmd.load(SeqCst) == 10);
        assert!(first.frame.lock().unwrap().take().unwrap() == jpeg);
        assert_eq!(fs::read_to_string(&camera.file).unwrap().lines().count(), 1);
        camera.stop();
        first.stop();
        second.stop();
        fs::remove_dir_all(root).unwrap();
    }
    #[test]
    fn legacy_and_multi_restore() {
        let root = std::env::temp_dir().join(format!("loupe-restore-{}", std::process::id()));
        let file = root.join("display.key");
        let old = format!("loupe:1:192.168.4.1:{}", hex(&key()));
        persist(&file, &old).unwrap();
        let h = Hub::setup(root.clone(), true, false);
        assert!(h.paired());
        assert!(h.add_display(
            vec![Ipv4Addr::new(192, 168, 4, 2)],
            key(),
            false,
            false,
            PORT
        ));
        h.save_displays(&h.displays.lock().unwrap(), None).unwrap();
        h.stop();
        let restored = Hub::setup(root.clone(), true, false);
        assert_eq!(restored.displays().lines().count(), 2);
        let id = restored.displays.lock().unwrap()[1].id;
        assert!(restored.remove_display(id));
        assert!(fs::read_to_string(&file).unwrap() == old);
        restored.stop();
        fs::remove_dir_all(root).unwrap();
    }
    #[test]
    fn connect_rejoin_revoke() {
        let root = std::env::temp_dir().join(format!("loupe-it-{}", std::process::id()));
        let s = Hub::new(root.clone(), false);
        let first = s.invite();
        s.cancel();
        assert!(s.pair.lock().unwrap().code().is_none());
        let code = s.invite();
        assert!(!code.is_empty() && first != code);
        let c = Hub::new(root.clone(), true);
        assert!(c.scan(&code));
        until(|| c.live.load(SeqCst));
        assert!(s.pair.lock().unwrap().code().is_none());
        assert!(s.paired() && c.paired());
        let mut frame = vec![3, 1, 1, 0, 255, 216];
        frame.resize(410000, 42);
        frame.extend([255, 217]);
        s.cmd.store(4 | 123 << 8 | 251 << 16, SeqCst);
        c.put(frame.clone());
        until(|| s.frame.lock().unwrap().is_some());
        assert!(s.frame.lock().unwrap().take().unwrap() == frame);
        until(|| c.cmd.load(SeqCst) == 4 | 123 << 8 | 251 << 16);
        c.stop();
        until(|| !s.live.load(SeqCst));
        let (ips, ticket) = decode(&code).unwrap();
        assert!(c.dial(ips[0], ticket, true, PORT).is_err());
        let d = Hub::new(root.clone(), true);
        until(|| d.live.load(SeqCst));
        s.forget();
        assert!(!s.paired());
        d.put(frame);
        until(|| !d.live.load(SeqCst));
        d.stop();
        s.stop();
        d.forget();
        let _ = fs::remove_dir(root);
    }
}

#[cfg(any(target_os = "android", test))]
fn same_wifi(local: Ipv4Addr, prefix: u8, target: Ipv4Addr) -> bool {
    if !(8..=30).contains(&prefix) || !local.is_private() || !target.is_private() || target == local
    {
        return false;
    }
    let mask = u32::MAX << (32 - prefix);
    let host = u32::from(target) & !mask;
    host != 0 && host != !mask && u32::from(local) & mask == u32::from(target) & mask
}
#[cfg(test)]
#[test]
fn local_only() {
    let here = Ipv4Addr::new(192, 168, 31, 145);
    for (a, ok) in [
        ("192.168.31.111", true),
        ("192.168.31.145", false),
        ("192.168.31.255", false),
        ("192.168.43.10", false),
        ("203.0.113.1", false),
    ] {
        assert_eq!(same_wifi(here, 24, a.parse().unwrap()), ok)
    }
}
#[cfg(target_os = "android")]
pub static WIFI_ROUTE: Mutex<Option<(u64, Ipv4Addr, u8)>> = Mutex::new(None);
#[cfg(target_os = "android")]
fn local_network(ip: Ipv4Addr) -> Option<u64> {
    let (handle, local, prefix) = (*WIFI_ROUTE.lock().unwrap())?;
    same_wifi(local, prefix, ip).then_some(handle)
}
#[cfg(target_os = "android")]
fn via_wifi(handle: u64, addr: SocketAddr) -> io::Result<TcpStream> {
    use std::os::fd::AsRawFd;
    #[link(name = "android")]
    extern "C" {
        fn android_setsocknetwork(network: u64, fd: i32) -> i32;
    }
    let socket = socket2::Socket::new(
        socket2::Domain::IPV4,
        socket2::Type::STREAM,
        Some(socket2::Protocol::TCP),
    )?;
    if unsafe { android_setsocknetwork(handle, socket.as_raw_fd()) } != 0 {
        return Err(io::Error::last_os_error());
    }
    socket.connect_timeout(&addr.into(), Duration::from_millis(950))?;
    socket.set_nonblocking(false)?;
    Ok(socket.into())
}

#[cfg(target_vendor = "apple")]
pub(crate) mod apple {
    #[link(name = "objc")]
    #[link(name = "CoreGraphics", kind = "framework")]
    #[link(name = "Foundation", kind = "framework")]
    #[link(name = "CoreFoundation", kind = "framework")]
    #[link(name = "loupeavc", kind = "static")]
    #[link(name = "VideoToolbox", kind = "framework")]
    #[link(name = "CoreVideo", kind = "framework")]
    #[link(name = "CoreMedia", kind = "framework")]
    #[link(name = "ImageIO", kind = "framework")]
    #[link(name = "CoreImage", kind = "framework")]
    extern "C" {
        fn loupe_decode(data: *const u8, len: usize, dest: *mut u8, capacity: usize) -> usize;
    }
    pub fn decode(data: &[u8]) -> Option<Vec<u8>> {
        let mut out = Vec::<u8>::with_capacity(super::MAX);
        // The native synchronous decoder writes at most capacity bytes, starting
        // at the JPEG SOI slot. Replace its SOI with our original APP15 prefix.
        unsafe {
            let n = loupe_decode(
                data.as_ptr().add(22),
                data.len() - 22,
                out.as_mut_ptr().add(16),
                super::MAX - 16,
            );
            if !(4..=super::MAX - 16).contains(&n) {
                return None;
            }
            std::ptr::copy_nonoverlapping(data.as_ptr(), out.as_mut_ptr(), 18);
            out.set_len(16 + n);
        }
        Some(out)
    }
}
