package dev.cat.loupe;

import android.graphics.*;
import android.media.*;
import android.util.Log;
import java.nio.ByteBuffer;

// Display-side bridge to the same Bitmap rendering path as legacy JPEG.
final class AvcDecoder {
  MediaCodec codec;
  int w, h;
  ByteBuffer pixels;

  static native boolean rgba(
      ByteBuffer y,
      ByteBuffer u,
      ByteBuffer v,
      ByteBuffer pixels,
      int ys,
      int cs,
      int step,
      int width,
      int height);

  final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

  void close() {
    if (codec != null)
      try {
        codec.release();
      } catch (Exception ignored) {
      }
    codec = null;
    pixels = null;
  }

  Bitmap decode(byte[] packet, Bitmap reuse) {
    try {
      ByteBuffer b = ByteBuffer.wrap(packet);
      int width = b.getShort(18), height = b.getShort(20);
      if (width < 2 || height < 2 || width > 1920 || height > 1080 || ((width | height) & 1) != 0)
        throw new IllegalArgumentException();
      if (codec == null || w != width || h != height) {
        close();
        w = width;
        h = height;
        pixels = ByteBuffer.allocateDirect(w * h * 4);
        MediaFormat f = MediaFormat.createVideoFormat("video/avc", w, h);
        f.setInteger(
            MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        if (android.os.Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        codec = MediaCodec.createDecoderByType("video/avc");
        codec.configure(f, null, null, 0);
        codec.start();
      }
      int input = codec.dequeueInputBuffer(30000);
      codec.getInputBuffer(input).put(packet, 22, packet.length - 22);
      codec.queueInputBuffer(input, 0, packet.length - 22, System.nanoTime() / 1000, 0);
      int out;
      do {
        out = codec.dequeueOutputBuffer(info, 160000);
      } while (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
          || out == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED);
      if (out < 0) throw new IllegalStateException("decode timeout");
      try {
        Image frame = codec.getOutputImage(out);
        Image.Plane[] p = frame.getPlanes();
        if (frame.getWidth() != w || frame.getHeight() != h || p[0].getPixelStride() != 1)
          throw new IllegalStateException("layout");
        pixels.clear();
        if (p[1].getRowStride() != p[2].getRowStride()
            || p[1].getPixelStride() != p[2].getPixelStride()
            || !rgba(
                p[0].getBuffer().slice(),
                p[1].getBuffer().slice(),
                p[2].getBuffer().slice(),
                pixels,
                p[0].getRowStride(),
                p[1].getRowStride(),
                p[1].getPixelStride(),
                w,
                h)) throw new IllegalStateException("chroma layout");
        if (reuse == null
            || reuse.getWidth() != w
            || reuse.getHeight() != h
            || !reuse.isMutable()
            || reuse.getConfig() != Bitmap.Config.ARGB_8888)
          reuse = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        reuse.copyPixelsFromBuffer(pixels);
        return reuse;
      } finally {
        codec.releaseOutputBuffer(out, false);
      }
    } catch (Exception e) {
      Log.w("Loupe", "AVC decode failed", e);
      close();
      Pair.call(12);
      return null;
    }
  }
}
