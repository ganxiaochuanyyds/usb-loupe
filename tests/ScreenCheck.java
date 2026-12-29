package dev.cat.loupe;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.*;
import android.os.*;
import java.io.*;

public class ScreenCheck extends Instrumentation {
  public void onCreate(Bundle b) {
    super.onCreate(b);
    start();
  }

  public void onStart() {
    Bundle report = new Bundle();
    Screen display = null;
    boolean test = false;
    try {
      display =
          (Screen)
              startActivitySync(
                  new Intent(getTargetContext(), Screen.class)
                      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      Thread.sleep(800);
      if (!"idle".equals(Pair.call(6))) throw new IOException("existing device");
      test = true;
      String ticket = Pair.call(3);
      if (ticket.isEmpty()) throw new IOException("no wifi");
      try (LocalServerSocket server = new LocalServerSocket("dev.cat.loupe.screencheck");
          LocalSocket conn = server.accept()) {
        if (conn.getPeerCredentials().getUid() != 2000) throw new IOException("not shell");
        conn.getOutputStream().write((ticket + "\n").getBytes("UTF-8"));
        for (int i = 0; i < 300 && display.shown == null; i++) Thread.sleep(50);
        if (display.shown == null) throw new IOException("no image");
        Screen a = display;
        Bitmap b = a.shown;
        report.putString("received", b.getWidth() + "x" + b.getHeight());
        runOnMainSync(() -> a.pause.performClick());
        Bitmap held = a.shown;
        Thread.sleep(950);
        report.putBoolean("freeze", a.held && held == a.shown);
        runOnMainSync(() -> a.pause.performClick());
        Thread.sleep(950);
        report.putBoolean("resume", !a.held && held != a.shown);
      }
    } catch (Throwable e) {
      report.putString(
          "failed", e.getClass().getSimpleName() + " line " + e.getStackTrace()[0].getLineNumber());
    } finally {
      if (test) Pair.call(4);
    }
    finish(0, report);
  }
}
