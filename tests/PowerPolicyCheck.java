package dev.cat.loupe;

import java.nio.ByteBuffer;
import java.util.Arrays;

public class PowerPolicyCheck {
  public static void main(String[] args) {
    PowerPolicy p = new PowerPolicy();
    byte[] frame = new byte[96 * 54];
    Arrays.fill(frame, (byte) 80);
    p.motion(ByteBuffer.wrap(frame), 96, 54, 96, 1, 1000);
    assert p.rate(2000, true, 0) == 30;
    p.motion(ByteBuffer.wrap(frame), 96, 54, 96, 1, 4500);
    assert p.rate(4500, true, 0) == 8;
    assert p.rate(4500, false, 0) == 30;
    assert p.due(4500, 8, false) && !p.due(4550, 8, false) && p.due(4560, 8, true);
    Arrays.fill(frame, 0, 192, (byte) 150);
    p.motion(ByteBuffer.wrap(frame), 96, 54, 96, 1, 4800);
    assert p.rate(4800, true, 0) == 30;
    assert p.rate(4800, true, p.temperature(400, 0)) == 20;
    assert p.temperature(398, 0) == 1;
    assert p.temperature(430, 0) == 2;
    assert p.temperature(420, 0) == 2;
    assert p.temperature(405, 0) == 1;
    assert p.temperature(372, 0) == 0;
    assert p.rate(4800, false, p.temperature(350, 3)) == 10;

    // Verify suppressMotion ignores jumps during the window while updating the baseline.
    p.suppressMotion(10500);
    Arrays.fill(frame, (byte) 200);
    p.motion(ByteBuffer.wrap(frame), 96, 54, 96, 1, 10000);
    assert p.rate(10000, true, 0) == 8;
    p.motion(ByteBuffer.wrap(frame), 96, 54, 96, 1, 10600);
    assert p.rate(10600, true, 0) == 8;
    Arrays.fill(frame, 0, 192, (byte) 40);
    p.motion(ByteBuffer.wrap(frame), 96, 54, 96, 1, 10700);
    assert p.rate(10700, true, 0) == 30;
  }
}
