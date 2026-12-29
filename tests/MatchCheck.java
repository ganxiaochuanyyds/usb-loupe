package dev.cat.loupe;

import java.nio.*;
import java.nio.file.*;

public class MatchCheck {
  public static void main(String[] args) throws Exception {
    if (Signature.features(new short[16000], 16000) != null
        || Signature.features(new short[48001], 48001) != null)
      throw new AssertionError("invalid length or silence");
    Signature.Segment guard = new Signature.Segment();
    short[] constant = new short[320];
    java.util.Arrays.fill(constant, (short) 2000);
    for (int i = 0; i < 230; i++)
      if (guard.feed(i < 200 ? constant : new short[320], 0) != null)
        throw new AssertionError("continuous noise");
    float[] first = null;
    for (String path : args) {
      byte[] bytes = Files.readAllBytes(Paths.get(path));
      short[] pcm = new short[bytes.length / 2 + 8000];
      ByteBuffer.wrap(bytes)
          .order(ByteOrder.LITTLE_ENDIAN)
          .asShortBuffer()
          .get(pcm, 0, bytes.length / 2);
      Signature.Segment detector = new Signature.Segment();
      int seen = 0, best = 0;
      for (int i = 0; i + 320 <= pcm.length; i += 320) {
        float[] a = detector.feed(pcm, i);
        if (a == null) continue;
        if (first == null) first = a;
        int score = Signature.score(first, a);
        seen++;
        best = Math.max(best, score);
      }
      System.out.println(path + " segments=" + seen + " best=" + best);
      if (path.contains("positive") && best < 80 || path.contains("negative") && best >= 80)
        throw new AssertionError(path);
    }
  }
}
