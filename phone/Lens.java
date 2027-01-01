package dev.cat.loupe;

import static android.hardware.camera2.CaptureRequest.*;

import android.app.Activity;
import android.graphics.*;
import android.hardware.camera2.*;
import android.hardware.camera2.params.*;
import android.media.*;
import android.os.*;
import android.util.Log;
import android.view.*;
import android.widget.*;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.*;

public class Lens extends Activity implements SurfaceHolder.Callback {
  static {
    System.loadLibrary("loupe");
  }

  static native int poll();

  static native boolean chroma(
      ByteBuffer u, ByteBuffer v, int stride, int step, int width, int height, byte[] out);

  static native void frame(byte[] bytes, int size, int flags);

  static native void close();

  final Handler ui = new Handler(Looper.getMainLooper());
  CameraDevice cam;
  CameraCaptureSession session;
  CaptureRequest.Builder req;
  CameraCharacteristics info;
  CameraManager mgr;
  ImageReader reader;
  HandlerThread worker;
  Handler encode;
  SurfaceView view;
  TextView status, mark;
  Button lens;
  boolean resumed, ready, opening, continuous, light, torch, waiting;
  volatile boolean connected, macro, active, wireless;
  volatile int flags;
  int generation, afId, afState, sw;
  String teleId = "", last = "", physical = "";
  float ratio = 1;
  CameraProfile profile;
  int width = 1920, height = 1080;
  boolean automatic;
  FrameLayout preview;

  long deadline;
  Personal personal;
  final Voice voice = new Voice(this);
  Button mic, scan;
  volatile boolean scanning, direct;
  long lastScan;
  PowerControls power;
  PowerPolicy policy;
  boolean pendingAdb;
  volatile int wakeCommand = -1, desiredRate = 30;
  volatile boolean avcActive;
  AvcEncoder avc;
  boolean previewTarget = true, rangeFailed, fpsSessionKey;
  android.util.Range<Integer> appliedRange;

  @Override
  public boolean dispatchTouchEvent(MotionEvent event) {
    if (power != null && event.getActionMasked() == MotionEvent.ACTION_DOWN) power.wake();
    return super.dispatchTouchEvent(event);
  }

  static boolean isFpsSessionKey(CameraCharacteristics c) {
    if (Build.VERSION.SDK_INT < 28 || c == null) return false;
    List<CaptureRequest.Key<?>> keys = c.getAvailableSessionKeys();
    return keys != null && keys.contains(CONTROL_AE_TARGET_FPS_RANGE);
  }

  static android.util.Range<Integer> chooseFpsRange(
      android.util.Range<Integer>[] choices, int rate) {
    android.util.Range<Integer> best = null;
    int score = Integer.MAX_VALUE;
    if (choices != null)
      for (android.util.Range<Integer> r : choices) {
        int diff = Math.abs(r.getUpper() - rate) * 100 + r.getLower();
        if (diff < score) {
          score = diff;
          best = r;
        }
      }
    return best;
  }

