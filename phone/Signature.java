package dev.cat.loupe;

import java.util.Arrays;

/**
 * Bounded, local phrase matcher. 25 ms windows, 15 ms hop, 24 log mel bands. Compare the temporal
 * pattern, not a transcript or a speaker identity.
 */
final class Signature {
  static final int RATE = 16000, MAX = RATE * 3, STEP = 320, BANDS = 24, DIM = 13;
  static final int N = 512, WINDOW = 400, HOP = 240;
  static final double[] window = new double[WINDOW],
      cos = new double[N / 2],
      sin = new double[N / 2];
  static final double[][] basis = new double[DIM][BANDS];
  static final int[] edges = new int[BANDS + 2];

  static {
    for (int j = 0; j < WINDOW; j++)
      window[j] = .54 - .46 * Math.cos(2 * Math.PI * j / (WINDOW - 1));
    for (int j = 0; j < N / 2; j++) {
      cos[j] = Math.cos(-2 * Math.PI * j / N);
      sin[j] = Math.sin(-2 * Math.PI * j / N);
    }
    for (int j = 0; j < edges.length; j++)
      edges[j] =
          (int) Math.round((780 * Math.pow(7900.0 / 780, j / (BANDS + 1.0)) - 700) * N / RATE);
    for (int i = 0; i < DIM; i++)
      for (int j = 0; j < BANDS; j++) basis[i][j] = Math.cos(Math.PI * (i + 1) * (j + .5) / BANDS);
  }

  private static void fft(double[] re, double[] im) {
    for (int i = 1, j = 0; i < N; i++) {
      int bit = N >> 1;
      for (; (j & bit) != 0; bit >>= 1) j ^= bit;
      j ^= bit;
      if (i < j) {
        double v = re[i];
        re[i] = re[j];
        re[j] = v;
      }
    }
    for (int size = 2; size <= N; size *= 2)
      for (int i = 0; i < N; i += size)
        for (int j = 0; j < size / 2; j++) {
          int k = j * N / size, a = i + j, b = a + size / 2;
          double x = re[b] * cos[k] - im[b] * sin[k], y = re[b] * sin[k] + im[b] * cos[k];
          re[b] = re[a] - x;
          im[b] = im[a] - y;
          re[a] += x;
          im[a] += y;
        }
  }

  static float[] features(short[] pcm, int length) {
    if (length < 4800 || length > MAX || length > pcm.length) return null;
    double peak = 0;
    for (int j = 0; j + STEP <= length; j += STEP) peak = Math.max(peak, rms(pcm, j));
    if (peak < 125) return null;
    double gate = Math.max(80, peak * .065);
    int begin = 0, end = length;
    while (begin + STEP <= end && rms(pcm, begin) < gate) begin += STEP;
    while (end - STEP >= begin && rms(pcm, end - STEP) < gate) end -= STEP;
    if (end - begin < 4320) return null;
    begin = Math.max(0, begin - STEP);
    end = Math.min(length, end + STEP);
    int frames = 1 + (end - begin - WINDOW) / HOP;
    float[] out = new float[frames * DIM];
    double[] re = new double[N],
        im = new double[N],
        bands = new double[BANDS],
        mean = new double[DIM];
    for (int t = 0; t < frames; t++) {
      Arrays.fill(re, 0);
      Arrays.fill(im, 0);
      for (int j = 0; j < WINDOW; j++) {
        int index = begin + t * HOP + j;
        re[j] = (pcm[index] - .97 * pcm[Math.max(index - 1, 0)]) * window[j];
      }
      fft(re, im);
      for (int i = 0; i <= N / 2; i++) re[i] = re[i] * re[i] + im[i] * im[i];
      for (int j = 0; j < BANDS; j++) {
        int l = edges[j], m = edges[j + 1], r = edges[j + 2];
        double energy = 0;
        for (int i = l; i < m; i++) energy += re[i] * (i - l) / (m - l);
        for (int i = m; i < r; i++) energy += re[i] * (r - i) / (r - m);
        bands[j] = Math.log(1 + energy);
      }
      for (int i = 0; i < DIM; i++) {
        double v = 0;
        for (int j = 0; j < BANDS; j++) v += bands[j] * basis[i][j];
        out[t * DIM + i] = (float) v;
        mean[i] += v / frames;
      }
    }
    for (int t = 0; t < out.length; t += DIM) {
      double norm = 1e-6;
      for (int j = 0; j < DIM; j++) {
        out[t + j] -= mean[j] * .87;
        norm += out[t + j] * out[t + j];
      }
      norm = Math.sqrt(norm);
      for (int j = 0; j < DIM; j++) out[t + j] /= norm;
    }
    return out;
  }

  static double rms(short[] pcm, int from) {
    double sum = 0;
    for (int i = from; i < from + STEP; i++) sum += (double) pcm[i] * pcm[i];
    return Math.sqrt(sum / STEP);
  }

  // Band-limited dynamic time warping with a cost for excessive stretching.
  static int score(float[] a, float[] b) {
    if (a == null || b == null) return 0;
    int n = a.length / DIM, m = b.length / DIM;
    if (n < 1 || m < 1 || n * 2 < m || m * 2 < n) return 0;
    double[] prev = new double[m + 1], cur = new double[m + 1];
    Arrays.fill(prev, 1e6);
    prev[0] = 0;
    int band = Math.max(6, m / 5);
    for (int i = 1; i <= n; i++) {
      Arrays.fill(cur, 1e6);
      for (int j = Math.max(1, i * m / n - band); j <= Math.min(m, i * m / n + band); j++) {
        double dot = 0;
        for (int k = 0; k < DIM; k++) dot += a[(i - 1) * DIM + k] * b[(j - 1) * DIM + k];
        double d = Math.max(0, 1 - dot);
        d *= d;
        cur[j] = Math.min(prev[j - 1] + 2 * d, Math.min(prev[j], cur[j - 1]) + d + .045);
      }
      double[] tmp = prev;
      prev = cur;
      cur = tmp;
    }
    return Math.max(0, (int) Math.round(100 * (1 - Math.sqrt(prev[m] / (n + m)))));
  }

  static final class Segment {
    private final short[] pcm = new short[MAX], pre = new short[STEP * 4];
    private int used, quiet, start, offset;
    private double noise = 55;
    private boolean blocked;

    void clear() {
      used = quiet = start = offset = 0;
      Arrays.fill(pcm, (short) 0);
      Arrays.fill(pre, (short) 0);
      blocked = false;
    }

    float[] feed(short[] data, int from) {
      double volume = rms(data, from);
      boolean loud = volume > Math.max(140, noise * 3.0);
      if (blocked) {
        if (!loud) {
          blocked = false;
          quiet = 0;
        }
        return null;
      }
      if (used == 0) {
        if (!loud) noise = .95 * noise + .05 * volume;
        System.arraycopy(data, from, pre, offset, STEP);
        offset = (offset + STEP) % pre.length;
        start = loud ? start + 1 : 0;
        if (start >= 2) {
          System.arraycopy(pre, offset, pcm, 0, pre.length - offset);
          System.arraycopy(pre, 0, pcm, pre.length - offset, offset);
          used = pre.length;
        }
        return null;
      }
      System.arraycopy(data, from, pcm, used, STEP);
      used += STEP;
      quiet = volume > Math.max(110, noise * 1.85) ? 0 : quiet + 1;
      if (used == MAX) {
        clear();
        blocked = true;
        return null;
      }
      if (quiet < 15) return null;
      float[] result = features(pcm, used - 12 * STEP);
      clear();
      return result;
    }
  }
}
