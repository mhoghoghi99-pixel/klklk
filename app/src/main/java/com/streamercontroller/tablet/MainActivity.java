package com.streamcontroller.tablet;

import android.app.Activity;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Vibrator;
import android.content.pm.ActivityInfo;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public class MainActivity extends Activity {

    private static final int BEACON_PORT = 8766;
    private static final int IMMERSIVE = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;

    private WebView web;
    private FrameLayout rootView;
    private String url = "";
    private boolean manual = false;
    private BatteryView batView;
    private TextView batText;
    private LinearLayout bar;
    private TextView closeBtn;
    private View cover;
    private boolean closing = false;
    private static final int BAR_DP = 44;
    private final BroadcastReceiver batReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { updateBattery(i); }
    };
    private volatile boolean searching = false;

    // wallpaper that is downloaded to the tablet first, then played from here
    private File wallDir;
    private WallServer server;
    private volatile String activeDl = "";
    private Thread dlThread;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLog.install(this);
        String lastCrash = CrashLog.get(this);
        if (lastCrash != null) {            // it crashed last time: show why instead of closing again
            showCrash(lastCrash);
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setBackgroundDrawable(new ColorDrawable(0xFF000000));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        startBackgroundService();

        try {
            WifiManager wm = (WifiManager) getSystemService(Context.WIFI_SERVICE);
            WifiManager.MulticastLock lock = wm.createMulticastLock("streamcontroller");
            lock.setReferenceCounted(false);
            lock.acquire();
        } catch (Exception ignored) { }

        try {
            wallDir = new File(getFilesDir(), "wall");
            wallDir.mkdirs();
            server = new WallServer(wallDir);
            server.start();
        } catch (Exception e) {
            server = null;
        }

        web = new WebView(this);
        web.setBackgroundColor(0xFF05050A);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);   // icons are versioned (?v=), the page itself is sent no-cache
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);   // lets video wallpapers autoplay (with sound)
        web.addJavascriptInterface(new Bridge(), "Android");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView v, int code, String desc, String failingUrl) {
                if (failingUrl != null && strip(failingUrl).equals(strip(url))) {
                    if (manual) showMessage("Can't reach the laptop.<br>Retrying...", true);
                    else startSearch(false);
                }
            }
        });
        buildLayout();

        url = getSharedPreferences("sc", MODE_PRIVATE).getString("manual", "");
        if (url.length() > 0) {
            manual = true;
            web.loadUrl(url);
        } else {
            startSearch(true);
        }
        askPermissionsOnce();
    }

    private boolean crashMode = false;

    private void showCrash(String trace) {
        crashMode = true;
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(0xFF05050A);
        col.setPadding(dp(20), dp(20), dp(20), dp(20));
        TextView head = new TextView(this);
        head.setText("Stream Controller crashed last time. Please take a photo of this screen and send it.");
        head.setTextColor(0xFFFFFFFF);
        head.setTextSize(18);
        col.addView(head, new LinearLayout.LayoutParams(-1, -2));
        ScrollView sv = new ScrollView(this);
        TextView body = new TextView(this);
        body.setText(trace);
        body.setTextColor(0xFFFCA5A5);
        body.setTextSize(12);
        body.setPadding(0, dp(12), 0, dp(12));
        sv.addView(body);
        col.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        TextView btn = new TextView(this);
        btn.setText("Clear and try again");
        btn.setTextColor(0xFFFFFFFF);
        btn.setTextSize(18);
        btn.setGravity(Gravity.CENTER);
        btn.setBackgroundColor(0x55FFFFFF);
        btn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                CrashLog.clear(MainActivity.this);
                crashMode = false;
                recreate();
            }
        });
        col.addView(btn, new LinearLayout.LayoutParams(-1, dp(56)));
        setContentView(col);
    }

    private void startBackgroundService() {
        try {
            Intent si = new Intent(this, BeaconService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(si); else startService(si);
        } catch (Exception ignored) { }
    }

    /** One-time questions that newer Android needs so the app can open itself in the background. */
    private void askPermissionsOnce() {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
            }
            if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)
                    && !getSharedPreferences("sc", MODE_PRIVATE).getBoolean("overlayAsked", false)) {
                getSharedPreferences("sc", MODE_PRIVATE).edit().putBoolean("overlayAsked", true).commit();
                // wait a moment so the screen behind the dialog has been drawn (it is blurred behind the glass)
                rootView.postDelayed(new Runnable() {
                    public void run() {
                        if (isFinishing()) return;
                        new Glass("Open automatically?")
                                .message("To let Stream Controller open by itself when your laptop connects, allow "
                                        + "\"Display over other apps\" for it on the next screen.")
                                .button("Later", false, null)
                                .button("Open settings", true, new Runnable() {
                                    public void run() {
                                        try {
                                            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                    Uri.parse("package:" + getPackageName())));
                                        } catch (Exception ignored) { }
                                    }
                                })
                                .show();
                    }
                }, 900);
            }
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------------ glass dialogs

    private GradientDrawable glassFill(int fill, int stroke, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radius);
        g.setStroke(dp(1), stroke);
        return g;
    }

    private void pressFx(View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View view, MotionEvent e) {
                int a = e.getAction();
                if (a == MotionEvent.ACTION_DOWN) view.setAlpha(0.6f);
                else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) view.setAlpha(1f);
                return false;
            }
        });
    }

    /** A very small, very blurry copy of what is on screen: used as the frosted backdrop of the glass dialogs. */
    private Bitmap blurredSnapshot() {
        try {
            View v = rootView;
            int w = v.getWidth(), h = v.getHeight();
            if (w <= 0 || h <= 0) return null;
            int sw = Math.max(1, w / 16), sh = Math.max(1, h / 16);
            Bitmap small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(small);
            c.scale(sw / (float) w, sh / (float) h);
            v.draw(c);
            return Bitmap.createScaledBitmap(small, sw * 3, sh * 3, true);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Glass-style popup: frosted backdrop, translucent panel with a soft highlight, always-readable white text. */
    private class Glass {
        final Dialog d;
        final FrameLayout panel;
        final LinearLayout col;
        LinearLayout btnRow;
        View focus;

        Glass(String title) {
            final Dialog dlg = new Dialog(MainActivity.this, android.R.style.Theme_Translucent_NoTitleBar);
            d = dlg;
            FrameLayout back = new FrameLayout(MainActivity.this);
            Bitmap snap = blurredSnapshot();
            if (snap != null) {
                ImageView iv = new ImageView(MainActivity.this);
                iv.setScaleType(ImageView.ScaleType.FIT_XY);
                iv.setImageBitmap(snap);
                back.addView(iv, new FrameLayout.LayoutParams(-1, -1));
            }
            View tint = new View(MainActivity.this);
            tint.setBackgroundColor(snap != null ? 0x88000000 : 0xB0000000);
            back.addView(tint, new FrameLayout.LayoutParams(-1, -1));
            back.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { dlg.dismiss(); }
            });

            int sw = getResources().getDisplayMetrics().widthPixels;
            int pw = Math.min(dp(560), (int) (sw * 0.9f));
            panel = new FrameLayout(MainActivity.this);
            GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{0xD2474D80, 0xC21B1D3A});
            float r = dp(26);
            bg.setCornerRadius(r);
            bg.setStroke(dp(1), 0x78FFFFFF);
            panel.setBackground(bg);
            panel.setClickable(true);

            View gloss = new View(MainActivity.this);       // the shiny highlight along the top edge
            GradientDrawable gl = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x46FFFFFF, 0x00FFFFFF});
            gl.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
            gloss.setBackground(gl);
            panel.addView(gloss, new FrameLayout.LayoutParams(-1, dp(90), Gravity.TOP));

            ScrollView sv = new ScrollView(MainActivity.this);
            sv.setVerticalScrollBarEnabled(false);
            col = new LinearLayout(MainActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(26), dp(24), dp(26), dp(22));
            sv.addView(col, new FrameLayout.LayoutParams(-1, -2));
            panel.addView(sv, new FrameLayout.LayoutParams(-1, -2));

            TextView t = new TextView(MainActivity.this);
            t.setText(title);
            t.setTextColor(0xFFFFFFFF);
            t.setTextSize(21);
            t.setTypeface(null, Typeface.BOLD);
            t.setShadowLayer(5, 0, 1, 0xCC000000);
            col.addView(t, new LinearLayout.LayoutParams(-1, -2));

            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(pw, -2, Gravity.CENTER);
            plp.topMargin = dp(16);
            plp.bottomMargin = dp(16);
            back.addView(panel, plp);
            dlg.setContentView(back, new ViewGroup.LayoutParams(-1, -1));
        }

        Glass message(String m) {
            TextView t = new TextView(MainActivity.this);
            t.setText(m);
            t.setTextColor(0xFFEEF0FF);
            t.setTextSize(16);
            t.setLineSpacing(0, 1.18f);
            t.setShadowLayer(4, 0, 1, 0xB0000000);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(12);
            col.addView(t, lp);
            return this;
        }

        Glass view(View v) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(14);
            col.addView(v, lp);
            return this;
        }

        Glass item(String label, boolean danger, final Runnable r) {
            TextView t = new TextView(MainActivity.this);
            t.setText(label);
            t.setTextColor(danger ? 0xFFFFC2C2 : 0xFFFFFFFF);
            t.setTextSize(17);
            t.setShadowLayer(4, 0, 1, 0xB0000000);
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setPadding(dp(18), dp(14), dp(18), dp(14));
            t.setBackground(glassFill(danger ? 0x38FF5A5A : 0x2CFFFFFF, danger ? 0x77FF9A9A : 0x58FFFFFF, dp(16)));
            pressFx(t);
            t.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    d.dismiss();
                    if (r != null) r.run();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(9);
            col.addView(t, lp);
            return this;
        }

        Glass button(String label, boolean primary, final Runnable r) {
            if (btnRow == null) {
                btnRow = new LinearLayout(MainActivity.this);
                btnRow.setOrientation(LinearLayout.HORIZONTAL);
                btnRow.setGravity(Gravity.END);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.topMargin = dp(22);
                col.addView(btnRow, lp);
            }
            TextView b = new TextView(MainActivity.this);
            b.setText(label);
            b.setTextColor(0xFFFFFFFF);
            b.setTextSize(16);
            b.setTypeface(null, Typeface.BOLD);
            b.setShadowLayer(3, 0, 1, 0x99000000);
            b.setGravity(Gravity.CENTER);
            b.setPadding(dp(24), dp(12), dp(24), dp(12));
            if (primary) {
                GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{0xFF8B5CF6, 0xFF06B6D4});
                g.setCornerRadius(dp(26));
                g.setStroke(dp(1), 0x88FFFFFF);
                b.setBackground(g);
            } else {
                b.setBackground(glassFill(0x30FFFFFF, 0x70FFFFFF, dp(26)));
            }
            pressFx(b);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    d.dismiss();
                    if (r != null) r.run();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.leftMargin = dp(10);
            btnRow.addView(b, lp);
            return this;
        }

        Glass focusOn(View v) { focus = v; return this; }

        void show() {
            try {
                Window w = d.getWindow();
                w.setLayout(-1, -1);
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
                // show without stealing focus first, so the status/navigation bars do not pop back up
                w.setFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
                d.show();
                w.getDecorView().setSystemUiVisibility(IMMERSIVE);
                w.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
                panel.setAlpha(0f);
                panel.setScaleX(0.92f);
                panel.setScaleY(0.92f);
                panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260)
                        .setInterpolator(new AccelerateDecelerateInterpolator()).start();
                if (focus != null) focus.requestFocus();
            } catch (Exception ignored) { }
        }
    }

    // ------------------------------------------------------------------ page <-> app bridge

    /** Lets the page fade the clock / battery / close bar, keep the sound setting and download wallpapers. */
    private class Bridge {
        @JavascriptInterface
        public void setBar(final int visible) {
            runOnUiThread(new Runnable() {
                public void run() {
                    if (bar == null) return;
                    bar.animate().alpha(visible == 1 ? 1f : 0f).setDuration(450)
                            .setInterpolator(new AccelerateDecelerateInterpolator()).withLayer().start();
                    closeBtn.setClickable(visible == 1);
                }
            });
        }

        /** Height of the clock/close bar in CSS px (= dp), so the page can keep its buttons clear of it. */
        @JavascriptInterface
        public int barHeight() { return BAR_DP; }

        @JavascriptInterface
        public String deviceName() { return Build.MODEL == null ? "Tablet" : Build.MODEL; }

        @JavascriptInterface
        public void vibrate(final int ms) {
            runOnUiThread(new Runnable() {
                public void run() {
                    try {
                        Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                        if (v != null && v.hasVibrator()) v.vibrate(Math.max(1, Math.min(200, ms)));
                    } catch (Exception ignored) { }
                }
            });
        }

        /** pct 1..100 sets the screen brightness for this app, -1 gives it back to the system (auto). */
        @JavascriptInterface
        public void setBrightness(final int pct) {
            runOnUiThread(new Runnable() {
                public void run() {
                    try {
                        WindowManager.LayoutParams lp = getWindow().getAttributes();
                        lp.screenBrightness = pct < 0 ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : Math.max(0.01f, Math.min(1f, pct / 100f));
                        getWindow().setAttributes(lp);
                    } catch (Exception ignored) { }
                }
            });
        }

        /** auto | landscape | portrait */
        @JavascriptInterface
        public void setOrientation(final String mode) {
            runOnUiThread(new Runnable() {
                public void run() {
                    try {
                        // the app is a landscape app: only "portrait" and "free" change that
                        int o = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
                        if ("portrait".equals(mode)) o = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
                        else if ("free".equals(mode)) o = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
                        setRequestedOrientation(o);
                    } catch (Exception ignored) { }
                }
            });
        }

        @JavascriptInterface
        public boolean getMuted() {
            return getSharedPreferences("sc", MODE_PRIVATE).getBoolean("muted", false);
        }

        @JavascriptInterface
        public void setMuted(boolean m) {
            getSharedPreferences("sc", MODE_PRIVATE).edit().putBoolean("muted", m).commit();
        }

        /** Address of the wallpaper on this tablet if it was fully downloaded before, otherwise "". */
        @JavascriptInterface
        public String localUrl(String name, String size) {
            String n = safeName(name);
            if (n == null || server == null || wallDir == null) return "";
            File f = new File(wallDir, n);
            long exp = parseLong(size);
            if (f.isFile() && f.length() > 0 && (exp <= 0 || f.length() == exp)) {
                return "http://127.0.0.1:" + server.port + "/" + n;
            }
            return "";
        }

        /** Starts (or continues) downloading the wallpaper from the laptop; progress goes back to the page. */
        @JavascriptInterface
        public void download(final String address, String name, String size) {
            final String n = safeName(name);
            if (n == null) return;
            if (server == null || wallDir == null) {                  // cannot store it: stream it instead
                js("window.scDlDone&&scDlDone(" + q(n) + "," + q(address) + ")");
                return;
            }
            final long exp = parseLong(size);
            synchronized (MainActivity.this) {
                if (n.equals(activeDl) && dlThread != null && dlThread.isAlive()) return;   // already running
                activeDl = n;
                dlThread = new Thread(new Runnable() {
                    public void run() { runDownload(address, n, exp); }
                }, "wall-download");
                dlThread.setDaemon(true);
                dlThread.start();
            }
        }
    }

    private static String safeName(String name) {
        if (name == null || !name.matches("[A-Za-z0-9._-]+") || name.contains("..")) return null;
        return name;
    }

    private static long parseLong(String s) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0; }
    }

    private static String q(String s) { return JSONObject.quote(s); }

    private void js(final String code) {
        runOnUiThread(new Runnable() {
            public void run() {
                try {
                    if (web == null) return;
                    if (Build.VERSION.SDK_INT >= 19) web.evaluateJavascript(code, null);
                    else web.loadUrl("javascript:" + code);
                } catch (Exception ignored) { }
            }
        });
    }

    private void runDownload(String address, String name, long expect) {
        File fin = new File(wallDir, name);
        File part = new File(wallDir, name + ".part");
        int tries = 0;
        long lastPost = 0;
        String err = "connection lost";
        while (name.equals(activeDl) && tries < 6) {
            HttpURLConnection c = null;
            InputStream in = null;
            FileOutputStream out = null;
            try {
                long have = part.exists() ? part.length() : 0;
                if (expect > 0 && have > expect) { part.delete(); have = 0; }
                if (expect > 0 && have == expect) { finishDownload(name, fin, part, expect); return; }
                c = (HttpURLConnection) new URL(address).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(15000);
                c.setRequestProperty("Accept-Encoding", "identity");
                if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
                int code = c.getResponseCode();
                if (code != 200 && code != 206) throw new IOException("HTTP " + code);
                boolean append = code == 206;
                if (!append) have = 0;
                long len = c.getContentLength();
                long total = expect > 0 ? expect : (len > 0 ? have + len : -1);
                in = c.getInputStream();
                out = new FileOutputStream(part, append);
                byte[] buf = new byte[65536];
                long got = have;
                int n;
                js("window.scDl&&scDl(" + q(name) + "," + got + "," + total + ")");
                while (name.equals(activeDl) && (n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    got += n;
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastPost > 120) {
                        lastPost = now;
                        js("window.scDl&&scDl(" + q(name) + "," + got + "," + total + ")");
                    }
                }
                out.flush();
                out.close();
                out = null;
                if (!name.equals(activeDl)) return;                     // cancelled
                if (expect > 0 && part.length() != expect) throw new IOException("incomplete");
                js("window.scDl&&scDl(" + q(name) + "," + got + "," + total + ")");
                finishDownload(name, fin, part, expect);
                return;
            } catch (Exception e) {
                tries++;
                err = e.getMessage() == null ? "connection lost" : e.getMessage();
                js("window.scDlMsg&&scDlMsg(" + q(name) + "," + q("Connection lost - trying again...") + ")");
                try { Thread.sleep(1500); } catch (InterruptedException ignored) { }
            } finally {
                try { if (out != null) out.close(); } catch (IOException ignored) { }
                try { if (in != null) in.close(); } catch (IOException ignored) { }
                if (c != null) c.disconnect();
            }
        }
        if (name.equals(activeDl)) {
            js("window.scDlErr&&scDlErr(" + q(name) + "," + q("Download failed (" + err + ")") + ")");
        }
    }

    private void finishDownload(String name, File fin, File part, long expect) throws IOException {
        if (fin.exists()) fin.delete();
        if (!part.renameTo(fin)) throw new IOException("could not save the file");
        File[] all = wallDir.listFiles();          // older wallpapers are not needed any more
        if (all != null) {
            for (File f : all) {
                if (!f.getName().equals(name)) f.delete();
            }
        }
        js("window.scDlDone&&scDlDone(" + q(name) + "," + q("http://127.0.0.1:" + server.port + "/" + name) + ")");
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void style(TextView t, float sp) {
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(sp);
        t.setShadowLayer(4, 0, 0, 0xFF000000);
    }

    /** Web page fills the screen; clock (left), battery and close button (right) float on top. */
    private void buildLayout() {
        FrameLayout root = new FrameLayout(this);
        rootView = root;
        root.setBackgroundColor(0xFF05050A);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));

        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), 0, dp(12), 0);

        TextClock clock = new TextClock(this);
        clock.setFormat12Hour("h:mm a");
        clock.setFormat24Hour("HH:mm");
        style(clock, 18);
        bar.addView(clock, new LinearLayout.LayoutParams(-2, -2));

        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        batView = new BatteryView(this);
        bar.addView(batView, new LinearLayout.LayoutParams(dp(28), dp(14)));
        batText = new TextView(this);
        style(batText, 15);
        batText.setPadding(dp(6), 0, dp(12), 0);
        bar.addView(batText, new LinearLayout.LayoutParams(-2, -2));

        final TextView close = new TextView(this);
        closeBtn = close;
        close.setText("\u00D7");
        close.setTextColor(0xFFFFFFFF);
        close.setTextSize(24);
        close.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x55FFFFFF);
        close.setBackground(bg);
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { closeWithFade(); }
        });
        bar.addView(close, new LinearLayout.LayoutParams(dp(32), dp(32)));

        root.addView(bar, new FrameLayout.LayoutParams(-1, dp(BAR_DP), Gravity.TOP));

        // Black sheet on top of everything: fades out at start-up and fades in when closing.
        cover = new View(this);
        cover.setBackgroundColor(0xFF000000);
        root.addView(cover, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        cover.animate().alpha(0f).setDuration(700).setStartDelay(150)
                .setInterpolator(new AccelerateDecelerateInterpolator()).start();
    }

    /** Fades the whole screen to black, then closes. */
    private void closeWithFade() {
        if (closing) return;
        closing = true;
        searching = false;
        js("window.scPause&&scPause()");
        cover.animate().cancel();
        cover.animate().alpha(1f).setStartDelay(0).setDuration(500)
                .setInterpolator(new AccelerateDecelerateInterpolator())
                .withEndAction(new Runnable() {
                    public void run() {
                        finish();
                        overridePendingTransition(0, 0);
                    }
                }).start();
    }

    private void updateBattery(Intent i) {
        if (i == null) return;
        int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        if (level < 0 || scale <= 0) return;
        int pct = level * 100 / scale;
        boolean charging = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        batText.setText(pct + "%");
        batView.set(pct, charging);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (crashMode || rootView == null) return;
        BeaconService.activityVisible = true;
        BeaconService.listener = new BeaconService.Listener() {
            public void onFound(final String found) {
                runOnUiThread(new Runnable() { public void run() { if (searching) connectTo(found); } });
            }
        };
        updateBattery(registerReceiver(batReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED)));
        js("window.scResume&&scResume()");              // wallpaper video (and its sound) continues
    }

    @Override
    protected void onPause() {
        BeaconService.activityVisible = false;
        BeaconService.listener = null;
        try { unregisterReceiver(batReceiver); } catch (Exception ignored) { }
        js("window.scPause&&scPause()");                // never keep playing sound in the background
        super.onPause();
    }

    /** Small battery icon; turns green with a lightning bolt while charging, red when low. */
    private static class BatteryView extends View {
        private int level = 100;
        private boolean charging;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        BatteryView(Context c) { super(c); }

        void set(int l, boolean ch) { level = l; charging = ch; invalidate(); }

        @Override
        protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density;
            float w = getWidth(), h = getHeight(), bw = w - 3 * d;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.6f * d);
            p.setColor(0xFFFFFFFF);
            c.drawRoundRect(new RectF(d, d, bw - d, h - d), 3 * d, 3 * d, p);
            p.setStyle(Paint.Style.FILL);
            c.drawRect(bw - d, h * 0.3f, w, h * 0.7f, p);
            p.setColor(charging ? 0xFF4ADE80 : (level <= 20 ? 0xFFF87171 : 0xFFFFFFFF));
            float inner = (bw - 5 * d) * Math.max(0, Math.min(100, level)) / 100f;
            c.drawRect(2.5f * d, 2.5f * d, 2.5f * d + inner, h - 2.5f * d, p);
            if (charging) {
                float cx = bw / 2f, cy = h / 2f;
                Path b = new Path();
                b.moveTo(cx + 1.5f * d, cy - 5.5f * d);
                b.lineTo(cx - 3 * d, cy + 0.5f * d);
                b.lineTo(cx - 0.3f * d, cy + 0.5f * d);
                b.lineTo(cx - 1.5f * d, cy + 5.5f * d);
                b.lineTo(cx + 3 * d, cy - 0.5f * d);
                b.lineTo(cx + 0.3f * d, cy - 0.5f * d);
                b.close();
                p.setColor(0xFF000000);
                c.drawPath(b, p);
            }
        }
    }

    private static String strip(String u) {
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    private void showMessage(String text, boolean retry) {
        String html = "<html><body style='background:#05050a;color:#aaa;font-family:sans-serif;"
                + "text-align:center;padding-top:22%;font-size:24px'>" + text
                + "<br><br><small>Press Back for options.</small>"
                + (retry ? "<script>setTimeout(function(){location.href='" + url + "';},3000);</script>" : "")
                + "</body></html>";
        web.loadDataWithBaseURL(retry ? url : "about:blank", html, "text/html", "utf-8", null);
    }

    private void connectTo(String found) {
        searching = false;
        url = found;
        web.loadUrl(found);
    }

    /** Waits for the background service to report the laptop (it already listens all the time). */
    private void startSearch(boolean useLast) {
        if (searching) return;
        searching = true;
        showMessage("Searching for your laptop...<br>Open Stream Controller on it.", false);
        long age = SystemClock.elapsedRealtime() - BeaconService.lastSeen;
        if (useLast && BeaconService.lastSeen != 0 && BeaconService.lastUrl.length() > 0 && age < 5000) {
            connectTo(BeaconService.lastUrl);
        }
    }

    private void askAddress() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setSingleLine(true);
        input.setText(url.length() > 0 ? url : "192.168.");
        input.setSelection(input.getText().length());
        input.setTextColor(0xFFFFFFFF);
        input.setHintTextColor(0x99FFFFFF);
        input.setTextSize(17);
        input.setPadding(dp(16), dp(12), dp(16), dp(12));
        input.setBackground(glassFill(0x30FFFFFF, 0x70FFFFFF, dp(16)));
        new Glass("Laptop address")
                .message("Type the address shown in the Windows app.")
                .view(input)
                .button("Cancel", false, null)
                .button("Connect", true, new Runnable() {
                    public void run() {
                        String a = input.getText().toString().trim();
                        if (a.length() == 0) return;
                        if (!a.startsWith("http")) a = "http://" + a;
                        if (a.indexOf(':', 7) < 0) a = a + ":8765";
                        searching = false;
                        manual = true;
                        url = a;
                        getSharedPreferences("sc", MODE_PRIVATE).edit().putString("manual", url).commit();
                        web.loadUrl(url);
                    }
                })
                .focusOn(input)
                .show();
    }

    private void showMenu() {
        boolean auto = getSharedPreferences("sc", MODE_PRIVATE).getBoolean("autoopen", true);
        new Glass("Stream Controller")
                .item("Search for laptop again", false, new Runnable() {
                    public void run() {
                        manual = false;
                        getSharedPreferences("sc", MODE_PRIVATE).edit().remove("manual").commit();
                        searching = false;
                        startSearch(true);
                    }
                })
                .item("Enter address manually", false, new Runnable() {
                    public void run() { askAddress(); }
                })
                .item("Reload", false, new Runnable() {
                    public void run() { if (url.length() > 0) web.loadUrl(url); }
                })
                .item("Open automatically: " + (auto ? "ON  (tap to turn off)" : "OFF  (tap to turn on)"), false, new Runnable() {
                    public void run() {
                        boolean on = getSharedPreferences("sc", MODE_PRIVATE).getBoolean("autoopen", true);
                        getSharedPreferences("sc", MODE_PRIVATE).edit().putBoolean("autoopen", !on).commit();
                    }
                })
                .item("Close", false, new Runnable() {
                    public void run() { closeWithFade(); }
                })
                .item("Quit completely (stop background)", true, new Runnable() {
                    public void run() {
                        stopService(new Intent(MainActivity.this, BeaconService.class));
                        closeWithFade();
                    }
                })
                .show();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && !crashMode) {
            showMenu();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        searching = false;
        activeDl = "";
        try { if (server != null) server.stop(); } catch (Exception ignored) { }
        try {
            if (web != null) {
                web.stopLoading();
                web.loadUrl("about:blank");
                ViewGroup p = (ViewGroup) web.getParent();
                if (p != null) p.removeView(web);
                web.destroy();                 // also stops any wallpaper sound
            }
        } catch (Exception ignored) { }
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            getWindow().getDecorView().setSystemUiVisibility(IMMERSIVE);
        }
    }
}
