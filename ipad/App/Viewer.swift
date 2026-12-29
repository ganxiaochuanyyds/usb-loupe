import UIKit
import Photos
import CoreImage
import ImageIO

private let mint = UIColor(red: 0.44, green: 0.9, blue: 0.76, alpha: 1)
private let panel = UIColor(red: 0.11, green: 0.15, blue: 0.19, alpha: 1)

@main
final class AppDelegate: UIResponder, UIApplicationDelegate {}

final class SceneDelegate: UIResponder, UIWindowSceneDelegate {
    var window: UIWindow?
    private let viewer = Viewer()

    func scene(_ scene: UIScene, willConnectTo session: UISceneSession,
               options connectionOptions: UIScene.ConnectionOptions) {
        guard let scene = scene as? UIWindowScene else { return }
        let w = UIWindow(windowScene: scene)
        w.rootViewController = viewer
        w.overrideUserInterfaceStyle = .dark
        window = w
        w.makeKeyAndVisible()
        #if targetEnvironment(simulator)
        viewer.smokeTest()
        #endif
    }

    func sceneDidBecomeActive(_ scene: UIScene) { viewer.resume() }
    func sceneWillResignActive(_ scene: UIScene) { viewer.cover() }
    func sceneDidEnterBackground(_ scene: UIScene) { viewer.suspend() }
    func sceneDidDisconnect(_ scene: UIScene) {
        viewer.suspend()
        window = nil
    }
}

private struct Packet {
    let image: CGImage
    let flags: Int
    let shutter: Bool
    init?(_ p: UnsafePointer<UInt8>, _ n: Int) {
        guard n > 10 else {return nil}
        flags = Int(p[0]) | Int(p[1] & 7) << 8
        shutter = p[2] & 1 != 0
        let data = Data(bytes: p+4, count: n-4)
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString:Any],
              let w = props[kCGImagePropertyPixelWidth] as? Int, w <= 4096,
              let h = props[kCGImagePropertyPixelHeight] as? Int, h <= 4096, w*h <= 8_400_000,
              let bitmap = CGImageSourceCreateImageAtIndex(source, 0, [kCGImageSourceShouldCacheImmediately:true] as CFDictionary)
        else {return nil}
        image = bitmap
    }
}

// Only accessed on the serial decoder queue. Never retain a pointer to Rust's frame.
private var decoded: Packet?
private func receive(_ p: UnsafePointer<UInt8>, _ n: Int) { decoded = Packet(p,n) }

