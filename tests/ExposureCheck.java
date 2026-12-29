package dev.cat.loupe;

import java.nio.ByteBuffer;

public final class ExposureCheck {
  public static void main(String[] args) {
    Exposure e = new Exposure(-24, 24, 1f / 6, true, true);
    assert e.low == -18 && e.high == 18;
    e.set(31 | 256, 0);
    assert e.actual == -4;
    assert !e.adjust(100, 200);
    for (int i = 1; i < 16; i++) e.adjust(200, 600 * i);
    assert e.actual == -12;
    e.set(31 | 64 | 128 | 256, 10000);
    assert !e.adjust(0, 12000) && e.actual == -12 && (e.state() & 511) == 479;
    e.set(31 | 256, 13000);
    for (int i = 1; i <= 3; i++) e.adjust(0, 13000 + 600 * i);
    assert e.actual == -10;
    e.set(25, 15000);
    assert e.actual == -6 && !e.adaptive();
    Exposure unsupported = new Exposure(0, 0, 0, false, false);
    unsupported.set(511, 1);
    assert (unsupported.state() & 511) == 31;
    byte[] pixels = {16, (byte) 235, 90, (byte) 255};
    assert Exposure.highlights(ByteBuffer.wrap(pixels), 1, 2, 2, 1) == 0;
    Exposure.lift(pixels, 3, 2);
    assert pixels[0] == 16 && (pixels[1] & 255) == 235 && (pixels[2] & 255) > 90 && pixels[3] == -1;
    byte[] jpeg = new byte[16];
    jpeg[14] = -1;
    jpeg[15] = -39;
    Exposure.tag(jpeg, e.state(), e.step);
    ByteBuffer b = ByteBuffer.wrap(jpeg);
    assert b.getInt() == 0xffd8ffef
        && b.getInt() == 0x000a4c45
        && b.getInt() == e.state()
        && b.getShort() == 167
        && b.getShort() == -39;
  }
}
