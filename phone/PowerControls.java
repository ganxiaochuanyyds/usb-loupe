package dev.cat.loupe;

import android.app.AlertDialog;
import android.content.*;
import android.graphics.Color;
import android.os.*;
import android.view.*;
import android.widget.*;

final class PowerControls implements Runnable {
  final Lens a;
  final PowerPolicy temperature = new PowerPolicy();
  final View shade;
  final TextView cover;
  final Button button;
  volatile boolean adaptive, hardware;
  boolean hidePreview, sleepEnabled, sleeping, black;
  volatile int heat;
  volatile long touched;
  long absent, check;
  int degrees;
  final SharedPreferences preferences;

  PowerControls(Lens owner, LinearLayout bar, FrameLayout area) {
    a = owner;
    preferences = a.getPreferences(0);
    adaptive = preferences.getBoolean("adaptive", true);
    hardware = preferences.getBoolean("hardware", true);
    sleepEnabled = preferences.getBoolean("sleep", true);
    hidePreview = preferences.getBoolean("hidePreview", false);
    cover = Design.text(a, "预览已关闭 · 轻触恢复", 15, Design.MINT);
    cover.setBackgroundColor(Color.BLACK);
    cover.setGravity(Gravity.CENTER);
    cover.setVisibility(View.GONE);
    cover.setOnClickListener(
        v -> {
          if (a.session == null) return;
          hidePreview = false;
          save();
          refresh();
        });
    area.addView(cover, -1, -1);
    shade = new View(a);
    shade.setBackgroundColor(Color.BLACK);
    shade.setVisibility(View.GONE);
    shade.setOnClickListener(v -> black(false));
    a.addContentView(shade, new ViewGroup.LayoutParams(-1, -1));
    button = Pair.btn(a, "节能", v -> menu());
    bar.addView(button, bar.getChildCount() - 1);
  }

  void save() {
    preferences
        .edit()
        .putBoolean("adaptive", adaptive)
        .putBoolean("hardware", hardware)
        .putBoolean("sleep", sleepEnabled)
        .putBoolean("hidePreview", hidePreview)
        .apply();
  }

  void black(boolean on) {
    black = on;
    Window w = a.getWindow();
    WindowManager.LayoutParams p = w.getAttributes();
    p.screenBrightness = on ? 0.01f : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
    w.setAttributes(p);
    shade.setVisibility(on ? View.VISIBLE : View.GONE);
    if (on) shade.bringToFront();
    w.getDecorView()
        .setSystemUiVisibility(
            on
                ? View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                : 0);
    refresh();
  }

  boolean preview() {
    return a.scanning || (!black && !(hidePreview && a.connected));
  }

  void refresh() {
    boolean show = preview();
    cover.setText("预览已关闭 · 轻触恢复");
    cover.setVisibility(!show && !black ? View.VISIBLE : View.GONE);
    button.setSelected(adaptive || hidePreview || sleepEnabled);
    a.updateStream(show);
  }

  void menu() {
    String[] options = {"智能帧率 · 静止时约 8 帧", "H.264 硬件编码（兼容时）", "连接后关闭本机预览", "无人观看 30 秒后休眠"};
    boolean[] checked = {adaptive, hardware, hidePreview, sleepEnabled};
    new AlertDialog.Builder(a)
        .setTitle(
            "节能  ·  "
                + (degrees > 0 ? degrees / 10f + "℃" : "检测中")
                + "  ·  "
                + (a.avcActive ? "H.264" : "JPEG"))
        .setMultiChoiceItems(
            options,
            checked,
            (d, i, on) -> {
              checked[i] = on;
              adaptive = checked[0];
              hardware = checked[1];
              hidePreview = checked[2];
              sleepEnabled = checked[3];
              save();
              refresh();
            })
        .setPositiveButton("完成", null)
        .setNeutralButton(
            "黑屏拍摄",
            (d, i) -> {
              if (!a.scanning) {
                Pair.note(a, "轻触屏幕恢复");
                black(true);
              }
            })
        .show();
  }

  void start() {
    a.ui.removeCallbacks(this);
    absent = touched = SystemClock.elapsedRealtime();
    check = 0;
    a.ui.post(this);
  }

  void stop() {
    a.ui.removeCallbacks(this);
    sleeping = false;
    if (black) black(false);
  }

  void wake() {
    absent = touched = SystemClock.elapsedRealtime();
    if (!sleeping) return;
    sleeping = false;
    cover.setVisibility(View.GONE);
    a.status.setText("正在恢复拍摄");
    a.start();
    if (preferences.getBoolean("voice", false)) a.voice(true);
  }

  public void run() {
    if (!a.resumed) return;
    long now = SystemClock.elapsedRealtime();
    if (now >= check) {
      check = now + 5000;
      Intent i = a.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
      degrees = i == null ? 0 : i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
      int thermal =
          Build.VERSION.SDK_INT >= 29
              ? a.getSystemService(PowerManager.class).getCurrentThermalStatus()
              : 0;
      heat = temperature.temperature(degrees, thermal);
      Pair.refresh(a);
    }
    if (sleeping) {
      // Keep the connection listener alive even though Camera2 is closed.
      int command = Lens.poll();
      if (command >= 0) {
        a.wakeCommand = command;
        wake();
      }
    } else {
      if (!sleepEnabled
          || a.connected
          || a.scanning
          || a.confirming
          || a.session == null
          || now - touched < 1000) absent = now;
      if (now - absent >= 30000) {
        sleeping = true;
        a.voice.stop();
        a.release();
        a.mic.setSelected(false);
        a.mic.setText(preferences.getBoolean("voice", false) ? "语音暂停" : "手机语音");
        cover.setText("相机已休眠 · 轻触恢复");
        cover.setVisibility(View.VISIBLE);
        a.status.setText("相机已休眠 · 连接显示端或轻触唤醒");
      } else refresh();
    }
    a.ui.postDelayed(this, sleeping ? 400 : 600);
  }
}
