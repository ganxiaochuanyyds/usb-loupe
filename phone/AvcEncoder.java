package dev.cat.loupe;

import android.media.*;
import android.os.Build;
import android.util.Log;
import java.nio.ByteBuffer;

// Each packet carries SPS/PPS and a single IDR. Independent access units let
// a slow display drop frames without stalling the other displays.
final class AvcEncoder {
  final int width, height;
  MediaCodec codec;
  byte[] config;
  boolean failed;
  final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

  AvcEncoder(int w, int h) {
    width = w;
    height = h;
  }

  static native boolean plane(
      ByteBuffer src, int ss, int sp, ByteBuffer dst, int ds, int dp, int w, int h, byte[] curve);

  void open() throws Exception {
    MediaFormat f = MediaFormat.createVideoFormat("video/avc", width, height);
    f.setInteger(
        MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
    f.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
    f.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(4000000, width * height * 13));
    f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 0);
    f.setInteger(MediaFormat.KEY_PRIORITY, 0);
    for (MediaCodecInfo c : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
      if (!c.isEncoder()) continue;
      String id = c.getName();
      if (Build.VERSION.SDK_INT >= 29
          ? !c.isHardwareAccelerated()
          : !(id.startsWith("OMX.") && !id.startsWith("OMX.google."))) continue;
      for (String type : c.getSupportedTypes()) {
        if (!type.equalsIgnoreCase("video/avc")
            || !c.getCapabilitiesForType(type).isFormatSupported(f)) continue;
        codec = MediaCodec.createByCodecName(id);
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        codec.start();
        Log.i("Loupe", "Hardware AVC " + id);
        return;
      }
    }
    throw new IllegalStateException("No hardware AVC");
  }

  byte[] encode(Image source, int settings, float step) {
    if (failed) return null;
    try {
      if (codec == null) open();
      int index = codec.dequeueInputBuffer(15000);
      if (index < 0) throw new IllegalStateException("input timeout");
      int length = codec.getInputBuffer(index).remaining();
      // getInputBuffer invalidates previously returned Image objects.
      Image input = codec.getInputImage(index);
      Image.Plane[] src = source.getPlanes(), dst = input.getPlanes();
      int lift = (settings & 63) - (settings >> 21 & 63);
      byte[] curve = lift > 0 ? Exposure.curve(lift * step) : null;
      for (int k = 0; k < 3; k++) {
        int sub = k == 0 ? 1 : 2;
        if (!plane(
            src[k].getBuffer().slice(),
            src[k].getRowStride(),
            src[k].getPixelStride(),
            dst[k].getBuffer().slice(),
            dst[k].getRowStride(),
            dst[k].getPixelStride(),
            width / sub,
            height / sub,
            k == 0 ? curve : null)) throw new IllegalStateException("plane layout");
      }
      codec.queueInputBuffer(index, 0, length, source.getTimestamp() / 1000, 0);
      for (int i = 0; i < 6; i++) {
        int out = codec.dequeueOutputBuffer(info, config == null ? 150000 : 65000);
        if (out == MediaCodec.INFO_TRY_AGAIN_LATER)
          throw new IllegalStateException("output timeout");
        if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          MediaFormat format = codec.getOutputFormat();
          ByteBuffer sps = format.getByteBuffer("csd-0"), pps = format.getByteBuffer("csd-1");
          if (sps != null && pps != null)
            config =
                ByteBuffer.allocate(sps.remaining() + pps.remaining()).put(sps).put(pps).array();
        }
        if (out < 0) continue;
        try {
          ByteBuffer b = codec.getOutputBuffer(out);
          if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
            if (config == null) {
              config = new byte[b.remaining()];
              b.get(config);
            }
            continue;
          }
          if (config == null
              || (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) == 0
              || config.length + info.size > 2000000)
            throw new IllegalStateException("not independent");
          byte[] packet = new byte[18 + config.length + info.size];
          Exposure.tag(packet, settings, step);
          ByteBuffer buffer = ByteBuffer.wrap(packet);
          buffer.position(14);
          buffer.putShort((short) width).putShort((short) height).put(config).put(b);
          return packet;
        } finally {
          codec.releaseOutputBuffer(out, false);
        }
      }
      throw new IllegalStateException("missing AVC frame");
    } catch (Exception e) {
      Log.w("Loupe", "Using JPEG", e);
      failed = true;
      close();
      return null;
    }
  }

  void close() {
    if (codec != null) {
      try {
        codec.release();
      } catch (Exception ignored) {
      }
      codec = null;
    }
  }
}