  void updateStream(boolean show) {
    if (session == null) return;
    int rate = scanning ? 30 : desiredRate;
    android.util.Range<Integer> next =
        fpsSessionKey || rangeFailed
            ? appliedRange
            : chooseFpsRange(
                info.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES), rate);
    boolean rangeChanged =
        !fpsSessionKey && !rangeFailed && next != null && !next.equals(appliedRange);
    if (show == previewTarget && !rangeChanged) return;
    try {
      if (show != previewTarget) {
        Surface surface = view.getHolder().getSurface();
        if (show) req.addTarget(surface);
        else req.removeTarget(surface);
        previewTarget = show;
      }
      if (rangeChanged) {
        boolean lowering = appliedRange != null && next.getUpper() < appliedRange.getUpper();
        req.set(CONTROL_AE_TARGET_FPS_RANGE, next);
        appliedRange = next;
        if (lowering && policy != null)
          policy.suppressMotion(SystemClock.elapsedRealtime() + 600);
      }
      repeat();
    } catch (Exception e) {
      Log.w("Loupe", "FPS fallback", e);
      rangeFailed = true;
      appliedRange = null;
      try {
        req.set(CONTROL_AE_TARGET_FPS_RANGE, null);
        repeat();
      } catch (Exception ex) {
        fail(ex);
      }
    }
  }

  String pending;
  boolean permissions = false;
  volatile int screens;
  volatile boolean confirming;

  void voice(boolean on) {
    getPreferences(0).edit().putBoolean("voice", on).apply();
    if (!on) {
      personal.requested = false;
      voice.stop();
      return;
    }
    if (checkSelfPermission("android.permission.RECORD_AUDIO") != 0) {
      if (!permissions) {
        permissions = true;
        requestPermissions(new String[] {"android.permission.RECORD_AUDIO"}, 2);
      }
    } else if (resumed) voice.start();
  }

  void showPair() {
    String saved = Pair.call(10);
    String[] rows = saved.isEmpty() ? new String[0] : saved.split("\n");
    String[] options = new String[rows.length + 3];
    options[0] = "扫描显示端二维码";
    options[1] = "从图片识别二维码";
    for (int n = 0; n < rows.length; n++) {
      String[] fields = rows[n].split("[|]");
      options[n + 2] = fields[1] + "  ·  " + fields[2];
    }
    options[options.length - 1] = "返回角色选择";
    new android.app.AlertDialog.Builder(this)
        .setTitle("显示端  ·  " + screens + " 台在线")
        .setItems(
            options,
            (d, i) -> {
              if (i == 0) {
                scanning = true;
                if (macro) change(false);
                Pair.note(this, "将显示端二维码放入画面，点配对键取消");
              }
              if (i == 1) {
                android.content.Intent pick =
                    new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
                pick.setType("image/*");
                startActivityForResult(pick, 7);
              }
              if (i >= 2 && i < options.length - 1) {
                String[] fields = rows[i - 2].split("[|]");
                new android.app.AlertDialog.Builder(this)
                    .setTitle("移除 " + fields[1] + "？")
                    .setMessage("仅断开并忘记这台显示端，其他屏幕不受影响。再次连接需重新扫码。")
                    .setPositiveButton(
                        "移除",
                        (a, b) ->
                            Pair.note(
                                this,
                                Pair.link(11, fields[0]).equals("ok") ? "已移除显示端" : "列表已变化，请重新查看"))
                    .setNegativeButton("取消", null)
                    .show();
              }
              if (i == options.length - 1) {
                startActivity(
                    new android.content.Intent(this, Pair.class)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP));
                finish();
              }
            })
        .show();
  }

  public void onActivityResult(int r, int result, android.content.Intent data) {
    if (r != 7 || result != RESULT_OK || data == null) return;
    try {
      ImageDecoder.Source source = ImageDecoder.createSource(getContentResolver(), data.getData());
      Bitmap b =
          ImageDecoder.decodeBitmap(
              source,
              (d, i, s) -> {
                d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                d.setTargetSampleSize(
                    Math.max(1, Math.max(i.getSize().getWidth(), i.getSize().getHeight()) / 1280));
              });
      int w = b.getWidth(), h = b.getHeight();
      int[] pixels = new int[w * h];
      b.getPixels(pixels, 0, w, 0, 0, w, h);
      String t = Pair.decode(new com.google.zxing.RGBLuminanceSource(w, h, pixels));
      if (t == null) throw new Exception();
      pending = t;
    } catch (Exception e) {
      Pair.note(this, "没有识别到有效的微镜二维码");
    }
  }

  void confirm(String t) {
    if (!resumed) return;
    new android.app.AlertDialog.Builder(this)
        .setTitle("添加显示端？")
        .setMessage("局域网地址 " + t.split(":")[2] + "\n确认后这台设备可查看画面并控制镜头。已配对的其他屏幕会保持连接。")
        .setPositiveButton(
            "连接",
            (a, b) -> {
              Pair.refresh(this);
              int before = screens;
              if (!Pair.link(5, t).equals("ok")) {
                Pair.note(this, "请检查配对码、等待当前配对完成或移除闲置设备（最多 8 台）");
                return;
              }
              int token = generation;
              ui.postDelayed(
                  () -> {
                    if (token == generation && screens <= before)
                      Pair.note(this, "尚未连接，请检查同一局域网、配对码时效和显示端权限");
                  },
                  16000);
            })
        .setNegativeButton("取消", null)
        .setOnDismissListener(d -> confirming = false)
        .show();
  }

  public void onCreate(Bundle saved) {
    super.onCreate(saved);
    personal = new Personal(this);
    getWindow()
        .addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SECURE);
    mgr = getSystemService(CameraManager.class);
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(1);
    box.setGravity(Gravity.CENTER);
    box.setBackgroundColor(Design.BG);
    Design.insets(box);
    status = Design.text(this, "", 14, Design.MINT);
    status.setText("微镜   /   正在启动");
    box.addView(status, -1, Design.dp(this, 48));
    sw = getResources().getDisplayMetrics().widthPixels;
    preview = new FrameLayout(this);
    FrameLayout area = new FrameLayout(this);
    area.setBackgroundColor(0xff05080c);
    area.addView(preview, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
    box.addView(area, new LinearLayout.LayoutParams(-1, 0, 1));
    area.addOnLayoutChangeListener(
        (v, l, t, r, b, ol, ot, or, ob) -> {
          int height = Math.min(b - t, (r - l) * this.width / this.height);
          if (height > 0)
            preview.setLayoutParams(
                new FrameLayout.LayoutParams(
                    height * this.height / this.width, height, Gravity.CENTER));
        });
    view = new SurfaceView(this);
    preview.addView(view);
    mark = new TextView(this);
    mark.setBackgroundColor(0x50aaffdd);
    mark.setText("＋");
    mark.setTextColor(Color.WHITE);
    mark.setGravity(Gravity.CENTER);
    mark.setTextSize(23);
    preview.addView(mark, 112, 112);
    mark.setVisibility(View.INVISIBLE);

    view.getHolder().addCallback(this);
    view.setOnTouchListener(
        (v, e) -> {
          if (e.getAction() == MotionEvent.ACTION_UP)
            focus(e.getY() / v.getHeight(), 1 - e.getX() / v.getWidth());
          return true;
        });
    buttons = new LinearLayout(this);
    box.addView(buttons, -1, -2);
    scan =
        Pair.btn(
            this,
            "配对",
            v -> {
              if (scanning) scanning = false;
              else showPair();
            });
    mic = Pair.btn(this, "手机语音", v -> voice(voice.running == null));
    buttons.addView(scan);
    buttons.addView(mic);
    buttons.addView(Pair.btn(this, "个人口令", v -> personal.show()));
    lens = Pair.btn(this, "镜头", v -> chooseLens());
    buttons.addView(lens);
    exposureButton =
        Pair.btn(
            this,
            "曝光",
            v -> {
              if (session != null)
                ExposurePanel.show(this, exposureState, exposure.step, this::applyExposure);
            });
    buttons.addView(exposureButton);
    buttons.addView(Pair.btn(this, "停止", v -> finish()));
    setContentView(box);
    power = new PowerControls(this, buttons, area);

    Design.bar(buttons);
  }

  private LinearLayout buttons;
  private boolean requestedCamera;

  private void requestCamera() {
    if (requestedCamera) return;
    requestedCamera = true;
    if (checkSelfPermission("android.permission.CAMERA") != 0) {
      permissions = true;
      requestPermissions(new String[] {"android.permission.CAMERA"}, 1);
    }
  }

  public void onRequestPermissionsResult(int r, String[] p, int[] v) {
    permissions = false;
    if (r == 2 && (v.length == 0 || v[0] != 0)) {
      voice(false);
      Pair.note(this, "请在应用权限中允许麦克风");
    }
    if (r == 2 && v.length > 0 && v[0] == 0) voice(true);
    start();
  }

  public void onResume() {
    super.onResume();
    beginCapture();
  }

  private void beginCapture() {
    status.setText("微镜   /   正在启动");
    if (!permissions) requestCamera();
    resumed = true;
    Pair.init(this, 1);
    power.start();
    start();
    if (pending != null) {
      confirm(pending);
      pending = null;
    }
    if (getPreferences(0).getBoolean("voice", false)
        && !permissions
        && checkSelfPermission("android.permission.RECORD_AUDIO") == 0) voice(true);
  }

  public void onPause() {
    if (!permissions) personal.requested = false;
    resumed = false;
    confirming = false;
    scanning = false;
    voice.stop();
    power.stop();
    Pair.call(0);
    release();
    super.onPause();
  }

  public void surfaceCreated(SurfaceHolder h) {
    ready = true;
    start();
  }

  public void surfaceDestroyed(SurfaceHolder h) {
    ready = false;
    release();
  }

  public void surfaceChanged(SurfaceHolder h, int f, int w, int d) {}

  void release() {
    generation++;
    afId++;
    opening = false;
    waiting = false;
    req = null;
    if (session != null) {
      session.close();
      session = null;
    }
    if (cam != null) {
      cam.close();
      cam = null;
    }
    if (worker != null) {
      encode.post(
          () -> {
            if (avc != null) avc.close();
            avc = null;
            avcActive = false;
          });
      worker.quitSafely();
      try {
        worker.join();
      } catch (InterruptedException ignored) {
      }
      worker = null;
    }
    if (reader != null) {
      reader.close();
      reader = null;
    }
    if (!power.sleeping) close();
    wakeCommand = -1;
    pendingAdb = false;
    light = connected = active = direct = false;
    screens = 0;
    afState = 0;
    last = "";
    mark.setVisibility(View.INVISIBLE);
  }

  void fail(Exception ex) {
    Log.e("Loupe", "camera", ex);
    release();
    status.setText("相机不可用，请重新打开微镜");
  }

  int maxPixels = 1920 * 1080;

  void retryStream(Exception ex) {
    if (width * height <= 640 * 480) {
      fail(ex);
      return;
    }
    maxPixels = width * height > 1280 * 720 ? 1280 * 720 : 640 * 480;
    Log.w("Loupe", "Retrying smaller preview", ex);
    release();
    int token = generation;
    ui.postDelayed(
        () -> {
          if (token == generation) start();
        },
        250);
  }

  void start() {
    if (power.sleeping || !ready || !resumed || opening || cam != null) return;
    if (checkSelfPermission("android.permission.CAMERA") != 0) {
      status.setText("请允许微镜使用相机");
      return;
    }
    final int g = generation;
    try {
      profile = CameraProfile.find(mgr, maxPixels);
      String id = profile.id;
      info = profile.info;
      android.util.Range<Integer> range =
          info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
      android.util.Rational unit = info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
      exposure =
          new Exposure(
              range == null ? 0 : range.getLower(),
              range == null ? 0 : range.getUpper(),
              unit == null ? 0 : unit.floatValue(),
              Boolean.TRUE.equals(info.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE)),
              Boolean.TRUE.equals(info.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE)));
      exposureState = exposure.state();
      exposureButton.setSelected(false);
      teleId = profile.tele;
      ratio = profile.ratio;
      physical = "";
      width = profile.size.getWidth();
      height = profile.size.getHeight();
      view.getHolder().setFixedSize(width, height);
      View area = (View) preview.getParent();
      int h = Math.min(area.getHeight(), area.getWidth() * width / height);
      if (h > 0)
        preview.setLayoutParams(
            new FrameLayout.LayoutParams(h * height / width, h, Gravity.CENTER));
      if (nv == null || nv.length != width * height * 3 / 2 || full.width() != width) {
        nv = new byte[width * height * 3 / 2];
        yuv = new YuvImage(nv, ImageFormat.NV21, width, height, null);
        full = new Rect(0, 0, width, height);
      }
      lens.setEnabled(!teleId.isEmpty());
      torch = Boolean.TRUE.equals(info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE));
      continuous = profile.continuous || profile.video;
      automatic = profile.policy != null;
      macro = false;
      opening = true;
      mgr.openCamera(
          id,
          new CameraDevice.StateCallback() {
            public void onOpened(CameraDevice c) {
              if (g != generation) {
                c.close();
                return;
              }
              cam = c;
              opening = false;
              try {
                previewTarget = true;
                rangeFailed = false;
                fpsSessionKey = isFpsSessionKey(info);
                appliedRange = null;
                desiredRate = 30;
                policy = new PowerPolicy();
                policy.interact(SystemClock.elapsedRealtime());
                worker = new HandlerThread("loupe-video");
                worker.start();
                encode = new Handler(worker.getLooper());
                reader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, 3);
                reader.setOnImageAvailableListener(im -> send(im, g), encode);
                Surface a = view.getHolder().getSurface(), b = reader.getSurface();
                req = c.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                Log.i(
                    "Loupe",
                    "fpsSessionKey="
                        + fpsSessionKey
                        + " defaultFps="
                        + req.get(CONTROL_AE_TARGET_FPS_RANGE));
                req.addTarget(a);
                req.addTarget(b);
                c.createCaptureSession(
                    Arrays.asList(a, b),
                    new CameraCaptureSession.StateCallback() {
                      public void onConfigured(CameraCaptureSession s) {
                        if (g != generation) {
                          s.close();
                          return;
                        }
                        session = s;
                        change(false);
                        power.refresh();
                      }

                      public void onConfigureFailed(CameraCaptureSession s) {
                        if (g == generation) retryStream(new Exception("session"));
                      }
                    },
                    ui);
              } catch (Exception e) {
                retryStream(e);
              }
            }

            public void onDisconnected(CameraDevice c) {
              onError(c, 0);
            }

            public void onError(CameraDevice c, int i) {
              c.close();
              if (g == generation) fail(new Exception("open " + i));
            }
          },
          ui);
    } catch (Exception ex) {
      fail(ex);
    }
  }

  void show() {
    flags =
        (continuous ? 1 : 0)
            | (torch ? 2 : 0)
            | (light ? 4 : 0)
            | (afState == 1 ? 8 : 0)
            | (macro ? 16 : 0)
            | (active ? 32 : 0)
            | (afState == 2 ? 64 : 0)
            | (!teleId.isEmpty() ? 128 : 0)
            | (automatic ? 512 : 0)
            | (profile.policy != null ? 1024 : 0);
    String micText = voice.ready ? "语音已开" : voice.running != null ? "启动中" : "手机语音";
    mic.setSelected(voice.ready);
    lens.setSelected(macro || automatic);
    String label = automatic ? "自动微距" : teleId.isEmpty() ? "仅主摄" : macro ? "长焦" : "主摄";
    if (!label.contentEquals(lens.getText())) lens.setText(label);
    scan.setSelected(scanning);
    if (!micText.contentEquals(mic.getText())) mic.setText(micText);
    String scanText = scanning ? "取消扫码" : "配对";
    if (!scanText.contentEquals(scan.getText())) scan.setText(scanText);
    String text =
        scanning
            ? "扫码中 · 对准显示端二维码"
            : (direct ? "直连 " + screens + " 台" : connected ? (wireless ? "Wi-Fi" : "USB") : "微镜")
                + "  ·  "
                + (active ? "长焦" : macro ? "变焦 · 未确认长焦" : "主摄")
                + "  ·  "
                + (waiting ? "对焦中" : afState == 2 ? "未合焦" : afState == 1 ? "对焦成功" : "点按对焦")
                + (connected ? " · " + (avcActive ? "H.264" : "JPEG") + " ≤" + desiredRate : "")
                + (power.heat > 0 ? " · 控温" : "");
    if (!text.equals(last)) {
      status.setText(text);
      last = text;
    }
  }

  final CameraCaptureSession.CaptureCallback cb =
      new CameraCaptureSession.CaptureCallback() {
        public void onCaptureCompleted(
            CameraCaptureSession s, CaptureRequest request, TotalCaptureResult result) {
          if (s != session || !Objects.equals(request.getTag(), afId)) return;
          String id = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID);
          if (id != null && !id.equals(physical)) {
            boolean hadPhysical = !physical.isEmpty();
            physical = id;
            if (hadPhysical && policy != null)
              policy.suppressMotion(SystemClock.elapsedRealtime() + 600);
            Log.i(
                "Loupe", "active=" + id + " focal=" + result.get(CaptureResult.LENS_FOCAL_LENGTH));
          }
          active = !teleId.isEmpty() && teleId.equals(id);
          Integer state = result.get(CaptureResult.CONTROL_AF_STATE);
          if (waiting
              && Objects.equals(request.getTag(), afId)
              && state != null
              && (state == 4 || state == 5)) {
            waiting = false;
            afState = state == 4 ? 1 : 2;
            Log.i(
                "Loupe",
                "AF state="
                    + state
                    + " active="
                    + id
                    + " region="
                    + Arrays.toString(result.get(CaptureResult.CONTROL_AF_REGIONS)));
            mark.setBackgroundColor(state == 4 ? 0x7755ffaa : 0x77ff7733);
          }
          if (waiting && SystemClock.elapsedRealtime() > deadline) {
            waiting = false;
            afState = 2;
          }
          if (automatic && !scanning && !waiting && afState == 0) {
            Float distance = result.get(CaptureResult.LENS_FOCUS_DISTANCE);
            long now = SystemClock.elapsedRealtime();
            boolean good = state != null && (state == 2 || state == 4);
            boolean failed = state != null && (state == 5 || state == 6);
            float lastDistance = distance == null ? Float.NaN : distance;
            int action = profile.policy.update(now, macro, active, good, failed, lastDistance);
            if (action != 0) {
              Log.i(
                  "Loupe",
                  "auto="
                      + action
                      + " distance="
                      + lastDistance
                      + " confirmed="
                      + active
                      + " state="
                      + state);
              change(action > 0);
            }
          }
          show();
        }
      };

  void repeat() throws Exception {
    req.set(CONTROL_AF_TRIGGER, CONTROL_AF_TRIGGER_IDLE);
    session.setRepeatingRequest(req.build(), cb, ui);
  }

  void resetAF() throws Exception {
    afId++;
    waiting = false;
    afState = 0;
    mark.setVisibility(View.INVISIBLE);
    req.setTag(afId);
    if (!continuous && !profile.single) {
      repeat();
      return;
    }
    req.set(CONTROL_AF_TRIGGER, CONTROL_AF_TRIGGER_CANCEL);
    session.capture(req.build(), null, ui);
    req.set(
        CONTROL_AF_MODE,
        profile.continuous
            ? CONTROL_AF_MODE_CONTINUOUS_PICTURE
            : profile.video
                ? CONTROL_AF_MODE_CONTINUOUS_VIDEO
                : profile.single ? CONTROL_AF_MODE_AUTO : CONTROL_AF_MODE_OFF);
    req.set(CONTROL_AF_REGIONS, null);
    req.set(CONTROL_AE_REGIONS, null);
    repeat();
  }

  void chooseLens() {
    if (session == null || scanning) return;
    String[] choices =
        profile.policy == null ? new String[] {"主摄", "长焦"} : new String[] {"主摄", "长焦", "自动微距"};
    new android.app.AlertDialog.Builder(this)
        .setTitle("镜头模式")
        .setSingleChoiceItems(
            choices,
            automatic ? 2 : macro ? 1 : 0,
            (d, i) -> {
              d.dismiss();
              mode(i);
            })
        .show();
  }

  void mode(int n) {
    if (session == null || scanning) return;
    if (n == 2 && profile.policy == null) {
      Pair.note(this, "此设备未提供可靠的近摄参数");
      return;
    }
    automatic = n == 2;
    if (profile.policy != null) profile.policy.blocked = false;
    change(n == 1);
  }

  void change(boolean on) {
    if (session == null) return;
    try {
      macro = on && !teleId.isEmpty();
      if (profile.policy != null) profile.policy.reset(SystemClock.elapsedRealtime());
      if (Build.VERSION.SDK_INT >= 30 && !teleId.isEmpty())
        req.set(CONTROL_ZOOM_RATIO, macro ? ratio : 1f);
      resetAF();
      show();
    } catch (Exception e) {
      if (!teleId.isEmpty()) {
        teleId = "";
        automatic = macro = active = false;
        profile.policy = null;
        lens.setEnabled(false);
        try {
          if (Build.VERSION.SDK_INT >= 30) req.set(CONTROL_ZOOM_RATIO, null);
          resetAF();
          show();
          Pair.note(this, "镜头切换不可用，已恢复主摄");
          return;
        } catch (Exception ignored) {
        }
      }
      fail(e);
    }
  }

  void focus(float x, float y) {
    if (session == null) return;
    try {
      Rect a = info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
      if (a == null || (!profile.single && !continuous)) {
        Pair.note(this, "当前镜头不支持点按对焦");
        return;
      }
      if (profile.policy != null) profile.policy.reset(SystemClock.elapsedRealtime());
      int w = Math.min(a.width(), a.height() * width / height), h = w * height / width;
      int px = a.centerX() + Math.round((x - .5f) * w),
          py = a.centerY() + Math.round((y - .5f) * h),
          d = h / 14;
      Rect r = new Rect(px - d, py - d, px + d, py + d);
      r.intersect(a);
      MeteringRectangle[] region = {new MeteringRectangle(r, 1000)};
      afId++;
      final int token = afId;
      req.set(CONTROL_AF_TRIGGER, CONTROL_AF_TRIGGER_CANCEL);
      session.capture(req.build(), null, ui);
      req.setTag(token);
      if (profile.single) req.set(CONTROL_AF_MODE, CONTROL_AF_MODE_AUTO);
      if ((info.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) == null
              ? 0
              : info.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF))
          > 0) req.set(CONTROL_AF_REGIONS, region);
      if ((info.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) == null
              ? 0
              : info.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE))
          > 0) req.set(CONTROL_AE_REGIONS, region);
      req.set(CONTROL_AF_TRIGGER, CONTROL_AF_TRIGGER_START);
      session.capture(req.build(), cb, ui);
      waiting = true;
      deadline = SystemClock.elapsedRealtime() + 2300;
      afState = 0;
      repeat();
      mark.setX((1 - y) * view.getWidth() - 56);
      mark.setY(x * view.getHeight() - 56);
      mark.setBackgroundColor(0x66ffffff);
      mark.setVisibility(View.VISIBLE);
      Log.i("Loupe", "focus=" + x + "," + y + " rect=" + r);
      ui.postDelayed(
          () -> {
            if (session != null && token == afId)
              try {
                resetAF();
              } catch (Exception ex) {
                fail(ex);
              }
          },
          3200);
    } catch (Exception e) {
      fail(e);
    }
  }

  Exposure exposure;
  volatile int exposureState;
  long lastSample;
  Button exposureButton;
  static final byte[] reserved = new byte[12];

  void applyExposure(int value) {
    if (session == null) return;
    if (value >= 0) exposure.set(value, SystemClock.elapsedRealtime());
    try {
      if (exposure.low != exposure.high) req.set(CONTROL_AE_EXPOSURE_COMPENSATION, exposure.actual);
      if ((exposure.caps & Exposure.CAN_AE) != 0)
        req.set(CONTROL_AE_LOCK, (exposure.modes & Exposure.AE) != 0);
      if ((exposure.caps & Exposure.CAN_WB) != 0)
        req.set(CONTROL_AWB_LOCK, (exposure.modes & Exposure.WB) != 0);
      repeat();
      exposureState = exposure.state();
      exposureButton.setSelected(exposure.modes != 0 || exposure.base != 0);
    } catch (Exception e) {
      fail(e);
    }
  }

  void command(int cmd) {
    if (session == null) return;
    switch (cmd & 255) {
      case 13:
        applyExposure((cmd >> 8) & 511);
        break;
      case 2:
        if (torch)
          try {
            light = !light;
            req.set(FLASH_MODE, light ? FLASH_MODE_TORCH : FLASH_MODE_OFF);
            repeat();
          } catch (Exception e) {
            fail(e);
          }
        break;
      case 3:
        focus(.5f, .5f);
        break;
      case 4:
        focus((cmd >> 8 & 255) / 255f, (cmd >> 16 & 255) / 255f);
        break;
      case 12:
        mode(2);
        break;
      case 5:
        mode(1);
        break;
      case 6:
        mode(0);
        break;
      case 9:
        finish();
        break;
      case 10:
        voice(true);
        break;
      case 11:
        voice(false);
        break;
    }
  }

  byte[] nv;

  static final class Output extends ByteArrayOutputStream {
    Output() {
      super(384 * 1024);
    }

    byte[] bytes() {
      return buf;
    }
  }

  final Output buf = new Output();
  YuvImage yuv;
  Rect full;

  void send(ImageReader im, int g) {
    try (Image image = im.acquireLatestImage()) {
      if (image == null) return;
      if (scanning && SystemClock.elapsedRealtime() - lastScan > 220) {
        lastScan = SystemClock.elapsedRealtime();
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer y = plane.getBuffer();
        byte[] luma = new byte[y.remaining()];
        y.get(luma);
        String value =
            Pair.decode(
                new com.google.zxing.PlanarYUVLuminanceSource(
                    luma, plane.getRowStride(), height, 0, 0, width, height, false));
        if (value != null && scanning) {
          confirming = true;
          scanning = false;
          ui.post(
              () -> {
                if (g == generation) confirm(value);
                else confirming = false;
              });
        }
      }
      int settings = exposureState;
      long sampleTime = SystemClock.elapsedRealtime();
      if (!scanning && (settings & 320) == 256 && sampleTime - lastSample >= 200) {
        lastSample = sampleTime;
        Image.Plane luma = image.getPlanes()[0];
        int bright =
            Exposure.highlights(
                luma.getBuffer(), width, height, luma.getRowStride(), luma.getPixelStride());
        ui.post(
            () -> {
              if (g == generation
                  && session != null
                  && settings == exposureState
                  && exposure.adjust(bright, sampleTime)) applyExposure(-1);
            });
      }
      int cmd = wakeCommand;
      if (cmd >= 0) wakeCommand = -1;
      else if (pendingAdb) {
        cmd = 1;
        pendingAdb = false;
      } else cmd = poll();
      boolean supportsAvc = (cmd & (1 << 24)) != 0;
      connected = cmd >= 0;
      direct = cmd > 0 && (cmd & (1 << 25)) != 0;
      screens = direct ? (cmd >>> 27) & 15 : 0;
      boolean slow = direct && (cmd & (1 << 26)) != 0;
      if (direct) {
        cmd &= 0xffffff;
        wireless = true;
      }
      if (cmd < 0) wireless = false;
      if (cmd <= 0) {
        if (!connected && avc != null) {
          avc.close();
          avc = null;
          avcActive = false;
        }
        if (!connected) desiredRate = power.heat == 2 ? 10 : power.heat == 1 ? 20 : 30;
        return;
      }
      if (cmd == 7 || cmd == 8) {
        wireless = cmd == 7;
        cmd = 1;
      }
      final int action = cmd;
      if (action != 1)
        ui.post(
            () -> {
              if (g == generation) command(action);
            });
      boolean urgent = action != 1 || voice.shot.get() || scanning || confirming;
      if (urgent || sampleTime - power.touched < 600) policy.interact(sampleTime);
      if (power.adaptive) {
        Image.Plane y = image.getPlanes()[0];
        policy.motion(
            y.getBuffer(), width, height, y.getRowStride(), y.getPixelStride(), sampleTime);
      }
      desiredRate = policy.rate(sampleTime, power.adaptive, power.heat);
      // LAN is push-based. ADB needs a reply for every request.
      if (!policy.due(sampleTime, desiredRate, urgent)) {
        pendingAdb = !direct;
        return;
      }
      // Keep existing connections alive without broadcasting another display's QR.
      if (scanning || confirming) {
        Arrays.fill(nv, 0, width * height, (byte) 16);
        Arrays.fill(nv, width * height, nv.length, (byte) 128);
        buf.reset();
        if (yuv.compressToJpeg(full, 50, buf)) frame(buf.bytes(), buf.size(), flags);
        return;
      }
      if (power.hardware && direct && supportsAvc) {
        if (avc == null) avc = new AvcEncoder(width, height);
        byte[] packet = avc.encode(image, settings, exposure.step);
        if (packet != null) {
          avcActive = true;
          frame(
              packet,
              packet.length,
              flags
                  | (desiredRate << 24)
                  | 0x80000000
                  | (voice.ready ? 256 : 0)
                  | (voice.shot.getAndSet(false) ? 65536 : 0));
          return;
        }
      } else if (avc != null) {
        avc.close();
        avc = null;
      }
      avcActive = false;
      Image.Plane[] planes = image.getPlanes();
      for (int i = 0; i < 3; i++) {
        Image.Plane p = planes[i];
        ByteBuffer buf = p.getBuffer();
        int stride = p.getRowStride(),
            step = p.getPixelStride(),
            w = i == 0 ? width : width / 2,
            h = i == 0 ? height : height / 2;
        if (i == 1
            && planes[2].getRowStride() == stride
            && planes[2].getPixelStride() == step
            && chroma(buf, planes[2].getBuffer(), stride, step, width, height, nv)) break;
        for (int row = 0; row < h; row++) {
          int dst = i == 0 ? row * w : width * height + row * width + (2 - i);
          if (i == 0 && step == 1) {
            buf.position(row * stride);
            buf.get(nv, dst, w);
          } else
            for (int col = 0; col < w; col++)
              nv[dst + col * (i == 0 ? 1 : 2)] = buf.get(row * stride + col * step);
        }
      }
      if ((settings & Exposure.AUTO) != 0) {
        int stops = ((settings & 63) - (settings >> 21 & 63));
        Exposure.lift(nv, width * height, stops * exposure.step);
      }
      buf.reset();
      buf.write(reserved, 0, reserved.length);
      if (!yuv.compressToJpeg(full, slow ? 71 : wireless ? 84 : 89, buf)) return;
      Exposure.tag(buf.bytes(), settings, exposure.step);
      frame(
          buf.bytes(),
          buf.size(),
          flags
              | (desiredRate << 24)
              | (voice.ready ? 256 : 0)
              | (voice.shot.getAndSet(false) ? 65536 : 0));
    } catch (Exception e) {
      Log.e("Loupe", "encode", e);
    }
  }
}
