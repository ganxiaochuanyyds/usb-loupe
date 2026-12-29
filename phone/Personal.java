package dev.cat.loupe;

import android.app.Dialog;
import android.content.*;
import android.util.AtomicFile;
import android.view.*;
import android.widget.*;
import java.io.*;

/** Two recordings are committed together, so cancelling never replaces a working phrase. */
final class Personal {
  final Lens owner;
  final SharedPreferences prefs;
  final AtomicFile file;
  volatile float[][] templates;
  volatile int threshold;
  volatile int session;
  volatile boolean open, recording;
  float[] first;
  TextView detail, score, thresholdText;
  Button record, erase;

  Personal(Lens a) {
    owner = a;
    prefs = a.getSharedPreferences("phrase", 0);
    threshold = prefs.getInt("threshold", 80);
    file = new AtomicFile(new File(a.getNoBackupFilesDir(), "phrase.bin"));
    try (DataInputStream in = new DataInputStream(file.openRead())) {
      if (in.readInt() != 1) return;
      float[][] read = new float[2][];
      for (int i = 0; i < 2; i++) {
        int len = in.readInt();
        if (len < Signature.DIM || len > 200 * Signature.DIM || len % Signature.DIM != 0) return;
        read[i] = new float[len];
        for (int j = 0; j < len; j++) {
          read[i][j] = in.readFloat();
          if (!Float.isFinite(read[i][j])) return;
        }
      }
      templates = read;
    } catch (IOException ignored) {
    }
  }

  boolean commit(float[] second) {
    FileOutputStream stream = null;
    try {
      stream = file.startWrite();
      DataOutputStream out = new DataOutputStream(stream);
      float[][] data = {first, second};
      out.writeInt(1);
      for (float[] a : data) {
        out.writeInt(a.length);
        for (float v : a) out.writeFloat(v);
      }
      out.flush();
      file.finishWrite(stream);
      templates = data;
      return true;
    } catch (IOException e) {
      if (stream != null) file.failWrite(stream);
      return false;
    }
  }

  boolean requested;

  void microphoneReady() {
    if (requested && owner.resumed && owner.voice.ready && !owner.isFinishing()) show();
  }

