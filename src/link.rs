use super::*;
use std::{fs, path::PathBuf, process::Stdio, time::Instant};
pub const WIFI: i32 = 256;
pub const AUTO: u32 = 0;
pub const WIRELESS: u32 = 1;
pub const USB: u32 = 2;
fn binding() -> PathBuf {
    crate::app_data_dir().join("phone")
}
fn adb_program() -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        if let Some(sdk) = std::env::var_os("ANDROID_HOME")
            .or_else(|| std::env::var_os("ANDROID_SDK_ROOT"))
            .map(PathBuf::from)
        {
            let p = sdk.join("platform-tools").join("adb.exe");
            if p.is_file() {
                return p;
            }
        }
        if let Some(local) = std::env::var_os("LOCALAPPDATA").map(PathBuf::from) {
            let p = local.join("Android/Sdk/platform-tools/adb.exe");
            if p.is_file() {
                return p;
            }
        }
        PathBuf::from("adb.exe")
    }
    #[cfg(not(target_os = "windows"))]
    {
        PathBuf::from(std::env::var_os("HOME").unwrap())
            .join("Library/Android/sdk/platform-tools/adb")
    }
}
fn adb(args: &[&str]) -> io::Result<String> {
    let mut cmd = Command::new(adb_program());
    cmd.args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null());
    #[cfg(target_os = "windows")]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x08000000); // CREATE_NO_WINDOW
    }
    let mut child = cmd.spawn()?;
    let time = Instant::now();
    while child.try_wait()?.is_none() {
        if time.elapsed() > Duration::from_secs(3) {
            let _ = child.kill();
            let _ = child.wait();
            return Err(io::ErrorKind::TimedOut.into());
        }
        thread::sleep(Duration::from_millis(12));
    }
    let out = child.wait_with_output()?;
    if !out.status.success() {
        return Err(io::Error::other("device unavailable"));
    }
    Ok(String::from_utf8_lossy(&out.stdout).trim().to_string())
}
#[derive(Clone, Debug)]
pub struct Device {
    id: String,
    pub wifi: bool,
    serial: String,
}
impl Device {
    pub fn run(&self, args: &[&str]) -> io::Result<String> {
        adb(&[&["-t", self.id.as_str()][..], args].concat())
    }
}
fn parse(list: &str, mode: u32, bound: &str) -> Vec<Device> {
    let mut found = vec![];
    for line in list.lines() {
        let mut fields = line.split_whitespace();
        let Some(serial) = fields.next() else {
            continue;
        };
        if fields.next() != Some("device") {
            continue;
        }
        let wifi = serial.ends_with("._adb-tls-connect._tcp");
        if !wifi && !line.contains(" usb:") {
            continue;
        }
        if mode == WIRELESS && !wifi || mode == USB && wifi {
            continue;
        }
        if !bound.is_empty()
            && if wifi {
                !serial.starts_with(&format!("adb-{bound}-"))
            } else {
                serial != bound
            }
        {
            continue;
        }
        if let Some(id) = fields.find_map(|s| s.strip_prefix("transport_id:")) {
            found.push(Device {
                id: id.into(),
                wifi,
                serial: serial.into(),
            })
        }
    }
    found.sort_by_key(|d| !d.wifi);
    found
}
pub fn devices(mode: u32) -> io::Result<Vec<Device>> {
    let list = adb(&["devices", "-l"])?;
    let path = binding();
    let bound = match fs::read_to_string(&path) {
        Ok(text) => text.trim().to_owned(),
        Err(e) if e.kind() == io::ErrorKind::NotFound => {
            let usb = parse(&list, USB, "");
            if usb.len() != 1
                || !usb[0]
                    .run(&["shell", "pm", "path", "dev.cat.loupe"])?
                    .starts_with("package:")
            {
                return Err(io::Error::other("connect one phone by USB to bind"));
            }
            fs::create_dir_all(path.parent().unwrap())?;
            fs::write(&path, &usb[0].serial)?;
            usb[0].serial.clone()
        }
        Err(e) => return Err(e),
    };
    if bound.is_empty() {
        return Err(io::Error::other("missing phone binding"));
    }
    Ok(parse(&list, mode, &bound))
}
pub struct Forward<'a>(pub &'a Device, pub String);
impl Drop for Forward<'_> {
    fn drop(&mut self) {
        let _ = self.0.run(&["forward", "--remove", &self.1]);
    }
}
#[test]
fn select() {
    let list="abc device usb:1 transport_id:4\nadb-abc-a2._adb-tls-connect._tcp device transport_id:9\nadb-xyz-x._adb-tls-connect._tcp device transport_id:7\nadb-abc-x._adb-tls-connect._tcp offline transport_id:8\n192.0.2.1:5555 device transport_id:6";
    let ids = |m| {
        parse(list, m, "abc")
            .into_iter()
            .map(|d| d.id)
            .collect::<Vec<_>>()
    };
    assert_eq!(ids(AUTO), ["9", "4"]);
    assert_eq!(ids(USB), ["4"]);
    assert_eq!(ids(WIRELESS), ["9"]);
    assert!(parse(list, AUTO, "other").is_empty());
    assert!(parse("abc device usb:1 transport_id:4", WIRELESS, "abc").is_empty());
    assert_eq!(
        parse(
            "adb-abc-new._adb-tls-connect._tcp device transport_id:42",
            AUTO,
            "abc"
        )[0]
        .id,
        "42"
    );
}
