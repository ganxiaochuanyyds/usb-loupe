package dev.cat.loupe;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.*;
import android.os.*;
import com.google.zxing.*;
import com.k2fsa.sherpa.onnx.*;
import java.io.*;

public class Check extends Instrumentation {
  public void onCreate(Bundle b) {
    super.onCreate(b);
    start();
  }

  public void onStart() {
    Bundle report = new Bundle();
    try {
      Screen screen =
          (Screen)
              startActivitySync(
                  new Intent(getTargetContext(), Screen.class)
                      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      Thread.sleep(1100);
      String ticket = Pair.call(3);
      if (ticket.isEmpty()) throw new IOException("display");
      Bitmap qr = Pair.qr(ticket);
      if (!ticket.equals(decode(qr))) throw new IOException("local QR");
      report.putString("display", "QR OK");
      runOnMainSync(screen::finish);
      waitForIdleSync();
      Thread.sleep(500);
      Lens lens =
          (Lens)
              startActivitySync(
                  new Intent(getTargetContext(), Lens.class)
                      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      Thread.sleep(1400);
      KeywordSpotter k = lens.voice.create();
      int positive = test(k, "phrase.pcm"), negative = test(k, "no.pcm");
      k.release();
      report.putString("keyword", positive + "/" + negative);
      try (LocalServerSocket server = new LocalServerSocket("dev.cat.loupe.test")) {
        try (LocalSocket conn = server.accept()) {
          if (conn.getPeerCredentials().getUid() != 2000) throw new IOException("transport");
          DataInputStream in = new DataInputStream(conn.getInputStream());
          int size = in.readInt();
          if (size > 6000000) throw new IOException("size");
          byte[] bytes = new byte[size];
          in.readFully(bytes);
          String text = decode(BitmapFactory.decodeByteArray(bytes, 0, size));
          if (text == null) throw new IOException("decode");
          report.putString("macQR", "decoded");
          runOnMainSync(() -> lens.confirm(text));
          for (int i = 0; i < 450 && !lens.direct; i++) Thread.sleep(100);
          if (!lens.direct) throw new IOException("unpaired");
          report.putString("pair", "live");
          Thread.sleep(5000);
        }
      }
    } catch (Throwable e) {
      report.putString(
          "failed", e.getClass().getSimpleName() + " line " + e.getStackTrace()[0].getLineNumber());
    }
    finish(0, report);
  }

  String decode(Bitmap b) {
    int w = b.getWidth(), h = b.getHeight();
    int[] pixels = new int[w * h];
    b.getPixels(pixels, 0, w, 0, 0, w, h);
    return Pair.decode(new RGBLuminanceSource(w, h, pixels));
  }

  int test(KeywordSpotter k, String file) throws Exception {
    int n = 0;
    OnlineStream s = k.createStream("");
    try (InputStream in = getContext().getAssets().open(file)) {
      byte[] raw = new byte[2560];
      float[] data = new float[1280];
      int len;
      while ((len = in.read(raw)) > 0) {
        for (int i = 0; i < 1280; i++)
          data[i] = 2 * i + 1 < len ? ((raw[i * 2] & 255) + (raw[i * 2 + 1] << 8)) / 32768f : 0;
        if (Voice.detect(k, s, data)) n++;
      }
    }
    s.release();
    return n;
  }
}