  void show() {
    if (open) return;
    if (!owner.voice.ready) {
      requested = true;
      owner.voice(true);
      microphoneReady();
      return;
    }
    requested = false;
    open = true;
    session++;
    first = null;
    recording = false;
    Dialog dialog = new Dialog(owner);
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
    LinearLayout root = Design.column(owner);
    int p = Design.dp(owner, 20);
    root.setPadding(p, p, p, p);
    root.setBackground(Design.shape(owner, Design.BG, Design.LINE, 20));
    root.addView(Design.text(owner, "个人拍照口令", 21, Design.INK));
    detail = Design.text(owner, "", 14, Design.MUTED);
    detail.setMinLines(2);
    Design.add(root, detail, -1, -2, 14);
    score = Design.text(owner, "", 24, Design.MINT);
    Design.add(root, score, -1, -2, 6);
    record = Pair.btn(owner, "", v -> begin());
    Design.style(record, true);
    Design.add(root, record, -1, -2, 12);
    thresholdText = Design.text(owner, "", 14, Design.INK);
    Design.add(root, thresholdText, -1, -2, 18);
    SeekBar seek = new SeekBar(owner);
    seek.setMax(45);
    seek.setProgress(threshold - 50);
    seek.setProgressTintList(android.content.res.ColorStateList.valueOf(Design.MINT));
    seek.setThumbTintList(android.content.res.ColorStateList.valueOf(Design.MINT));
    seek.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onProgressChanged(SeekBar s, int v, boolean user) {
            threshold = v + 50;
            thresholdLabel();
          }

          public void onStartTrackingTouch(SeekBar s) {}

          public void onStopTrackingTouch(SeekBar s) {
            prefs.edit().putInt("threshold", threshold).apply();
          }
        });
    Design.add(root, seek, -1, Design.dp(owner, 40), 0);
    Design.add(root, Design.text(owner, "误触时调高，漏拍时调低。只在手机保存声音特征。", 12, Design.MUTED), -1, -2, 4);
    LinearLayout buttons = new LinearLayout(owner);
    erase =
        Pair.btn(
            owner,
            "删除口令",
            v ->
                new android.app.AlertDialog.Builder(owner)
                    .setMessage("删除个人口令并恢复「我要拍照」？")
                    .setPositiveButton(
                        "删除",
                        (d, i) -> {
                          file.delete();
                          templates = null;
                          first = null;
                          recording = false;
                          session++;
                          reset();
                        })
                    .setNegativeButton("取消", null)
                    .show());
    buttons.addView(erase);
    buttons.addView(Pair.btn(owner, "完成", v -> dialog.dismiss()));
    Design.bar(buttons);
    Design.add(root, buttons, -1, -2, 12);
    reset();
    dialog.setContentView(root);
    dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
    dialog.setOnDismissListener(
        d -> {
          cancel();
          detail = score = thresholdText = null;
          record = erase = null;
        });
    dialog.show();
    dialog
        .getWindow()
        .setLayout(
            Math.min(
                Design.dp(owner, 405),
                owner.getResources().getDisplayMetrics().widthPixels - Design.dp(owner, 24)),
            -2);
  }

  void thresholdLabel() {
    thresholdText.setText("触发阈值    " + threshold + " / 100");
  }

  void cancel() {
    session++;
    recording = false;
    open = false;
    first = null;
  }

  void reset() {
    detail.setText(
        templates == null ? "用自然语速说同一句话两遍。\n建议 4–8 个字，每次不超过 2.5 秒。" : "试说个人口令，查看相似度。\n此窗口打开时不会拍照。");
    score.setText(templates == null ? "尚未录入" : "等待试说");
    record.setText(templates == null ? "录制第 1 遍" : "重新录制");
    record.setEnabled(true);
    erase.setEnabled(templates != null);
    erase.setAlpha(templates == null ? .4f : 1f);
    thresholdLabel();
  }

  void begin() {
    if (!owner.voice.ready) {
      Pair.note(owner, "请先开启手机语音");
      return;
    }
    int token = ++session;
    recording = true;
    detail.setText("请说出口令，说完后停顿片刻。\n录制期间不会触发拍照。");
    score.setText(first == null ? "正在听 · 1 / 2" : "正在听 · 2 / 2");
    record.setEnabled(false);
    record.setText("正在录制…");
    owner.ui.postDelayed(
        () -> {
          if (open && recording && session == token) {
            session++;
            recording = false;
            score.setText("未听清，请重试");
            record.setText("重新录这一遍");
            record.setEnabled(true);
          }
        },
        6500);
  }

  void enrollment(float[] feat, int token) {
    if (!open || !recording || session != token) return;
    recording = false;
    record.setEnabled(true);
    session++;
    if (first == null) {
      first = feat;
      score.setText("已录入 1 / 2");
      detail.setText("再说一次相同口令。\n尽量保持日常语速和音量。");
      record.setText("录制第 2 遍");
      return;
    }
    int value = Signature.score(first, feat);
    if (value < 50) {
      score.setText("相似度 " + value + " · 请重试");
      record.setText("重新录第 2 遍");
      return;
    }
    if (!commit(feat)) {
      score.setText("保存失败");
      record.setText("重新录第 2 遍");
      return;
    }
    first = null;
    reset();
    score.setText("已保存 · 相似度 " + value);
  }

  boolean evaluate(float[] feat, int token) {
    if (session != token) return false;
    if (recording) {
      owner.ui.post(() -> enrollment(feat, token));
      return false;
    }
    float[][] t = templates;
    if (t == null) return false;
    int a = Signature.score(t[0], feat), b = Signature.score(t[1], feat);
    int value = (2 * Math.max(a, b) + Math.min(a, b)) / 3;
    if (open) {
      owner.ui.post(
          () -> {
            if (open && token == session && score != null)
              score.setText(value + " / 100  ·  " + (value >= threshold ? "匹配" : "未匹配"));
          });
      return false;
    }
    return value >= threshold && token == session;
  }
}
