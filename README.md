# 微镜 · Loupe 0.8.1

安卓手机充当微距相机，Mac、iPad 和安卓显示端可同时接收实时画面。Rust 负责局域网加密传输、ADB 链路、图像转换和 Mac 主程序。安卓使用 Java 接入 Camera2、麦克风和系统剪贴板，Mac 使用 Wry 与 AppKit。

## 使用

1. 所有设备加入同一局域网。Mac 点击「配对」，或在第二台安卓设备选择「显示端」。手机选择「拍摄端 → 配对 → 扫描显示端二维码」，核对后确认。首次邀请有效期 10 分钟，使用一次后失效。
2. 拍摄端 0.8 起可逐台扫描添加，最多记住 8 台显示端。保持拍摄端在前台，已配对设备上线后各自重连。手机「配对」列表显示地址和状态，点一台即可单独移除。扫描期间其他屏幕暂时显示黑帧，避免泄露配对码。扫码直连使用 TCP 42876。仅对已配对且属于本地 Wi-Fi 子网的显示端优先使用 Wi-Fi 接口，保留系统 VPN。多屏使用扫码直连。Mac 的 USB 或无线 ADB 仍是独立的单屏模式。
3. 任意已连接显示端均可控制同一个相机，冲突时以最后收到的指令为准。定格、旋转和缩放只影响当前显示端。手机语音快门会通知所有在线显示端。点按画面对焦。长焦能力取决于手机开放的镜头。Mac 滚轮缩放、拖动平移、空格定格或继续，默认旋转 180°。定格期间手机继续采集。
4. 开启手机语音，授予拍摄手机麦克风权限。默认说「我要拍照」。在「个人口令」里分两遍录制同一句短语，建议 4–8 字、每遍不超过 2.5 秒。保存后试说可查看相似度，点「完成」后才触发拍照。默认阈值 80，可调 50–95。漏拍时调低，误触时调高。删除个人口令可恢复默认关键词。
5. Mac 保存当前取景至 ~/Pictures/微镜 并复制图片。安卓显示端在 Android 10 及以上保存完整旋转画面至 Pictures/Loupe，复制相册 URI，粘贴目标需支持图片 URI。系统剪贴板的共享、同步与自动清除遵循设备设置。

个人模式使用本地 16 kHz 采样、语音分段、MFCC 与限带 DTW。只在应用私有目录保存两组特征，原始口令录音不落盘。分数表示声音相似度，不能用于身份认证。默认关键词使用 sherpa-onnx。个人模式卸载默认模型。预览复用图像与网络缓冲，积压时只保留最新帧并保留拍照标记。

## 拍摄端节能

在安卓拍摄端点「节能」。智能帧率、H.264 和无人观看休眠默认开启，关闭本机预览和黑屏拍摄按需使用。勾选项保存在本机，退出拍摄会恢复窗口亮度。

