package dev.cat.loupe;

import java.nio.ByteBuffer;

// Time in monotonic milliseconds. Sampling continues before the output gate so
// movement restores the fast path even while the network is quiet.
final class PowerPolicy {
  private final byte[] last = new byte[48 * 27];
  private long activeUntil, previous, sample;
  private volatile long ignoreMotionUntil;
  private int heat;

  void suppressMotion(long until) {
    if (until > ignoreMotionUntil) ignoreMotionUntil = until;
  }

  int temperature(int tenths, int system) {
    int hot = system >= 3 || tenths >= 430 ? 2 : system >= 2 || tenths >= 400 ? 1 : 0;
    if (hot < heat && tenths >= (heat == 2 ? 410 : 380)) hot = heat;
    return heat = hot;
  }

  void interact(long now) {
    activeUntil = now + 3200;
  }

  void motion(ByteBuffer luma, int w, int h, int stride, int step, long now) {
    if (now - sample < 70) return;
    sample = now;
    int changed = 0, i = 0;
    for (int y = 0; y < 27; y++)
      for (int x = 0; x < 48; x++) {
        byte value = luma.get(((y * 2 + 1) * h / 54) * stride + ((x * 2 + 1) * w / 96) * step);
        if (Math.abs((value & 255) - (last[i] & 255)) >= 14) changed++;
        last[i++] = value;
      }
    if (changed >= 14 && now >= ignoreMotionUntil) interact(now);
  }

  int rate(long now, boolean enabled, int thermal) {
    int cap = thermal >= 2 ? 10 : thermal == 1 ? 20 : 30;
    return enabled && now >= activeUntil ? Math.min(8, cap) : cap;
  }

  boolean due(long now, int fps, boolean urgent) {
    if (!urgent && (now - previous + 2) * fps < 1000) return false;
    previous = now;
    return true;
  }
}
