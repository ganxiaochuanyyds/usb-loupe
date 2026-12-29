package dev.cat.loupe;

import java.nio.ByteBuffer;

// Camera2 compensation indices. The low 9 bits are also the absolute control
// command, so a newer slider event can safely replace an older one.
final class Exposure {
  static final int AE = 64, WB = 128, AUTO = 256, CAN_AE = 512, CAN_WB = 1024;
  final int low, high, caps;
  final float step;
  int base, actual, modes, quiet;
  long next;

  Exposure(int min, int max, float unit, boolean ae, boolean wb) {
    step = unit > 0 && Float.isFinite(unit) ? unit : 0;
    int limit = step == 0 ? 0 : Math.min(31, (int) Math.floor(3.001 / step));
    low = Math.max(-limit, min);
    high = Math.min(limit, max);
    caps = (ae ? CAN_AE : 0) | (wb ? CAN_WB : 0);
  }

  int state() {
    return (base + 31) | modes | caps | (-low << 11) | (high << 16) | ((actual + 31) << 21);
  }

  void set(int value, long now) {
    int prior = modes;
    modes = value & ((caps >> 3) | (low < 0 ? AUTO : 0));
    int target = Math.max(low, Math.min(high, (value & 63) - 31));
    if ((modes & AUTO) == 0) actual = target;
    else if ((prior & AUTO) == 0 || target != base)
      actual = Math.max(low, target - Math.max(1, Math.round(0.67f / step)));
    base = target;
    quiet = 0;
    next = now + 600;
  }

  boolean adaptive() {
    return (modes & (AUTO | AE)) == AUTO;
  }

  // Sparse samples across the complete field, including off-centre metal.
  static int highlights(ByteBuffer y, int width, int height, int stride, int pixel) {
    int bright = 0, total = 0;
    for (int row = 0; row < height; row += Math.max(1, height / 90))
      for (int col = 0; col < width; col += Math.max(1, width / 160)) {
        if ((y.get(row * stride + col * pixel) & 255) >= 232) bright++;
        total++;
      }
    return bright * 10000 / total;
  }

  boolean adjust(int bright, long now) {
    if (!adaptive() || now < next) return false;
    next = now + 400;
    int old = actual;
    int floor = Math.max(low, base - Math.max(1, Math.round(2f / step)));
    int delta = Math.max(1, Math.round(.25f / step));
    if (bright >= 30) actual = Math.max(floor, actual - delta);
    else if (bright < 4 && ++quiet >= 3) actual = Math.min(base, actual + delta);
    else if (bright < 4) return false;
    quiet = 0;
    return old != actual;
  }

  // Lift midtones in the outgoing NV21 image, leaving whites and blacks fixed.
  private static final byte[][] curves = new byte[9][256];

  static {
    for (int n = 0; n < curves.length; n++)
      for (int i = 0; i < 256; i++) {
        double x = Math.min(1, Math.max(0, (i - 16) / 219.0));
        curves[n][i] = (byte) Math.round(i + 100 * n * x * (1 - x) * (1 - x) / 4);
      }
  }

  static byte[] curve(float stops) {
    return curves[Math.min(8, Math.max(0, Math.round(stops * 4)))];
  }

  static void lift(byte[] nv, int length, float stops) {
    int index = Math.min(8, Math.round(stops * 4));
    if (index <= 0) return;
    byte[] curve = curves[index];
    for (int i = 0; i < length; i++) nv[i] = curve[nv[i] & 255];
  }

  // Reserve 12 bytes before encoding. Insert APP15 after SOI without
  // copying the JPEG. Legacy viewers skip this optional metadata.
  static void tag(byte[] jpeg, int state, float step) {
    ByteBuffer.wrap(jpeg)
        .putShort((short) 0xffd8)
        .putShort((short) 0xffef)
        .putShort((short) 10)
        .putShort((short) 0x4c45)
        .putInt(state)
        .putShort((short) Math.round(step * 1000));
  }
}