- 静止约 3.2 秒后目标降到 8 FPS，检测到画面变化、手机触摸、远程控制、语音快门时恢复，最高 30 FPS。系统上报中度或电池达到 40℃ 时限制到 20 FPS，重度或 43℃ 时限制到 10 FPS，降温后分级恢复。相机按支持的帧率范围调节，输出另行限帧，实际帧率还取决于硬件与网络。局域网下 loupe_status 的 targetFps 是目标，Mac 界面显示实际刷新率。
- 局域网首帧使用 JPEG。全部在线显示端声明支持后，拍摄端使用 MediaCodec 硬件编码，每帧独立携带 SPS、PPS 和 IDR，慢屏可以丢帧。旧屏加入、设备不兼容或解码失败时退回 JPEG。ADB 继续使用 JPEG。Apple 端通过 VideoToolbox 解码后转成 JPEG 复用取景和拍照逻辑，安卓端直接将解码后的 YUV 转换为位图。H.264 采用全帧内编码以支持多屏丢帧，实际功耗和带宽需要实测。
- 「连接后关闭本机预览」停止向手机预览 Surface 输出，保留操作栏。轻触预览区可恢复。「黑屏拍摄」将当前窗口亮度降到 1%，用黑色覆盖层隐藏控件，轻触退出。需保持应用在前台，系统锁屏或切后台会停止采集。
- 无显示端约 30 秒后释放相机与语音，保留连接监听。显示端重新连接或轻触可唤醒。重新打开相机会重置本次曝光控制。显示端定格仍算在线。
- 本机运行 `javac -d out/check phone/PowerPolicy.java tests/PowerPolicyCheck.java && java -ea -cp out/check dev.cat.loupe.PowerPolicyCheck` 验证帧率和温度逻辑。运行 `bash android.sh` 后，通过 ANDROID_SERIAL 选定测试设备，执行 `bash tests/power/check.sh` 验证安卓硬编解码及 Mac 解码。该脚本安装独立测试包，只用合成图，退出时卸载。
- 耗电对比需固定手机、光源、画面、亮度、镜头、在线显示端数量和网络，拔掉充电线，每组保持相近起始温度。用 `adb shell dumpsys battery` 记录开始与结束的 Charge counter、level、temperature，结合 Mac FPS 和 codec 对比相同时长。插电时的电量变化无法代表整机放电量。

## 曝光与金属反光

在 Mac 底部、安卓拍摄端或安卓显示端打开「曝光」。Mac 调整后实时生效，安卓点「应用」。旧拍摄端、离线、显示端定格时无法远程调节，灰色选项表示当前不可用。

- 曝光补偿按相机提供的步长调节，最大范围 ±3 EV。观察电路板时先对焦，再开启「自动防反光」。滑杆指定基准，Mac 的「当前补偿」显示相机请求值。
- 自动模式在拍摄端取样整幅亮度，按高光比例逐步降低补偿，最多比基准低约 2 EV。亮斑消退后缓慢回升。传输画面额外提亮中间调，手机本地取景只体现相机曝光调整。仍有白斑时调整灯光角度。
- 画面稳定后锁定曝光可暂停自动调节，解锁后恢复。白平衡锁定独立控制。点「重置」回到 0 EV 并关闭三项开关。设置在当前相机会话内有效，重新打开相机后恢复默认。
- 运行 `node test-view.cjs`、`cargo test` 和 `javac -d out/check phone/Exposure.java tests/ExposureCheck.java && java -ea -cp out/check dev.cat.loupe.ExposureCheck` 验证控制和调节逻辑。实机用 `python3 test-mcp.py` 查看 exposure 状态。

## 自动微距与机型适配

拍摄端、安卓显示端或 Mac 的镜头按钮可选择主摄、长焦、自动微距。可用时每次启动相机默认自动，手动选择在当前相机会话内生效。ORCA 可用 loupe_lens 的 auto、main、macro 切换，通过 loupe_status 的 autoMacro、macroRequested 和 activeLens 分辨策略、变焦请求和镜头反馈。局域网还传递 autoMacroAvailable，ADB 模式该值为 null，最终由手机判断是否支持。

- Android 11 起，枚举逻辑后摄的物理镜头，依据焦距与传感器宽度估算视场比，并检查变焦范围。优先近摄能力好的长焦。使用相机报告的活动物理 ID 确认长焦。厂商可能因光照或距离限制保持主摄，此时界面提示未确认长焦。
- 要启用自动切换，需要连续对焦、可用的距离标定和足够的长焦近摄能力。镜头切换后预留 1.1 秒稳定期。正常合焦后接近约 22 厘米并持续 0.7 秒尝试长焦，远离到约 31 厘米持续 0.95 秒切回。具体门槛按设备近摄上限调整。长焦持续失焦、距离丢失或无法确认物理镜头时恢复主摄，远离后再允许重试。扫码和点按锁焦期间暂停自动判断。
- 不具备自动条件时保留手动镜头选项。未开放逻辑长焦、Android 9–10 或只有单摄时使用后摄常规预览。只支持独立相机 ID 的副摄、独立微距和超广角微距不在自动切换范围内。双输出从预览和 YUV 共同支持的尺寸中选择，最高 1080p，配置失败按 720p、VGA 像素上限降级。