final class Viewer: UIViewController, UIScrollViewDelegate {
    private let status = UILabel(), brand = UILabel(), notice = UILabel()
    private let preview = UIScrollView(), photo = UIImageView(), marker = UIView()
    private let card = UIView(), qr = UIImageView(), titleText = UILabel(), instructions = UILabel()
    private let tools = UIStackView(), mask = UIView()
    private let decoder = DispatchQueue(label:"loupe.decode", qos:.userInitiated)
    private var display: CADisplayLink?
    private var busy = false, frozen = false, saving = false
    private var generation = 0, flags = 0, link = -9, turns = 2, toastID = 0
    private var frame: CGImage?
    private var deadline: TimeInterval = 0, nextPoll: TimeInterval = 0
    private var lastSecond = -1
    private var previous = CGSize.zero
    private lazy var pair = button("配对","qrcode",#selector(pairMenu))
    private lazy var change = button("镜头","camera.aperture",#selector(lenses))
    private lazy var torch = button("补光","bolt",#selector(light))
    private lazy var voice = button("语音","mic",#selector(mic))
    private lazy var fit = button("复位","arrow.down.right.and.arrow.up.left",#selector(reset))
    private lazy var turn = button("旋转","rotate.right",#selector(rotate))
    private lazy var hold = button("定格","pause",#selector(freeze))
    private lazy var snap = button("拍照","camera.fill",#selector(capture))
    private lazy var refresh = button("刷新配对码","arrow.clockwise",#selector(invite))

    private func button(_ text:String,_ symbol:String,_ action:Selector) -> UIButton {
        var cfg = UIButton.Configuration.filled()
        cfg.title = text
        cfg.image = UIImage(systemName:symbol)
        cfg.imagePadding = 6
        cfg.cornerStyle = .medium
        cfg.baseForegroundColor = .white
        cfg.baseBackgroundColor = panel
        cfg.contentInsets = NSDirectionalEdgeInsets(top:6,leading:6,bottom:6,trailing:6)
        let b = UIButton(configuration:cfg)
        b.accessibilityLabel = text
        b.addTarget(self,action:action,for:.touchUpInside)
        return b
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = UIColor(red:0.06,green:0.083,blue:0.11,alpha:1)
        view.tintColor = mint
        brand.text = "微镜"
        brand.font = .systemFont(ofSize:22,weight:.bold)
        status.font = .systemFont(ofSize:15,weight:.medium)
        status.textColor = mint
        status.textAlignment = .center
        status.adjustsFontSizeToFitWidth = true
        status.minimumScaleFactor = 0.65
        preview.backgroundColor = .black
        preview.delegate = self
        preview.maximumZoomScale = 12
        preview.contentInsetAdjustmentBehavior = .never
        preview.showsHorizontalScrollIndicator = false
        preview.showsVerticalScrollIndicator = false
        preview.addSubview(photo)
        photo.isUserInteractionEnabled = true
        photo.addGestureRecognizer(UITapGestureRecognizer(target:self,action:#selector(focus(_:))))
        marker.layer.borderColor = mint.cgColor
        marker.layer.borderWidth = 2
        marker.layer.cornerRadius = 11
        marker.isUserInteractionEnabled = false
        marker.alpha = 0
        tools.distribution = .fillEqually
        tools.spacing = 8
        for b in [change,torch,voice,fit,turn,hold,snap] {tools.addArrangedSubview(b)}
        snap.configuration?.baseBackgroundColor = mint
        snap.configuration?.baseForegroundColor = .black
        card.backgroundColor = panel
        card.layer.cornerRadius = 24
        qr.contentMode = .scaleAspectFit
        qr.layer.magnificationFilter = .nearest
        qr.layer.minificationFilter = .nearest
        qr.backgroundColor = .white
        qr.layer.cornerRadius = 12
        qr.clipsToBounds = true
        titleText.font = .systemFont(ofSize:23,weight:.bold)
        titleText.textAlignment = .center
        titleText.adjustsFontSizeToFitWidth = true
        instructions.textAlignment = .center
        instructions.textColor = .lightGray
        instructions.font = .systemFont(ofSize:15)
        instructions.numberOfLines = 0
        instructions.adjustsFontSizeToFitWidth = true
        instructions.minimumScaleFactor = 0.72
        for v in [titleText,qr,instructions,refresh] {card.addSubview(v)}
        notice.backgroundColor = panel.withAlphaComponent(0.96)
        notice.textAlignment = .center
        notice.font = .systemFont(ofSize:15,weight:.medium)
        notice.layer.cornerRadius = 12
        notice.clipsToBounds = true
        notice.alpha = 0
        mask.backgroundColor = view.backgroundColor
        for v in [preview,brand,status,pair,tools,marker,card,notice,mask] {view.addSubview(v)}
        updateButtons()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        mask.frame = view.bounds
        let safe = view.safeAreaLayoutGuide.layoutFrame
        let w = safe.width, h = safe.height
        brand.frame = CGRect(x:safe.minX+16,y:safe.minY,width:60,height:56)
        status.frame = CGRect(x:safe.minX+77,y:safe.minY,width:max(0,w-184),height:56)
        pair.frame = CGRect(x:safe.maxX-96,y:safe.minY+6,width:86,height:44)
        preview.frame = CGRect(x:safe.minX,y:safe.minY+56,width:w,height:max(1,h-128))
        tools.frame = CGRect(x:safe.minX+10,y:safe.maxY-60,width:max(1,w-20),height:50)
        tools.spacing = w < 530 ? 3:8
        for case let b as UIButton in tools.arrangedSubviews {
            let name = w < 740 ? nil : b.accessibilityLabel
            if b.configuration?.title != name {b.configuration?.title = name}
        }
        let size = CGSize(width:min(w-20,480),height:min(h-86,576))
        card.bounds = CGRect(origin:.zero,size:size)
        card.center = CGPoint(x:safe.midX,y:safe.midY)
        let cw = size.width, ch = size.height
        titleText.frame = CGRect(x:10,y:10,width:cw-20,height:40)
        let side = max(1,min(cw-40,ch-198))
        qr.frame = CGRect(x:(cw-side)/2,y:60,width:side,height:side)
        instructions.frame = CGRect(x:14,y:qr.isHidden ? 58:qr.frame.maxY+4,width:cw-28,height:qr.isHidden ? max(ch-129,30):74)
        refresh.frame = CGRect(x:cw/2-104,y:ch-60,width:208,height:44)
        let nw = min(380,w-24)
        notice.frame = CGRect(x:safe.midX-nw/2,y:preview.frame.maxY-64,width:nw,height:44)
        if previous != preview.bounds.size {previous = preview.bounds.size; reset()}
    }

    func resume() {
        loadViewIfNeeded()
        mask.isHidden = true
        guard display == nil else {return}
        do {
            var folder = try FileManager.default.url(for:.applicationSupportDirectory,in:.userDomainMask,appropriateFor:nil,create:true).appendingPathComponent("Loupe",isDirectory:true)
            try FileManager.default.createDirectory(at:folder,withIntermediateDirectories:true,attributes:[.protectionKey:FileProtectionType.completeUntilFirstUserAuthentication])
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try folder.setResourceValues(values)
            folder.path.withCString { loupe_start($0) }
        } catch {status.text = "无法创建配对目录";return}
        let timer = CADisplayLink(target:self,selector:#selector(tick))
        timer.preferredFramesPerSecond = 30
        timer.add(to:.main,forMode:.common)
        display = timer
        UIApplication.shared.isIdleTimerDisabled = true
        link = -9
        nextPoll = 0
        tick()
    }

    func cover(){mask.isHidden = false}
    func suspend(){
        display?.invalidate(); display = nil
        generation += 1
        loupe_stop()
        UIApplication.shared.isIdleTimerDisabled = false
        qr.image = nil
        deadline = 0
        frozen = false
        clearImage()
    }
    private func clearImage(){
        frame = nil
        photo.image = nil
        marker.alpha = 0
        flags = 0
        updateButtons()
    }
    @objc private func invite(){
        guard loupe_state()==0 else {return}
        var bytes = [UInt8](repeating:0,count:256)
        let count = bytes.withUnsafeMutableBufferPointer { loupe_invite($0.baseAddress!,$0.count) }
        guard count>0, let filter=CIFilter(name:"CIQRCodeGenerator") else {
            titleText.text = "请连接 Wi-Fi"
            instructions.text = "让 iPad 和拍摄手机加入同一局域网，然后刷新配对码。"
            qr.isHidden = true
            refresh.isHidden = false
            view.setNeedsLayout()
            return
        }
        filter.setValue(Data(bytes.prefix(count)),forKey:"inputMessage")
        filter.setValue("M",forKey:"inputCorrectionLevel")
        guard let out = filter.outputImage else {return}
        let expanded = out.extent.insetBy(dx:-4,dy:-4)
        let white = CIImage(color:.white).cropped(to:expanded)
        let code = out.composited(over:white).transformed(by:CGAffineTransform(scaleX:8,y:8))
        guard let cg = CIContext().createCGImage(code,from:code.extent) else{return}
        qr.image = UIImage(cgImage:cg)
        qr.isHidden = false
        titleText.text = "用拍摄手机扫码"
        refresh.isHidden = false
        deadline = ProcessInfo.processInfo.systemUptime+600
        lastSecond = -1
        view.setNeedsLayout()
    }
    @objc private func tick(){
        let now = ProcessInfo.processInfo.systemUptime
        if now < nextPoll {return}
        let state = Int(loupe_state())
        nextPoll = state==2 ? 0:now+0.2
        if state != link {
            link = state
            qr.isHidden = true
            qr.image = nil
            deadline = 0
            card.isHidden = state==2 || frozen
            refresh.isHidden = true
            if state != 2 && !frozen {clearImage()}
            switch state {
            case 0: status.text = "等待配对";invite()
            case 1:
                status.text = "已配对 · 等待重连"
                titleText.text = "等待拍摄手机"
                instructions.text = "打开安卓微镜的「拍摄端」，确认两端连接同一 Wi-Fi。\n\n如果 iPad 的网络地址已改变，请在两端忘记配对，再重新扫码。"
            case 2: status.text = "已连接 · 正在接收画面"
            default:
                status.text = "连接不可用"
                titleText.text = "无法监听局域网"
                instructions.text = "请在设置中允许微镜访问本地网络，并检查 Wi-Fi。"
            }
            view.setNeedsLayout()
            updateButtons()
        }
        if state==0 && deadline>0 {
            let left = max(0,Int(ceil(deadline-now)))
            if left != lastSecond {
                lastSecond = left
                instructions.text = String(format:"安卓微镜 → 拍摄端 → 配对 → 扫描显示端二维码\n同一局域网 · 一次有效 · %02d:%02d",left/60,left%60)
                if left==0 {
                    qr.image = nil;qr.isHidden = true;deadline = 0
                    titleText.text = "配对码已过期"; instructions.text = "请刷新配对码后重试。"
                    view.setNeedsLayout()
                }
            }
        }
        guard state==2,!busy else{return}
        busy = true
        let token = generation
        decoder.async {
            autoreleasepool {
                loupe_take(receive)
                let result = decoded
                decoded = nil
                DispatchQueue.main.async {
                    self.busy = false
                    guard self.generation==token,self.link==2,let packet=result else{return}
                    self.show(packet)
                }
            }
        }
    }

    private func show(_ packet:Packet){
        let changed = flags != packet.flags || frame==nil
        flags = packet.flags
        if !frozen {
            let resize = frame?.width != packet.image.width || frame?.height != packet.image.height
            frame = packet.image
            paint()
            if resize {reset()}
        }
        if changed {updateButtons()}
        if packet.shutter {capture()}
    }

    private func paint(){
        guard let cg=frame else{return}
        let orientations:[UIImage.Orientation] = [.up,.right,.down,.left]
        photo.image = UIImage(cgImage:cg,scale:1,orientation:orientations[turns])
    }

    private func updateButtons(){
        let live = link==2, has = frame != nil
        if live && has {
            let lens = flags & 32 != 0 ? "长焦" : flags & 16 != 0 ? "变焦" : "主摄"
            let af = flags & 64 != 0 ? "未合焦" : flags & 8 != 0 ? "对焦成功":"点按对焦"
            status.text = frozen ? "已定格" : "直连 · "+lens+" · "+af
        }
        change.isEnabled = live && !frozen && flags & 128 != 0
        torch.isEnabled = live && flags & 2 != 0
        voice.isEnabled = live
        [fit,turn,hold,snap].forEach{$0.isEnabled=has}
        torch.configuration?.baseForegroundColor = flags & 4 != 0 ? mint:.white
        voice.configuration?.baseForegroundColor = flags & 256 != 0 ? mint:.white
        change.configuration?.baseForegroundColor = flags & 512 != 0 ? mint:.white
        hold.accessibilityLabel = frozen ? "继续":"定格"
        hold.configuration?.image = UIImage(systemName:frozen ? "play":"pause")
        hold.configuration?.baseForegroundColor = frozen ? .systemOrange:.white
        view.setNeedsLayout()
    }

    func viewForZooming(in scrollView:UIScrollView)->UIView? {photo}
    func scrollViewDidZoom(_ scrollView:UIScrollView){centerImage()}
    private func centerImage(){
        let x = max(0,(preview.bounds.width-photo.frame.width)/2)
        let y = max(0,(preview.bounds.height-photo.frame.height)/2)
        preview.contentInset = UIEdgeInsets(top:y,left:x,bottom:y,right:x)
    }
    @objc private func reset(){
        guard let cg=frame,preview.bounds.width>0,preview.bounds.height>0 else{return}
        let w=CGFloat(turns%2==0 ? cg.width:cg.height), h=CGFloat(turns%2==0 ? cg.height:cg.width)
        let k=min(preview.bounds.width/w,preview.bounds.height/h)
        preview.zoomScale = 1
        photo.frame=CGRect(x:0,y:0,width:w*k,height:h*k)
        preview.contentSize=photo.bounds.size
        centerImage()
        preview.contentOffset=CGPoint(x:-preview.contentInset.left,y:-preview.contentInset.top)
        marker.alpha=0
    }
    @objc private func rotate(){turns=(turns+1)%4;paint();reset()}
    @objc private func freeze(){
        guard frame != nil else{return}
        frozen.toggle()
        if !frozen && link != 2 { clearImage();card.isHidden=false }
        updateButtons()
    }
    @objc private func focus(_ tap:UITapGestureRecognizer){
        guard !frozen,link==2,frame != nil else{return}
        let at=tap.location(in:photo)
        let x=at.x/photo.bounds.width,y=at.y/photo.bounds.height
        guard (0...1).contains(x),(0...1).contains(y) else{return}
        let (u,v)=[(x,y),(y,1-x),(1-x,1-y),(1-y,x)][turns]
        loupe_command(4 | (UInt32((u*255).rounded())<<8) | (UInt32((v*255).rounded())<<16))
        marker.bounds=CGRect(x:0,y:0,width:52,height:52)
        marker.center=tap.location(in:view)
        marker.layer.removeAllAnimations()
        marker.alpha=1
        UIView.animate(withDuration:0.35,delay:1,options:[.beginFromCurrentState],animations:{self.marker.alpha=0})
    }
    @objc private func light(){loupe_command(2)}
    @objc private func mic(){
        loupe_command(flags & 256 != 0 ? 11:10)
        if flags & 256==0 {toast("请允许拍摄手机使用麦克风")}
    }
    @objc private func lenses(){
        let a=UIAlertController(title:"镜头模式",message:nil,preferredStyle:.actionSheet)
        for (label,cmd) in [("自动微距",12),("主摄",6),("长焦",5)] {
            if cmd==12 && flags & 1024==0 {continue}
            a.addAction(UIAlertAction(title:label,style:.default){_ in loupe_command(UInt32(cmd))})
        }
        a.addAction(UIAlertAction(title:"取消",style:.cancel))
        a.popoverPresentationController?.sourceView=change
        a.popoverPresentationController?.sourceRect=change.bounds
        present(a,animated:true)
    }
    @objc private func pairMenu(){
        if link==0 {invite();return}
        let a=UIAlertController(title:"更换拍摄手机？",message:"将断开当前连接并删除本机的配对记录。重新扫码前请在拍摄端也忘记原显示端。",preferredStyle:.alert)
        a.addAction(UIAlertAction(title:"取消",style:.cancel))
        a.addAction(UIAlertAction(title:"断开并忘记",style:.destructive){_ in
            self.generation += 1
            self.frozen=false
            self.clearImage()
            loupe_forget()
            self.link = -9
            self.nextPoll=0
        })
        present(a,animated:true)
    }
    private func toast(_ text:String){
        toastID += 1
        let token=toastID
        notice.text=text;notice.alpha=1
        DispatchQueue.main.asyncAfter(deadline:.now()+2.5){
            if token==self.toastID {self.notice.alpha=0}
        }
    }
    @objc private func capture(){
        guard !saving,let image=photo.image,let cg=frame else{return}
        saving=true
        let selection=photo.convert(preview.bounds,from:preview).intersection(photo.bounds)
        guard !selection.isNull,selection.width>0,selection.height>0 else{saving=false;return}
        let width=CGFloat(turns%2==0 ? cg.width:cg.height)
        let scale=width/photo.bounds.width
        let fmt=UIGraphicsImageRendererFormat()
        fmt.scale=1;fmt.opaque=true
        let rect=CGRect(x:-selection.minX*scale,y:-selection.minY*scale,width:photo.bounds.width*scale,height:photo.bounds.height*scale)
        let size=CGSize(width:max(1,(selection.width*scale).rounded()),height:max(1,(selection.height*scale).rounded()))
        let data=UIGraphicsImageRenderer(size:size,format:fmt).jpegData(withCompressionQuality:0.96){_ in image.draw(in:rect)}
        UIPasteboard.general.setItems([["public.jpeg":data]],options:[.localOnly:true])
        PHPhotoLibrary.requestAuthorization(for:.addOnly){ auth in
            guard auth == .authorized || auth == .limited else{
                DispatchQueue.main.async {self.saving=false;self.toast("已复制 · 请在设置中允许添加照片")}
                return
            }
            PHPhotoLibrary.shared().performChanges({
                PHAssetCreationRequest.forAsset().addResource(with:.photo,data:data,options:nil)
            }) {ok,_ in
                DispatchQueue.main.async {self.saving=false;self.toast(ok ? "已存入相册并复制图片":"已复制 · 相册保存失败")}
            }
        }
    }
}

#if targetEnvironment(simulator)
extension Viewer {
    func smokeTest() {
        guard ProcessInfo.processInfo.arguments.contains("-verifyViewer") else{return}
        DispatchQueue.main.asyncAfter(deadline:.now()+2) {
            self.display?.invalidate()
            self.display = nil
            loupe_stop()
            self.card.isHidden = true
            self.qr.image = nil
            let f=UIGraphicsImageRendererFormat()
            f.scale=1
            let test=UIGraphicsImageRenderer(size:CGSize(width:1280,height:720),format:f).jpegData(withCompressionQuality:0.95){ c in
                panel.setFill(); c.fill(CGRect(x:0,y:0,width:1280,height:720))
                mint.setFill(); c.fill(CGRect(x:540,y:244,width:200,height:16))
                ("微镜  ·  iPad" as NSString).draw(at:CGPoint(x:415,y:295),withAttributes:[.font:UIFont.systemFont(ofSize:72,weight:.bold),.foregroundColor:UIColor.white])
                ("1280 × 720    /    测试画面" as NSString).draw(at:CGPoint(x:450,y:420),withAttributes:[.font:UIFont.systemFont(ofSize:32),.foregroundColor:mint])
            }
            var data=Data([131,6,0,0]);data.append(test)
            self.link=2
            self.turns=0
            data.withUnsafeBytes { b in
                let p=Packet(b.bindMemory(to:UInt8.self).baseAddress!,data.count)!
                self.show(p)
            }
            self.view.layoutIfNeeded()
            precondition(self.photo.bounds.width>0 && self.change.isEnabled && self.snap.isEnabled)
            self.freeze();precondition(self.frozen)
            self.preview.zoomScale=2;precondition(self.preview.zoomScale==2)
            self.freeze();precondition(!self.frozen)
            for _ in 0..<4 { self.rotate() }
            precondition(self.turns==0 && self.preview.zoomScale==1)
            let dest=FileManager.default.urls(for:.documentDirectory,in:.userDomainMask)[0].appendingPathComponent("verified")
            try! Data("iPad viewer: JPEG decode, controls, freeze, zoom and rotation OK".utf8).write(to:dest)
        }
    }
}
#endif
