package dev.cat.loupe;

/** Camera2 distances are diopters only on calibrated or approximately calibrated cameras. */
final class AutoLens {
  static float zoom(float focal, float width, float baseFocal, float baseWidth, float max) {
    if (!(focal > 0 && width > 0 && baseFocal > 0 && baseWidth > 0)) return 0;
    // Compare fields of view, not raw focal lengths across differently sized sensors.
    float relative = (focal / width) / (baseFocal / baseWidth);
    if (!Float.isFinite(relative) || relative < 1.35f || relative > max) return 0;
    return Math.min(max, (float) Math.ceil(relative * 10) / 10);
  }

  static boolean suitable(float mainNear, float teleNear, boolean calibrated, boolean continuous) {
    return calibrated
        && continuous
        && Float.isFinite(mainNear)
        && Float.isFinite(teleNear)
        && mainNear >= 4
        && teleNear >= 5
        && teleNear >= mainNear * .75f;
  }

  final float enter, exit, limit;
  long since = -1, changed;
  int pending;
  boolean blocked;

  AutoLens(float mainNear, float teleNear) {
    enter = Math.min(4.5f, Math.min(mainNear, teleNear) * .8f);
    exit = enter * .72f;
    limit = teleNear;
  }

  void reset(long now) {
    changed = now;
    since = -1;
    pending = 0;
  }

  // 1 requests tele, -1 restores the main camera. A failed attempt is only
  // rearmed by a stable distant subject or explicit manual selection.
  int update(
      long now, boolean tele, boolean confirmed, boolean focused, boolean failed, float distance) {
    boolean valid = distance >= 0 && Float.isFinite(distance) && focused;
    int next = 0;
    if (now - changed >= 1100) {
      if (tele && (!confirmed || failed || !valid)) next = 2;
      else if (valid && distance <= exit && (tele || blocked)) next = -1;
      else if (!tele && !blocked && valid && distance >= enter && distance <= limit * 1.03f)
        next = 1;
    }
    if (next != pending || next == 0) {
      pending = next;
      since = now;
      return 0;
    }
    if (now - since < (next == 2 ? 1800 : next == 1 ? 700 : 950)) return 0;
    reset(now);
    blocked = next == 2;
    return next == 1 ? 1 : tele ? -1 : 0;
  }
}
