package dev.cat.loupe;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.*;
import com.google.zxing.qrcode.*;
import java.util.*;

public class Pair extends Activity {
  static {
    System.loadLibrary("loupe");
  }

  static native String link(int op, String value);

  static native byte[] take();

  static String call(int op) {
    return link(op, "");
  }

  static native void route(long network, String host, int prefix);

  static void refresh(Activity a) {
    try {
      android.net.ConnectivityManager cm =
          a.getSystemService(android.net.ConnectivityManager.class);
      if (cm != null)
        for (android.net.Network net : cm.getAllNetworks()) {
          android.net.NetworkCapabilities c = cm.getNetworkCapabilities(net);
          if (c == null
              || !c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
              || !c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue;
          android.net.LinkProperties lp = cm.getLinkProperties(net);
          if (lp == null) continue;
          for (android.net.LinkAddress addr : lp.getLinkAddresses()) {
            if (addr.getAddress() instanceof java.net.Inet4Address
                && addr.getAddress().isSiteLocalAddress()) {
              route(
                  net.getNetworkHandle(),
                  addr.getAddress().getHostAddress(),
                  addr.getPrefixLength());
              return;
            }
          }
        }
    } catch (Exception ignored) {
    }
    route(0, "", 0);
  }

  static void init(Activity a, int role) {
    if (role == 1 || role == 9) refresh(a);
    link(role, a.getFilesDir().getAbsolutePath());
  }

  static void note(Context a, String text) {
    Toast.makeText(a, text, Toast.LENGTH_SHORT).show();
  }

  static Bitmap qr(String value) throws Exception {
    BitMatrix m = new QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, 640, 640);
    int[] data = new int[640 * 640];
    for (int y = 0; y < 640; y++)
      for (int x = 0; x < 640; x++) data[y * 640 + x] = m.get(x, y) ? Color.BLACK : Color.WHITE;
    return Bitmap.createBitmap(data, 640, 640, Bitmap.Config.ARGB_8888);
  }

  static String decode(LuminanceSource src) {
    try {
      Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
      hints.put(DecodeHintType.TRY_HARDER, true);
      String v =
          new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(src)), hints).getText();
      if (v.matches("loupe:1:[0-9.,]{7,68}:[0-9a-f]{64}")) return v;
    } catch (Exception ignored) {
    }
    return null;
  }

  static Button btn(Context a, String name, View.OnClickListener f) {
    Button b = new Button(a);
    b.setText(name);
    b.setAllCaps(false);
    b.setOnClickListener(f);
    b.setFocusable(true);
    Design.style(b, false);
    return b;
  }

  static TextView label(Context a, String value, int size) {
    TextView t = new TextView(a);
    t.setText(value);
    t.setTextColor(0xffa6f5d7);
    t.setGravity(Gravity.CENTER);
    t.setTextSize(size);
    t.setPadding(12, 12, 12, 12);
    return t;
  }

  public void onCreate(Bundle state) {
    super.onCreate(state);
    LinearLayout root = Design.column(this);
    int w =
        Math.min(getResources().getDisplayMetrics().widthPixels * 86 / 100, Design.dp(this, 390));
    boolean wide =
        getResources().getConfiguration().orientation
            == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    LinearLayout brand = wide ? Design.column(this) : root;
    LinearLayout choices = wide ? Design.column(this) : root;
    if (wide) {
      root.setOrientation(LinearLayout.HORIZONTAL);
      w = Math.min(w, getResources().getDisplayMetrics().widthPixels * 41 / 100);
      Design.add(root, brand, w, -2, 0);
      Design.add(root, choices, w, -2, 0);
    }
    ImageView logo = new ImageView(this);
    logo.setImageResource(getApplicationInfo().icon);
    Design.add(brand, logo, Design.dp(this, 84), Design.dp(this, 84), 14);
    TextView title = Design.text(this, "微镜", 29, Design.INK);
    title.setTypeface(Typeface.DEFAULT_BOLD);
    Design.add(brand, title, w, -2, 10);
    Design.add(brand, Design.text(this, "LOUPE    /    局域网微距影像", 13, Design.MINT), w, -2, 8);
    Button camera = Design.role(choices, "拍摄端", "使用这台设备的相机与语音口令", w, true, v -> open(Lens.class));
    Button screen =
        Design.role(choices, "显示端", "在手机、平板或电视上观看和拍照", w, false, v -> open(Screen.class));
    Design.add(
        choices, Design.text(this, "同一局域网内，用拍摄端扫描显示端二维码", 12, Design.MUTED), w, -2, wide ? 14 : 26);
    choices.setPadding(0, 0, 0, Design.dp(this, 10));
    ScrollView scroll = new ScrollView(this);
    scroll.setBackgroundColor(Design.BG);
    scroll.setFillViewport(true);
    Design.insets(scroll);
    scroll.addView(root);
    setContentView(scroll);
    boolean tv = getPackageManager().hasSystemFeature("android.software.leanback");
    (getPreferences(0).getBoolean("screen", tv) ? screen : camera).requestFocus();
  }

  void open(Class<?> c) {
    getPreferences(0).edit().putBoolean("screen", c == Screen.class).apply();
    startActivity(new Intent(this, c));
  }
}
