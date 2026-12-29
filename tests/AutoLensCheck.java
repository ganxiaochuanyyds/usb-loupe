package dev.cat.loupe;

public final class AutoLensCheck {
  static void check(boolean ok) {
    if (!ok) throw new AssertionError();
  }

  public static void main(String[] args) {
    check(AutoLens.zoom(9, 5.24288f, 6.55f, 9.805824f, 10) == 2.6f);
    check(AutoLens.zoom(6, 4, 4, 8, 8) == 3);
    check(AutoLens.zoom(10, 4, 4, 8, 4) == 0);
    check(AutoLens.zoom(0, 4, 4, 8, 4) == 0);
    check(AutoLens.zoom(3, 6, 4, 8, 4) == 0);
    check(!AutoLens.suitable(10, 0, true, true));
    check(!AutoLens.suitable(10, 2, true, true));
    check(!AutoLens.suitable(10, 10, false, true));
    check(!AutoLens.suitable(10, 10, true, false));
    check(AutoLens.suitable(10, 10, true, true));
    AutoLens a = new AutoLens(10, 10);
    for (int t = 0; t < 3000; t += 40)
      check(a.update(t, false, false, true, false, t % 80 == 0 ? 5 : 4) == 0);
    check(a.update(3000, false, false, true, false, 5) == 0);
    check(a.update(3750, false, false, true, false, 5) == 1);
    check(a.update(5100, true, true, true, false, 4) == 0);
    check(a.update(7000, true, true, true, false, 4) == 0);
    check(a.update(7100, true, true, true, false, 2) == 0);
    check(a.update(8100, true, true, true, false, 2) == -1);
    check(!a.blocked);
    for (int i = 0; i < 3; i++) {
      a.reset(0);
      check(a.update(1200, true, i != 0, i != 1, i == 1, i == 2 ? Float.NaN : 5) == 0);
      check(a.update(3100, true, i != 0, i != 1, i == 1, i == 2 ? Float.NaN : 5) == -1);
      check(a.blocked);
      for (int t = 4300; t < 9000; t += 50) check(a.update(t, false, false, true, false, 5) == 0);
      a.update(9100, false, false, true, false, 2);
      a.update(10100, false, false, true, false, 2);
      check(!a.blocked);
    }
    System.out.println("Auto lens checks passed");
  }
}
