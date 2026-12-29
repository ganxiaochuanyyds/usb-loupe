package dev.cat.loupe;

import android.app.*;
import android.widget.*;
import java.util.Locale;
import java.util.function.IntConsumer;

final class ExposurePanel {
  static void show(Activity a, int state, float step, IntConsumer apply) {
    if (state == 0) return;
    LinearLayout column = new LinearLayout(a);
    column.setOrientation(LinearLayout.VERTICAL);
    int pad = Design.dp(a, 20);
    column.setPadding(pad, pad, pad, 0);
    TextView label = new TextView(a);
    column.addView(label);
    SeekBar slider = new SeekBar(a);
    int min = -(state >> 11 & 31), max = state >> 16 & 31;
    slider.setMin(min);
    slider.setMax(max);
    slider.setProgress((state & 63) - 31);
    column.addView(slider);
    CheckBox ae = option(column, "曝光锁定", state, 64, 512);
    CheckBox wb = option(column, "白平衡锁定", state, 128, 1024);
    CheckBox auto = option(column, "自动防反光", state, 256, -1);
    Runnable refresh =
        () -> {
          slider.setEnabled(min < max && !ae.isChecked());
          auto.setEnabled(min < 0 && !ae.isChecked());
          label.setText(
              String.format(Locale.US, "曝光补偿  %+.2f EV", slider.getProgress() * step)
                  + (ae.isChecked() && auto.isChecked() ? "  ·  自动已暂停" : ""));
        };
    ae.setOnCheckedChangeListener((v, on) -> refresh.run());
    slider.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onProgressChanged(SeekBar s, int n, boolean user) {
            refresh.run();
          }

          public void onStartTrackingTouch(SeekBar s) {}

          public void onStopTrackingTouch(SeekBar s) {}
        });
    refresh.run();
    new AlertDialog.Builder(a)
        .setTitle("曝光与白平衡")
        .setView(column)
        .setNegativeButton("取消", null)
        .setNeutralButton("重置", (d, i) -> apply.accept(31))
        .setPositiveButton(
            "应用",
            (d, i) ->
                apply.accept(
                    (slider.getProgress() + 31)
                        | (ae.isChecked() ? 64 : 0)
                        | (wb.isChecked() ? 128 : 0)
                        | (auto.isChecked() ? 256 : 0)))
        .show();
  }

  static CheckBox option(LinearLayout column, String name, int state, int bit, int cap) {
    CheckBox box = new CheckBox(column.getContext());
    column.addView(box);
    box.setText(name);
    box.setChecked((state & bit) != 0);
    box.setEnabled((state & cap) != 0);
    return box;
  }
}