## 本机构建

需要 macOS、Xcode 命令行工具、Rust stable、JDK 17、Android SDK platform 35、build-tools 35.0.0 和 NDK 27.2.12479018。默认 SDK 位于 ~/Library/Android/sdk。首次构建安卓需要本机 Android 调试签名，已有签名时请保留以便覆盖安装。

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi
mkdir -p ~/.android
if [ ! -e ~/.android/debug.keystore ]; then
  keytool -genkeypair -keystore ~/.android/debug.keystore -alias androiddebugkey \
    -storepass android -keypass android -dname 'CN=Android Debug' -keyalg RSA -validity 10000
fi
bash mac.sh
bash android.sh
ditto out/微镜.app ~/Applications/微镜.app
adb -d install -r out/Loupe.apk
```

`mac.sh` 会同时生成 `out/微镜.app` 与 `out/Loupe-<版本>-macOS-<架构>.dmg`（及 `.sha256`），使用本地临时签名。安卓为 ARM64 和 ARMv7 调试签名包，最低 Android 9。dependencies.sh 下载并校验 sherpa-onnx、WenetSpeech KWS 模型、ZXing 和 Kotlin。构建产物、模型、签名与设备数据均不入库。

## 官方预编译包

本仓库为微镜开源源码，支持自行编译 macOS、Android 与 iPad 版本。如需直接下载签名打包好的安装包，请访问 [微镜官网](https://weijing.zhengyyds.online/)。

## 开源协议

本项目采用 **GNU General Public License v3.0 (GPL-3.0)** 开源协议，详见 [LICENSE](LICENSE)。

- **开源与自由**：你可以自由运行、研究、修改、自编译和分发本软件。
- **强传染性 (Copyleft)**：如果你修改了本软件并对外分发，必须在 GPL-3.0 协议下公开你的全部修改源码。
- **禁止闭源倒卖**：严禁将本软件或其衍生作品闭源打包销售。
- **贡献说明**：向本仓库提交 Pull Request 即表示你同意作者将其同时合入开源版与官方预编译发行版。

## ORCA 和验证

Mac 0.7.1 起，loupe_frame 返回与 Mac 当前旋转方向一致的实时全幅 JPEG，默认旋转 180°。窗口定格、缩放和平移不影响实时取帧。loupe_status 的 rotationDegrees 表示顺时针旋转角度。loupe_focus 的归一化坐标直接对应这张图片，左上角 (0,0)，右下角 (1,1)。改变方向后请重新取帧。一机多屏需要安卓拍摄端 0.8 或更新版本。

MCP 客户端命令指向安装目录内的 微镜.app/Contents/MacOS/loupe，参数为 --mcp。先打开微镜再连接。应用退出后本地套接字服务停止。授权客户端可读取实时画面并控制镜头，请仅在可信客户端注册。

```sh
cargo test --bin loupe
node test-view.cjs
mkdir -p out/unit
javac -d out/unit phone/AutoLens.java tests/AutoLensCheck.java
java -cp out/unit dev.cat.loupe.AutoLensCheck
bash tests/match.sh
python3 test-mcp.py --live
adb -d shell dumpsys meminfo dev.cat.loupe
```

语音回归使用 macOS Tingting 语音与 ffmpeg 生成本机样本。MCP 实测要求 ORCA 已配置 loupe 且手机正在推流，会请求对焦。另加 --lenses 会切换镜头并恢复自动，只在支持自动微距的手机上运行。tests/build.sh 仅用于独立的 Android instrumentation 测试，配对测试应在没有现有配对的专用设备上运行。tests/screen.py 依赖 cargo build --release --example pattern 和上述脚本生成的测试图。测试文件不得加入交付包。
