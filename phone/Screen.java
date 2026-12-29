package dev.cat.loupe;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.provider.MediaStore;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.concurrent.*;

public class Screen extends Activity {
  final Handler ui = new Handler(Looper.getMainLooper());
  final ExecutorService pool = Executors.newSingleThreadExecutor();
  ImageView image;
  TextView info;
  Button pause, macro, zoom, mic;
  boolean held, busy, online, saving;
  final AvcDecoder decoder = new AvcDecoder();
  Bitmap spare;
  int flags, exposureState;
  float step;
  Button exposureButton;
  float scale = 1;
  long expiry;
  Bitmap shown;

  public void onCreate(Bundle b) {
    super.onCreate(b);
    getWindow()
        .addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SECURE);
    LinearLayout root = new LinearLayout(this);
    root.setGravity(Gravity.CENTER);
    root.setOrientation(1);
    root.setBackgroundColor(Design.BG);
    Design.insets(root);
    info = Design.text(this, "微镜  ·  显示端", 14, Design.MINT);
    root.addView(info, -1, Design.dp(this, 42));
    FrameLayout viewport = new FrameLayout(this);
    root.addView(viewport, new LinearLayout.LayoutParams(-1, 0, 1));
    image = new ImageView(this);
    image.setScaleType(ImageView.ScaleType.FIT_CENTER);
    viewport.addView(image);
    viewport.setOnTouchListener(
        (v, e) -> {
          if (e.getAction() == MotionEvent.ACTION_UP && online && !held && shown != null) {
            float k =
                Math.min(
                        (float) v.getWidth() / shown.getWidth(),
                        (float) v.getHeight() / shown.getHeight())
                    * scale;
            float x = .5f - (e.getX() - v.getWidth() / 2f) / k / shown.getWidth(),
                y = .5f - (e.getY() - v.getHeight() / 2f) / k / shown.getHeight();
            if (x >= 0 && x <= 1 && y >= 0 && y <= 1)
              command(4 | (Math.round(255 * x) << 8) | (Math.round(255 * y) << 16));
          }
          return true;
        });
    LinearLayout bar = new LinearLayout(this);
    bar.setGravity(Gravity.CENTER);
    root.addView(bar, -1, -2);
    Button pair = Pair.btn(this, "配对", v -> options());
    bar.addView(pair);
    macro = Pair.btn(this, "微距", v -> lensOptions());
    bar.addView(macro);
    exposureButton =
        Pair.btn(
            this,
            "曝光",
            v ->
                ExposurePanel.show(
                    this,
                    exposureState,
                    step,
                    n -> {
                      if (!held) command(13 | (n << 8));
                    }));
    exposureButton.setEnabled(false);
    bar.addView(exposureButton);
    bar.addView(Pair.btn(this, "对焦", v -> command(3)));
    zoom =
        Pair.btn(
            this,
            "放大",
            v -> {
              if (online || held) {
                scale = scale >= 8 ? 1 : scale * 2;
                image.setScaleX(scale);
                image.setScaleY(scale);
                zoom.setText((int) scale + "×");
              }
            });
    bar.addView(zoom);
    pause =
        Pair.btn(
            this,
            "定格",
            v -> {
              if (shown != null) {
                held = !held;
                if (!held && !online) {
                  image.setImageDrawable(null);
                  shown = null;
                }
                pause.setText(held ? "继续" : "定格");
              }
            });
    bar.addView(pause);
    mic = Pair.btn(this, "语音", v -> command((flags & 256) == 0 ? 10 : 11));
    bar.addView(mic);
    Button snap = Pair.btn(this, "拍照", v -> save());
    Design.style(snap, true);
    bar.addView(snap);
    bar.addView(Pair.btn(this, "返回", v -> finish()));
    Design.bar(bar);
    setContentView(root);
    pair.requestFocus();
  }

  void command(int n) {
    if (online) Pair.link(8, "" + n);
  }

  void lensOptions() {
    if (!online || held || (flags & 128) == 0) return;
    String[] list =
        (flags & 1024) != 0 ? new String[] {"主摄", "长焦", "自动微距"} : new String[] {"主摄", "长焦"};
    new AlertDialog.Builder(this)
        .setTitle("镜头模式")
        .setSingleChoiceItems(
            list,
            (flags & 512) != 0 ? 2 : (flags & 16) != 0 ? 1 : 0,
            (d, i) -> {
              d.dismiss();
              command(i == 2 ? 12 : i == 1 ? 5 : 6);
            })
        .show();
  }

  void options() {
    new AlertDialog.Builder(this)
        .setTitle("显示端配对")
        .setItems(
            new String[] {"刷新一次性二维码", "断开并忘记拍摄端", "撤销本次邀请"},
            (d, i) -> {
              if (i == 0) {
                if (online || Pair.call(6).equals("known")) {
                  Pair.note(this, "请先断开已配对的手机");
                  return;
                }
                invite();
              }
              if (i == 1)
                new AlertDialog.Builder(this)
                    .setMessage("断开并删除配对记录？")
                    .setPositiveButton(
                        "忘记",
                        (a, b) -> {
                          Pair.call(4);
                          Pair.init(this, 2);
                          held = online = false;
                          shown = null;
                          invite();
                        })
                    .setNegativeButton("取消", null)
                    .show();
              if (i == 2) {
                Pair.call(7);
                expiry = 0;
                if (!online) image.setImageDrawable(null);
              }
            })
        .show();
  }

  void invite() {
    try {
      String t = Pair.call(3);
      if (t.isEmpty()) throw new IOException();
      held = false;
      pause.setText("定格");
      zoom.setText("放大");
      shown = null;
      image.setRotation(0);
      image.setScaleX(1);
      image.setScaleY(1);
      scale = 1;
      image.setImageBitmap(Pair.qr(t));
      expiry = SystemClock.elapsedRealtime() + 600000;
    } catch (Exception e) {
      Pair.note(this, "未找到局域网，请联网后刷新");
    }
  }

  public void onResume() {
    super.onResume();
    Pair.init(this, 2);
    if (Pair.call(6).equals("idle")) invite();
    ui.post(loop);
  }

  public void onPause() {
    ui.removeCallbacks(loop);
    pool.execute(decoder::close);
    Pair.call(0);
    online = false;
    spare = null;
    expiry = 0;
    pause.setText("定格");
    image.setImageDrawable(null);
    shown = null;
    held = false;
    super.onPause();
  }

  public void onDestroy() {
    pool.execute(decoder::close);
    pool.shutdown();
    super.onDestroy();
  }

  final Runnable loop =
      new Runnable() {
        public void run() {
          String state = Pair.call(6);
          boolean prev = online;
          online = state.equals("live");
          if (prev && !online) pool.execute(decoder::close);
          if (prev && !online && !held) {
            image.setImageDrawable(null);
            shown = null;
          }
          if (online) {
            expiry = 0;
            if (!busy) {
              byte[] data = Pair.take();
              if (data != null && data.length > 4) {
                flags = (data[0] & 255) | ((data[1] & 7) << 8);
                java.nio.ByteBuffer meta = java.nio.ByteBuffer.wrap(data);
                exposureState =
                    data.length >= 18
                            && meta.getInt(4) == 0xffd8ffef
                            && meta.getInt(8) == 0x000a4c45
                        ? meta.getInt(12)
                        : 0;
                if (exposureState != 0) step = (meta.getShort(16) & 65535) / 1000f;
                boolean shot = data[2] != 0;
                if (held) {
                  if (shot) save();
                } else {
                  busy = true;
                  final Bitmap reuse = spare;
                  spare = null;
                  pool.execute(
                      () -> {
                        BitmapFactory.Options opt = new BitmapFactory.Options();
                        opt.inMutable = true;
                        opt.inBitmap = reuse;
                        Bitmap decoded;
                        if (data[3] < 0) decoded = decoder.decode(data, reuse);
                        else
                          try {
                            decoded = BitmapFactory.decodeByteArray(data, 4, data.length - 4, opt);
                          } catch (IllegalArgumentException ex) {
                            opt.inBitmap = null;
                            decoded = BitmapFactory.decodeByteArray(data, 4, data.length - 4, opt);
                          }
                        final Bitmap b = decoded;
                        ui.post(
                            () -> {
                              busy = false;
                              if (b != null && online && !held) {
                                spare = shown;
                                shown = b;
                                image.setImageBitmap(b);
                                image.setRotation(180);
                              }
                              if (shot && online) save();
                            });
                      });
                }
              }
            }
          }
          long left = (expiry - SystemClock.elapsedRealtime()) / 1000;
          if (expiry > 0 && left <= 0) {
            Pair.call(7);
            expiry = 0;
            image.setImageDrawable(null);
          }
          String text =
              online
                  ? "局域网直连  ·  "
                      + ((flags & 32) != 0 ? "长焦" : (flags & 16) != 0 ? "变焦 · 未确认长焦" : "主摄")
                      + ((flags & 8) != 0 ? "  ·  对焦成功" : "")
                  : state.equals("error")
                      ? "无法监听，请检查网络或端口"
                      : expiry > 0
                          ? "拍摄端点「配对」扫码   ·   " + left + " 秒有效"
                          : state.equals("known") ? "已配对，等待手机重连" : "点「配对」刷新二维码";
          if (held) text += "   ·   已定格";
          if (!text.contentEquals(info.getText())) info.setText(text);
          exposureButton.setEnabled(online && !held && exposureState != 0);
          exposureButton.setSelected(online && (exposureState & 511) != 31);
          macro.setEnabled(online && !held && (flags & 128) != 0);
          macro.setSelected(online && (flags & (512 | 16)) != 0);
          mic.setSelected(online && (flags & 256) != 0);
          pause.setSelected(held);
          String lensText = (flags & 512) != 0 ? "自动微距" : (flags & 16) != 0 ? "长焦" : "镜头";
          if (!lensText.contentEquals(macro.getText())) macro.setText(lensText);
          String voiceText = mic.isSelected() ? "语音开" : "语音";
          if (!voiceText.contentEquals(mic.getText())) mic.setText(voiceText);
          ui.postDelayed(this, online ? (held ? 100 : 16) : 200);
        }
      };

  void save() {
    final Bitmap b = shown;
    if (b == null || saving) return;
    if (Build.VERSION.SDK_INT < 29) {
      Pair.note(this, "系统相册保存需要 Android 10 以上");
      return;
    }
    saving = true;
    pool.execute(
        () -> {
          ContentResolver c = getContentResolver();
          android.net.Uri uri = null;
          try {
            ContentValues v = new ContentValues();
            v.put("_display_name", "Loupe-" + System.currentTimeMillis() + ".jpg");
            v.put("mime_type", "image/jpeg");
            v.put("relative_path", "Pictures/Loupe");
            v.put("is_pending", 1);
            uri = c.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new IOException();
            final android.net.Uri u = uri;
            Matrix m = new Matrix();
            m.setRotate(180);
            try (OutputStream o = c.openOutputStream(u)) {
              if (!Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true)
                  .compress(Bitmap.CompressFormat.JPEG, 95, o)) throw new IOException();
            }
            v.clear();
            v.put("is_pending", 0);
            if (c.update(u, v, null, null) != 1) throw new IOException();
            ui.post(
                () -> {
                  try {
                    ClipboardManager clipboard = getSystemService(ClipboardManager.class);
                    clipboard.setPrimaryClip(ClipData.newUri(c, "微镜照片", u));
                    Pair.note(this, "已保存并复制照片");
                  } catch (Exception ex) {
                    Pair.note(this, "已保存，设备不支持图片剪贴板");
                  }
                });
          } catch (Exception e) {
            if (uri != null)
              try {
                c.delete(uri, null, null);
              } catch (Exception ignored) {
              }
            ui.post(() -> Pair.note(this, "相册不可用"));
          } finally {
            ui.post(() -> saving = false);
          }
        });
  }
}
