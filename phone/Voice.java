package dev.cat.loupe;

import android.media.*;
import android.os.SystemClock;
import com.k2fsa.sherpa.onnx.*;
import java.io.*;
import java.util.concurrent.atomic.*;

final class Voice {
  final Lens owner;
  final AtomicBoolean shot = new AtomicBoolean();
  volatile boolean ready;
  volatile Thread running;

  Voice(Lens a) {
    owner = a;
  }

  void stop() {
    Thread old = running;
    running = null;
    ready = false;
    shot.set(false);
    if (old != null) old.interrupt();
  }

  void start() {
    if (running != null) return;
    running = new Thread(this::listen, "local-kws");
    running.start();
  }

  KeywordSpotter create() {
    KeywordSpotterConfig c = new KeywordSpotterConfig();
    c.getFeatConfig().setSampleRate(16000);
    c.getFeatConfig().setFeatureDim(80);
    OnlineModelConfig m = c.getModelConfig();
    m.setTokens("tokens.txt");
    m.setNumThreads(2);
    m.getTransducer().setEncoder("encoder.onnx");
    m.getTransducer().setDecoder("decoder.onnx");
    m.getTransducer().setJoiner("joiner.onnx");
    c.setKeywordsFile("keywords.txt");
    c.setKeywordsScore(2.2f);
    c.setKeywordsThreshold(.21f);
    c.setNumTrailingBlanks(1);
    return new KeywordSpotter(owner.getAssets(), c);
  }

  static boolean detect(KeywordSpotter k, OnlineStream s, float[] data) {
    s.acceptWaveform(data, 16000);
    while (k.isReady(s)) {
      k.decode(s);
      if (!k.getResult(s).getKeyword().isEmpty()) {
        k.reset(s);
        return true;
      }
    }
    return false;
  }

  void listen() {
    AudioRecord mic = null;
    KeywordSpotter k = null;
    OnlineStream stream = null;
    try {
      Signature.Segment segment = new Signature.Segment();
      Personal match = owner.personal;
      int token = match.session;
      if (running != Thread.currentThread()) return;
      int min =
          AudioRecord.getMinBufferSize(
              16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
      mic =
          new AudioRecord(
              MediaRecorder.AudioSource.VOICE_RECOGNITION,
              16000,
              AudioFormat.CHANNEL_IN_MONO,
              AudioFormat.ENCODING_PCM_16BIT,
              Math.max(min * 2, 8192));
      mic.startRecording();
      if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException();
      if (running != Thread.currentThread()) return;
      ready = true;
      owner.ui.post(match::microphoneReady);
      long last = 0;
      short[] samples = new short[1280];
      float[] data = new float[samples.length];
      while (running == Thread.currentThread()) {
        int n = mic.read(samples, 0, samples.length);
        if (n <= 0) throw new IOException();
        if (token != match.session) {
          segment.clear();
          token = match.session;
          if (stream != null) k.reset(stream);
        }
        boolean hit = false;
        if (match.open || match.templates != null) {
          if (k != null) {
            stream.release();
            stream = null;
            k.release();
            k = null;
          }
          for (int i = 0; i + Signature.STEP <= n; i += Signature.STEP) {
            float[] f = segment.feed(samples, i);
            if (f != null) hit |= match.evaluate(f, token);
          }
        } else {
          if (k == null) {
            k = create();
            stream = k.createStream("");
            if (stream.getPtr() == 0) throw new IOException();
          }
          for (int i = 0; i < samples.length; i++) data[i] = i < n ? samples[i] / 32768f : 0;
          hit = detect(k, stream, data);
        }
        if (hit
            && !match.open
            && token == match.session
            && SystemClock.elapsedRealtime() - last > 1700
            && running == Thread.currentThread()) {
          last = SystemClock.elapsedRealtime();
          if (owner.connected) {
            shot.set(true);
            owner.ui.post(
                () -> Pair.note(owner, match.templates == null ? "已识别「我要拍照」" : "个人口令已匹配"));
          } else owner.ui.post(() -> Pair.note(owner, "请先连接显示端"));
        }
      }
    } catch (Exception | LinkageError e) {
      android.util.Log.e("Loupe", "KWS " + e.getClass().getSimpleName());
      owner.ui.post(() -> Pair.note(owner, "手机麦克风未启动，请检查权限或其他录音应用"));
    } finally {
      if (mic != null) mic.release();
      if (stream != null) stream.release();
      if (k != null) k.release();
      if (running == Thread.currentThread()) {
        ready = false;
        running = null;
      }
    }
  }
}
