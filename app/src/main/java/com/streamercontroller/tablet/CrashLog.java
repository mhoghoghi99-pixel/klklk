package com.streamcontroller.tablet;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.PrintWriter;
import java.io.StringWriter;

/** Remembers why the app crashed, so the next start can show it on screen instead of just closing. */
final class CrashLog {
    private static boolean installed = false;

    private CrashLog() { }

    static synchronized void install(Context ctx) {
        if (installed) return;
        installed = true;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        final Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            public void uncaughtException(Thread t, Throwable e) {
                try { save(app, e, t.getName()); } catch (Throwable ignored) { }
                if (old != null) old.uncaughtException(t, e);
            }
        });
    }

    static void save(Context c, Throwable e, String thread) {
        StringWriter sw = new StringWriter();
        e.printStackTrace(new PrintWriter(sw));
        String text = "Thread: " + thread + "\nAndroid " + android.os.Build.VERSION.RELEASE
                + " (API " + android.os.Build.VERSION.SDK_INT + "), " + android.os.Build.MODEL + "\n\n" + sw;
        if (text.length() > 3000) text = text.substring(0, 3000);
        c.getSharedPreferences("sc_crash", Context.MODE_PRIVATE).edit().putString("last", text).commit();
    }

    static String get(Context c) {
        SharedPreferences p = c.getSharedPreferences("sc_crash", Context.MODE_PRIVATE);
        String s = p.getString("last", "");
        return s.length() > 0 ? s : null;
    }

    static void clear(Context c) {
        c.getSharedPreferences("sc_crash", Context.MODE_PRIVATE).edit().remove("last").commit();
    }
}
