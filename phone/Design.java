package dev.cat.loupe;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;

final class Design {
  static final int BG = 0xff10151b,
      PANEL = 0xff1c242e,
      LINE = 0xff303c49,
      INK = 0xffecf2f6,
      MUTED = 0xffa2b1c1,
      MINT = 0xff72e5c2,
      DARK = 0xff082920;

  static int dp(Context c, int n) {
    return Math.round(n * c.getResources().getDisplayMetrics().density);
  }

  static GradientDrawable shape(Context c, int color, int border, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(c, radius));
    d.setStroke(dp(c, 1), border);
    return d;
  }

  static TextView text(Context c, String value, int size, int color) {
    TextView t = new TextView(c);
    t.setText(value);
    t.setTextSize(size);
    t.setTextColor(color);
    t.setGravity(Gravity.CENTER);
    t.setIncludeFontPadding(false);
    return t;
  }

  static void style(Button b, boolean primary) {
    Context c = b.getContext();
    b.setAllCaps(false);
    b.setFocusable(true);
    b.setStateListAnimator(null);
    b.setBackgroundTintList(null);
    StateListDrawable states = new StateListDrawable();
    states.addState(new int[] {android.R.attr.state_pressed}, shape(c, 0xff44bd9a, MINT, 12));
    states.addState(new int[] {android.R.attr.state_focused}, shape(c, 0xff364e58, MINT, 12));
    states.addState(
        new int[] {android.R.attr.state_selected}, shape(c, 0xff173f38, 0xff346f62, 12));
    states.addState(new int[] {}, shape(c, primary ? MINT : PANEL, primary ? MINT : LINE, 12));
    b.setBackground(states);
    b.setTextColor(
        new ColorStateList(
            new int[][] {
              {android.R.attr.state_pressed},
              {android.R.attr.state_focused},
              {android.R.attr.state_selected},
              {}
            },
            new int[] {DARK, INK, MINT, primary ? DARK : INK}));
    b.setMinWidth(0);
    b.setMinimumWidth(0);
    b.setMinHeight(0);
    b.setMinimumHeight(dp(c, 44));
    b.setPadding(dp(c, 4), 0, dp(c, 4), 0);
    b.setTextSize(14);
  }

  static void bar(LinearLayout row) {
    Context c = row.getContext();
    int gap = dp(c, 3);
    row.setPadding(dp(c, 9), dp(c, 10), dp(c, 9), dp(c, 10));
    for (int i = 0; i < row.getChildCount(); i++) {
      Button b = (Button) row.getChildAt(i);
      style(b, "拍照".contentEquals(b.getText()));
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(c, 46), 1);
      lp.setMargins(gap, 0, gap, 0);
      b.setLayoutParams(lp);
      b.setSingleLine();
      b.setAutoSizeTextTypeUniformWithConfiguration(
          10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
    }
  }

  static void insets(View root) {
    root.setOnApplyWindowInsetsListener(
        (v, w) -> {
          if (android.os.Build.VERSION.SDK_INT >= 35) {
            android.graphics.Insets pad =
                w.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(pad.left, pad.top, pad.right, pad.bottom);
          }
          return w;
        });
  }

  static LinearLayout column(Context c) {
    LinearLayout col = new LinearLayout(c);
    col.setOrientation(LinearLayout.VERTICAL);
    col.setGravity(Gravity.CENTER);
    col.setBackgroundColor(BG);
    return col;
  }

  static void add(LinearLayout col, View v, int width, int height, int top) {
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(width, height);
    lp.topMargin = dp(col.getContext(), top);
    col.addView(v, lp);
  }

  static Button role(
      LinearLayout col,
      String title,
      String hint,
      int w,
      boolean camera,
      View.OnClickListener action) {
    Context c = col.getContext();
    Button b = Pair.btn(c, title, action);
    style(b, camera);
    b.setTextSize(18);
    b.setTypeface(Typeface.DEFAULT_BOLD);
    b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
    b.setPadding(dp(c, 20), 0, dp(c, 18), 0);
    b.setCompoundDrawablesWithIntrinsicBounds(0, 0, android.R.drawable.ic_media_play, 0);
    add(col, b, w, dp(c, 62), 20);
    add(col, text(c, hint, 13, MUTED), w, -2, 9);
    return b;
  }
}
