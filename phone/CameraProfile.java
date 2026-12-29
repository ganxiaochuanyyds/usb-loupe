package dev.cat.loupe;

import static android.hardware.camera2.CameraCharacteristics.*;

import android.graphics.ImageFormat;
import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.util.*;
import android.view.SurfaceHolder;
import java.util.*;

final class CameraProfile {
  String id, tele = "";
  CameraCharacteristics info;
  Size size;
  float ratio = 1;
  boolean continuous, single, video;
  AutoLens policy;

  static float near(CameraCharacteristics c) {
    Float n = c.get(LENS_INFO_MINIMUM_FOCUS_DISTANCE);
    return n == null ? 0 : n;
  }

  static boolean calibrated(CameraCharacteristics c) {
    Integer v = c.get(LENS_INFO_FOCUS_DISTANCE_CALIBRATION);
    return v != null
        && (v == LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE
            || v == LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED);
  }

  static float focal(CameraCharacteristics c) {
    float[] f = c.get(LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
    return f == null || f.length == 0 ? 0 : f[0];
  }

  static float width(CameraCharacteristics c) {
    SizeF s = c.get(SENSOR_INFO_PHYSICAL_SIZE);
    return s == null ? 0 : s.getWidth();
  }

  static Size chooseSize(StreamConfigurationMap map, int maxPixels) {
    if (map == null) return null;
    Size[] frames = map.getOutputSizes(ImageFormat.YUV_420_888),
        views = map.getOutputSizes(SurfaceHolder.class);
    if (frames == null || views == null) return null;
    Size best = null;
    int score = 0;
    for (Size s : frames) {
      int w = s.getWidth(), h = s.getHeight();
      if (w * h > maxPixels
          || w > 1920
          || h > 1080
          || w < h
          || (w & 1) != 0
          || (h & 1) != 0
          || !Arrays.asList(views).contains(s)) continue;
      int value = w * h + (w * 9 == h * 16 && w >= 1280 ? 2100000 : 0);
      if (value > score) {
        best = s;
        score = value;
      }
    }
    return best;
  }

  static CameraProfile find(CameraManager mgr, int maxPixels) throws CameraAccessException {
    CameraProfile best = null;
    int rank = -1;
    for (String key : mgr.getCameraIdList()) {
      try {
        CameraCharacteristics c = mgr.getCameraCharacteristics(key);
        if (!Integer.valueOf(LENS_FACING_BACK).equals(c.get(LENS_FACING))) continue;
        CameraProfile p = new CameraProfile();
        p.id = key;
        p.info = c;
        p.size = chooseSize(c.get(SCALER_STREAM_CONFIGURATION_MAP), maxPixels);
        if (p.size == null) continue;
        int[] modes = c.get(CONTROL_AF_AVAILABLE_MODES);
        if (modes != null)
          for (int m : modes) {
            if (m == CONTROL_AF_MODE_CONTINUOUS_PICTURE) p.continuous = true;
            if (m == CONTROL_AF_MODE_CONTINUOUS_VIDEO) p.video = true;
            if (m == CONTROL_AF_MODE_AUTO) p.single = true;
          }
        int r =
            (p.continuous || p.video ? 4 : p.single ? 2 : 0)
                + (!c.getPhysicalCameraIds().isEmpty() ? 1 : 0);
        if (r > rank) {
          best = p;
          rank = r;
        }
      } catch (CameraAccessException | RuntimeException e) {
        Log.w("Loupe", "Rear camera unavailable");
      }
    }
    if (best == null) throw new IllegalStateException("No compatible rear stream");
    if (android.os.Build.VERSION.SDK_INT >= 30) best.detectTele(mgr);
    Log.i(
        "Loupe",
        "profile="
            + best.id
            + " stream="
            + best.size
            + " tele="
            + best.tele
            + " ratio="
            + best.ratio
            + " automatic="
            + (best.policy != null));
    return best;
  }

  void detectTele(CameraManager mgr) {
    Range<Float> range = info.get(CONTROL_ZOOM_RATIO_RANGE);
    if (range == null || !range.contains(1f)) return;
    float best = 0;
    for (String key : info.getPhysicalCameraIds())
      try {
        CameraCharacteristics c = mgr.getCameraCharacteristics(key);
        float r = AutoLens.zoom(focal(c), width(c), focal(info), width(info), range.getUpper());
        if (r == 0) continue;
        float a = near(info), b = near(c);
        boolean ok =
            AutoLens.suitable(a, b, calibrated(info) && calibrated(c), continuous || video);
        // Prefer a close-focusing tele over a distant periscope.
        float score = (ok ? 100 : 0) + Math.min(50, b) * Math.min(4, r) / 4 + 1;
        if (score > best) {
          best = score;
          tele = key;
          ratio = r;
          policy = ok ? new AutoLens(a, b) : null;
        }
      } catch (CameraAccessException | RuntimeException e) {
        Log.w("Loupe", "Physical lens metadata unavailable");
      }
  }
}
