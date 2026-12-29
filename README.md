# 微镜 · Loupe

把闲置或手边的安卓手机变成无线微距放大镜，扫码直连 Mac、iPad、安卓平板/手机与客厅大电视看清微小细节；内置本地 **MCP（Model Context Protocol）** 服务，让 AI 助手直接读取实时画面、指定对焦、切换镜头并控制补光灯。

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-2ea043.svg)](LICENSE)
[![Version](https://img.shields.io/badge/Version-0.8.1-0ea5e9.svg)](CHANGELOG.md)
[![Website](https://img.shields.io/badge/%E5%AE%98%E7%BD%91-weijing.zhengyyds.online-14b8a6.svg)](https://weijing.zhengyyds.online/)
[![Support](https://img.shields.io/badge/%E6%94%AF%E6%8C%81%E6%88%91%E4%BB%AC-%E7%88%B1%E5%8F%91%E7%94%B5-946ce6.svg)](https://ifdian.net/a/catByCat)

---

## 核心特性

- **局域网加密多屏直连**：拍摄手机通过 Noise 加密协议直连显示端，单台拍摄机最多记住 **8 台**显示端并同时推流，支持 Mac、iPad、安卓平板/手机和安卓电视，也保留 Mac USB / 无线 ADB 单屏通道。
- **自动长焦微距与防反光**：根据逻辑后摄物理镜头能力和对焦距离自动在主摄与长焦间切换；提供曝光补偿（±3 EV）、金属/焊点**自动防反光**与曝光/白平衡锁定。
- **H.264 硬件编解码与节能模式**：局域网支持 MediaCodec / VideoToolbox 全帧内 H.264 编解码（不兼容或旧屏加入时自动回退 JPEG），配合静止自动降帧、温控限帧、无人观看休眠、关闭本机预览与黑屏拍摄降低发热与耗电。
- **本地语音快门与个人口令**：双手忙碌时直接语音拍照（默认「我要拍照」），支持纯本地录制个人口令（16 kHz MFCC + DTW，原始录音不落盘），自动保存到相册/图片目录并复制剪贴板。
- **内置本地 MCP，让 AI 直接看见实物**：Mac 端内置本地 Unix Socket MCP 服务，授权 AI 客户端后可直接实时取帧、坐标点按对焦、切镜头与开关补光灯，辅助识别芯片丝印、排查焊点与检查 3D 打印层纹。

## 平台支持

| 平台 | 角色 | 状态 | 说明 |
| --- | --- | --- | --- |
| **Android 9+** | 拍摄端 / 显示端 | ✅ 已支持 | 同一个 APK，支持手机、平板与安卓电视（保存相册需 Android 10+） |
| **macOS (Apple Silicon)** | 显示端 + MCP 服务 | ✅ 已支持 | Rust + Wry 原生窗口，内置本地 MCP 服务 |
| **Windows 10/11 (x64)** | 显示端 + MCP 服务 | ✅ 已支持 | 标准安装程序（Setup.exe），扫码直连、剪贴板拍照与本地 MCP |
| **iPadOS 15+** | 原生显示端 | ✅ 已支持 | SwiftUI + Rust 核心 + VideoToolbox H.264 硬件解码 |

## 获取方式：官方预编译包 vs 自行编译

| 方式 | 入口 | 说明 |
| --- | --- | --- |
| **官方预编译包** | [微镜官网下载](https://weijing.zhengyyds.online/download/) | 已打包好的 Android APK、macOS DMG、Windows 安装程序（Setup.exe）、iPad IPA，开箱即用；欢迎在 [爱发电](https://ifdian.net/a/catByCat) 支持我们 |
| **源码自行编译** | 本仓库（`main` 分支） | 完整开源源码，按照下方说明自行构建即可免费使用，无任何限制 |

---

## 快速上手

1. **同一局域网配对**：在显示端（Mac / iPad / 另一台安卓设备）打开「配对」展示二维码；拍摄手机进入「拍摄端 → 配对 → 扫描显示端二维码」，核对局域网地址后确认连接（邀请码 10 分钟内单次有效，连接后自动重连）。
2. **对焦、放大与防反光**：点按手机或大屏画面指定对焦与测光点；Mac 端滚轮缩放 1–16×、拖动平移、空格定格；观察电路板或金属件时可在「曝光」面板开启「自动防反光」。
3. **语音拍照**：在拍摄手机开启「手机语音」并授权麦克风，默认说「我要拍照」即可通知所有在线显示端保存图片并复制剪贴板；可在「个人口令」中录制自定义短语。
4. **拍摄端节能**：点击「节能」可按需开启关闭本机预览、黑屏拍摄（轻触恢复），智能降帧、H.264 与无人观看 30 秒休眠默认启用。

---

## AI 接入（MCP）

微镜桌面端（macOS 与 Windows）内置本地 MCP 服务，无需云端中转。先打开微镜并连接拍摄手机，再在支持 MCP 的 AI 客户端（如 Claude Desktop、Cursor、Orca 等）中添加以下配置（Windows 将 `command` 替换为解压后的 `loupe.exe` 绝对路径）：

```json
{
  "mcpServers": {
    "loupe": {
      "command": "/Applications/微镜.app/Contents/MacOS/loupe",
      "args": ["--mcp"]
    }
  }
}
```

### 可用 MCP 工具

| 工具名 | 作用 |
| --- | --- |
| `loupe_frame` | 获取与 Mac 当前预览旋转方向一致的实时全幅 JPEG（默认旋转 180°，不受定格/缩放影响） |
| `loupe_focus` | 按归一化坐标 `x, y ∈ [0, 1]`（以 `loupe_frame` 左上角为原点）控制手机点按对焦 |
| `loupe_lens` | 切换镜头模式：`auto`（自动微距）/ `main`（主摄）/ `macro`（长焦） |
| `loupe_light` | 开关手机补光灯（`on: true / false`） |
| `loupe_status` | 查询连接状态、旋转角度、镜头反馈、曝光状态与目标帧率 |

> 隐私提示：MCP 仅通过本机私有套接字（`~/Library/Caches/dev.cat.loupe/mcp.sock`）通信，关闭微镜后立即停止。请仅在可信的本地 AI 客户端中注册。

---

## 从源码构建

### 环境要求

- **macOS**：macOS + Xcode 命令行工具 + Rust stable
- **Windows**：Windows 10/11 + Visual Studio C++ Build Tools + Rust stable + Inno Setup 6（运行 `.\win.ps1` 一键编译并打包 `Setup.exe` 与 `.sha256`）
- **Android**：JDK 17 + Android SDK (`platforms;android-35`、`build-tools;35.0.0`、`ndk;27.2.12479018`) + Rust Android targets
- **iPad**：macOS + Xcode + `xcodegen` + Rust iOS targets（详见 [ipad/README.md](ipad/README.md)）

### 构建步骤

```sh
# 1. 安装 Rust Android 编译目标
rustup target add aarch64-linux-android armv7-linux-androideabi

# 2. 首次构建 Android 时生成本地调试签名（已有请保留以便覆盖安装）
mkdir -p ~/.android
if [ ! -e ~/.android/debug.keystore ]; then
  keytool -genkeypair -keystore ~/.android/debug.keystore -alias androiddebugkey \
    -storepass android -keypass android -dname 'CN=Android Debug' -keyalg RSA -validity 10000
fi

# 3. 编译 macOS 与 Android 安装包
bash mac.sh
bash android.sh

# 4. 安装到本机与安卓设备
ditto out/微镜.app ~/Applications/微镜.app
adb -d install -r out/Loupe.apk
```

- `mac.sh` 会输出 `out/微镜.app` 与 `out/Loupe-<版本>-macOS-<架构>.dmg`（及 `.sha256`）。
- `android.sh` 会调用 `dependencies.sh` 自动下载并校验 ZXing、sherpa-onnx、WenetSpeech KWS 模型与 Kotlin 库，输出 ARM64 + ARMv7 双架构 `out/Loupe.apk`。

### 运行自动化测试

```sh
cargo test --locked --bin loupe
cargo test --manifest-path ipad/core/Cargo.toml --locked -- --test-threads=1
node test-view.cjs

mkdir -p out/unit
javac -d out/unit phone/AutoLens.java tests/AutoLensCheck.java && java -cp out/unit dev.cat.loupe.AutoLensCheck
javac -d out/unit phone/Exposure.java tests/ExposureCheck.java && java -ea -cp out/unit dev.cat.loupe.ExposureCheck
javac -d out/unit phone/PowerPolicy.java tests/PowerPolicyCheck.java && java -ea -cp out/unit dev.cat.loupe.PowerPolicyCheck
```

---

## 支持我们

如果微镜帮到了你的手工、焊接、3D 打印或日常开发，欢迎通过 **[爱发电 · 支持我们](https://ifdian.net/a/catByCat)** 赞助项目持续维护与多平台适配。

## 开源协议

本项目采用 **GNU General Public License v3.0 (GPL-3.0)** 开源协议，详见 [LICENSE](LICENSE)。

- **开源与自由**：你可以自由运行、研究、修改、自编译和分发本软件。
- **强传染性 (Copyleft)**：如果你修改了本软件并对外分发，必须在 GPL-3.0 协议下公开你的全部修改源码。
- **禁止闭源倒卖**：严禁将本软件或其衍生作品闭源打包销售。
- **贡献说明**：向本仓库提交 Pull Request 即表示你同意作者将其同时合入开源版与官方预编译发行版。
