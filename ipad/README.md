# 微镜 iPad 显示端

原生 UIKit 应用，面向 iPadOS 15 及以上。共享 src/lan.rs 的局域网协议，与安卓拍摄端直连。无需在 Mac 上运行微镜。iPad 不采集相机或麦克风，语音指令由安卓手机识别。

本版本支持局域网 H.264 独立帧，使用 VideoToolbox 解码，兼容 JPEG 拍摄端。遇到不支持的码流会通知拍摄端回退到 JPEG。同一拍摄端的所有显示端协商一致后才会启用 H.264。Rust 构建复用仓库根目录 build.rs 及 src/avc.m，需保留完整仓库。

## 配对与使用

1. 把 iPad 和安卓手机连到同一局域网。在 iPad 上打开微镜，允许本地网络访问。
2. 安卓微镜进入拍摄端，点配对，选择扫描显示端二维码。对准 iPad 的一次性二维码，核对设备并确认连接。二维码有效期十分钟，请勿转发。
3. 安卓拍摄端 0.8 起支持一机多屏。在手机上逐台添加显示端即可，Mac 和 iPad 可同时接收画面。打开手机的「配对」，点对应地址可单独移除。
4. 在 iPad 点画面指定焦点，双指缩放，拖动查看细节。「复位」还原缩放，「旋转」顺时针转 90°。默认显示方向旋转 180°。「镜头」里自动微距是否可选由手机决定。
5. 「定格」保留画面，仍可缩放和拍照。拍照会将可见区域写入本机剪贴板，并请求只添加照片的相册权限。语音按钮操作的是手机麦克风。
6. 切入后台断开传输，重新打开后用已保存的配对记录重连。如果 Wi-Fi 或 IP 地址更换导致无法重连，重新扫码。

## 构建与签名

在仓库根目录运行以下命令，Rust 测试使用本机私网与测试端口 42982。

```sh
cargo test --manifest-path ipad/core/Cargo.toml --locked -- --test-threads=1
gh workflow run ipad.yml
gh run list --workflow ipad.yml
```

GitHub Actions 会构建 `Loupe-iPad` 产物与 `iPad-Simulator` 模拟器验证截图，正式发布时也会随 GitHub Release 和官网同步提供未签名 `.ipa` 及 `.sha256`。下载后可执行 `shasum -a 256 -c Loupe-<版本>-iPad-unsigned.ipa.sha256` 校验。模拟器自检使用独立合成的 JPEG，仅编入模拟器版本。产物不包含签名材料，未签名 IPA 不能直接安装。

本地用完整 Xcode、XcodeGen 与 Rust 可从源码自签。先选择完整 Xcode 并完成首次设置，再从仓库根目录执行以下命令。

```sh
rustup target add aarch64-apple-ios
cd ipad
IPHONEOS_DEPLOYMENT_TARGET=15.0 cargo build --locked --release --manifest-path core/Cargo.toml --target aarch64-apple-ios
xcodegen generate
```

在 Xcode 中打开 Loupe.xcodeproj，给 Loupe 选择自己的签名团队，必要时为该团队指定唯一的 Bundle ID。连接并信任自己的 iPad，按系统提示启用开发者模式，在 Xcode 中选择该 iPad 运行。个人免费团队签名通常需每七天续签。不要把 Apple 账号、证书或描述文件提交到仓库。
