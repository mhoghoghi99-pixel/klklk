package com.streamcontroller.tablet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.provider.Settings;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;

/**
 * Runs in the background and listens for the laptop's "I am here" broadcast.
 * When the laptop appears it opens the Stream Controller screen by itself.
 */
public class BeaconService extends Service {

    interface Listener { void onFound(String url); }

    static final int PORT = 8766;
    static volatile String lastUrl = "";
    static volatile long lastSeen = 0;            // SystemClock.elapsedRealtime() of the last beacon, 0 = never
    static volatile boolean activityVisible = false;
    static volatile Listener listener = null;

    private static final String CH_BG = "sc_background";
    private static final String CH_FOUND = "sc_found";

    private volatile boolean running = false;
    private boolean armed = true;                  // true = the next beacon may open the app
    private WifiManager.MulticastLock lock;

    @Override
    public void onCreate() {
        super.onCreate();
        CrashLog.install(this);
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            lock = wm.createMulticastLock("streamcontroller-bg");
            lock.setReferenceCounted(false);
            lock.acquire();
        } catch (Exception ignored) { }
        try {
            startForeground(1, buildOngoing());
        } catch (Throwable t) {
            CrashLog.save(this, t, "BeaconService.startForeground");   // do not take the whole app down
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!running) {
            running = true;
            new Thread(new Runnable() { public void run() { listen(); } }).start();
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onDestroy() {
        running = false;
        try { if (lock != null && lock.isHeld()) lock.release(); } catch (Exception ignored) { }
        super.onDestroy();
    }

    private void channels() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(CH_BG, "Running in background", NotificationManager.IMPORTANCE_LOW));
            nm.createNotificationChannel(new NotificationChannel(CH_FOUND, "Laptop found", NotificationManager.IMPORTANCE_HIGH));
        }
    }

    private PendingIntent openIntent() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
    }

    private Notification.Builder builder(String channel) {
        return Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, channel) : new Notification.Builder(this);
    }

    private Notification buildOngoing() {
        channels();
        return builder(CH_BG)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Stream Controller")
                .setContentText("Waiting for your laptop")
                .setContentIntent(openIntent())
                .setOngoing(true)
                .build();
    }

    private void listen() {
        while (running) {
            DatagramSocket sock = null;
            try {
                sock = new DatagramSocket(null);
                sock.setReuseAddress(true);
                sock.bind(new InetSocketAddress(PORT));
                sock.setSoTimeout(1000);
                byte[] buf = new byte[256];
                while (running) {
                    try {
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        sock.receive(p);
                        String m = new String(p.getData(), 0, p.getLength(), "UTF-8");
                        if (m.startsWith("STREAMCTRL|")) onBeacon(m.substring(11).trim());
                    } catch (SocketTimeoutException ignored) { }
                }
            } catch (Exception e) {
                try { Thread.sleep(3000); } catch (InterruptedException ignored) { }
            } finally {
                if (sock != null) sock.close();
            }
        }
    }

    private void onBeacon(String found) {
        long now = SystemClock.elapsedRealtime();
        // The laptop counts as "newly appeared" after 15 s of silence. This stops the app from
        // re-opening by itself right after you closed it while the laptop is still announcing.
        if (lastSeen == 0 || now - lastSeen > 15000) armed = true;
        lastSeen = now;
        lastUrl = found;

        Listener l = listener;
        if (l != null) l.onFound(found);

        if (activityVisible) { armed = false; return; }
        if (armed && getSharedPreferences("sc", MODE_PRIVATE).getBoolean("autoopen", true)) {
            armed = false;
            launch();
        }
    }

    private void launch() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        boolean allowed = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this);
        if (allowed) {
            try { startActivity(i); return; } catch (Exception ignored) { }
        }
        // Newer Android blocks apps from opening themselves unless "Display over other apps" is allowed:
        // show a tap-to-open notification instead.
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(2, builder(CH_FOUND)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("Laptop found")
                    .setContentText("Tap to open Stream Controller")
                    .setContentIntent(openIntent())
                    .setAutoCancel(true)
                    .build());
        } catch (Exception ignored) { }
    }
}
