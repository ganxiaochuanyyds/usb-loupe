use std::{env, path::PathBuf, process::Command};

fn main() {
    let target = env::var("TARGET").unwrap();
    if target.contains("-windows-") {
        #[cfg(windows)]
        {
            if env::var("CARGO_PKG_NAME").unwrap_or_default() == "loupe" {
                let mut res = winresource::WindowsResource::new();
                res.set_icon("Loupe.ico");
                res.set("ProductName", "微镜 Loupe");
                res.set("FileDescription", "微镜 · 无线微距放大镜");
                res.compile().expect("embed Windows icon and version metadata");
                println!("cargo:rerun-if-changed=Loupe.ico");
            }
        }
        return;
    }
    if !target.contains("-apple-") {
        return;
    }
    let source = if env::var("CARGO_PKG_NAME").unwrap() == "loupe_ipad" {
        "../../src/avc.m"
    } else {
        "src/avc.m"
    };
    let (sdk, arch) = if target.ends_with("ios-sim") {
        ("iphonesimulator", "arm64-apple-ios15.0-simulator")
    } else if target.ends_with("ios") {
        ("iphoneos", "arm64-apple-ios15.0")
    } else if target.starts_with("x86_64") {
        ("macosx", "x86_64-apple-macos11")
    } else {
        ("macosx", "arm64-apple-macos11")
    };
    let out = PathBuf::from(env::var("OUT_DIR").unwrap());
    let object = out.join("avc.o");
    assert!(Command::new("xcrun")
        .args([
            "--sdk",
            sdk,
            "clang",
            "-target",
            arch,
            "-O3",
            "-fobjc-arc",
            "-fblocks",
            "-c",
            source,
            "-o"
        ])
        .arg(&object)
        .status()
        .unwrap()
        .success());
    assert!(Command::new("ar")
        .arg("rcs")
        .arg(out.join("libloupeavc.a"))
        .arg(object)
        .status()
        .unwrap()
        .success());
    println!("cargo:rerun-if-changed={source}");
    println!("cargo:rustc-link-search=native={}", out.display());
}
