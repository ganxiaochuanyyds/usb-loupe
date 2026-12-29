package dev.cat.loupe;

import android.app.*;
import android.graphics.*;
import android.media.*;
import android.os.*;
import java.nio.ByteBuffer;
import java.util.Arrays;

// Standalone instrumentation, synthetic YUV only. Does not start the camera.
public class PowerCheck extends Instrumentation {
  public void onCreate(Bundle args) {
    super.onCreate(args);
    start();
  }

  public void onStart() {
    Bundle report = new Bundle();
    try {
      System.loadLibrary("loupe");
      int w = 1920, h = 1080;
      AvcEncoder encoder = new AvcEncoder(w, h);
      AvcDecoder decoder = new AvcDecoder();
      try (ImageReader reader = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 3);
          ImageWriter writer = ImageWriter.newInstance(reader.getSurface(), 2)) {
        for (int i = 0; i < 8; i++) {
          Image next = writer.dequeueInputImage();
          next.setTimestamp(System.nanoTime());
          int k = 0;
          for (Image.Plane plane : next.getPlanes()) {
            ByteBuffer b = plane.getBuffer();
            byte[] pixels = new byte[b.remaining()];
            Arrays.fill(pixels, (byte) (k++ == 0 ? 50 + i * 20 : 128));
            b.put(pixels);
          }
          writer.queueInputImage(next);
          try (Image image = reader.acquireNextImage()) {
            byte[] encoded = encoder.encode(image, 31 | (31 << 21), 1f / 6);
            if (encoded == null) throw new IllegalStateException("encoder");
            if (i == 5)
              try (java.io.FileOutputStream stream =
                  getContext().openFileOutput("synthetic.h264", 0)) {
                stream.write(encoded, 18, encoded.length - 18);
                report.putString("encoder", encoder.codec.getName());
              }
            byte[] packet = new byte[encoded.length + 4];
            System.arraycopy(encoded, 0, packet, 4, encoded.length);
            Bitmap bitmap = decoder.decode(packet, null);
            if (bitmap == null || bitmap.getWidth() != w || bitmap.getHeight() != h)
              throw new IllegalStateException("decoder");
            int gray = Color.red(bitmap.getPixel(200, 200));
            if (Math.abs(gray - (50 + 20 * i)) > 22)
              throw new IllegalStateException("unexpected pixel " + gray);
            report.putInt("decoded", i + 1);
          }
        }
      } finally {
        encoder.close();
        decoder.close();
      }
    } catch (Throwable e) {
      report.putString("failure", android.util.Log.getStackTraceString(e));
    }
    finish(0, report);
  }
}
