package com.streamcontroller.tablet;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Locale;

/**
 * Tiny web server that only listens on 127.0.0.1 (this tablet itself).
 * It hands the already-downloaded wallpaper (picture or video) to the page, with Range support
 * so the video can loop and seek. Because the file is on the tablet, nothing is streamed over Wi-Fi.
 */
class WallServer {

    final File dir;
    volatile int port = 0;
    private ServerSocket ss;
    private volatile boolean running = false;

    WallServer(File dir) { this.dir = dir; }

    void start() throws IOException {
        ss = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        port = ss.getLocalPort();
        running = true;
        Thread t = new Thread(new Runnable() { public void run() { acceptLoop(); } }, "wall-server");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        running = false;
        try { if (ss != null) ss.close(); } catch (IOException ignored) { }
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket s = ss.accept();
                Thread t = new Thread(new Runnable() { public void run() { handle(s); } });
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (!running) return;
            }
        }
    }

    private static String type(String name) {
        String n = name.toLowerCase(Locale.US);
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".webp")) return "image/webp";
        return "application/octet-stream";
    }

    private static void head(OutputStream out, String status, String ctype, long len, String extra) throws IOException {
        String h = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: " + ctype + "\r\n"
                + "Content-Length: " + len + "\r\n"
                + "Accept-Ranges: bytes\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Cache-Control: no-cache\r\n"
                + (extra == null ? "" : extra)
                + "Connection: close\r\n\r\n";
        out.write(h.getBytes("UTF-8"));
    }

    private void handle(Socket s) {
        RandomAccessFile raf = null;
        try {
            s.setSoTimeout(15000);
            InputStream in = s.getInputStream();
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = in.read()) != -1 && sb.length() < 8192) {
                sb.append((char) c);
                int l = sb.length();
                if (l >= 4 && sb.charAt(l - 4) == '\r' && sb.charAt(l - 3) == '\n'
                        && sb.charAt(l - 2) == '\r' && sb.charAt(l - 1) == '\n') break;
            }
            String[] lines = sb.toString().split("\r\n");
            if (lines.length == 0) return;
            String[] first = lines[0].split(" ");
            if (first.length < 2) return;
            String method = first[0];
            String path = first[1];
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            if (path.startsWith("/")) path = path.substring(1);
            String range = null;
            for (int i = 1; i < lines.length; i++) {
                if (lines[i].toLowerCase(Locale.US).startsWith("range:")) range = lines[i].substring(6).trim();
            }

            OutputStream out = new BufferedOutputStream(s.getOutputStream(), 65536);
            File f = new File(dir, path);
            if (!path.matches("[A-Za-z0-9._-]+") || path.contains("..") || !f.isFile()) {
                head(out, "404 Not Found", "text/plain", 0, null);
                out.flush();
                return;
            }
            long size = f.length();
            long start = 0, end = size - 1;
            boolean partial = false;
            if (range != null && range.startsWith("bytes=")) {
                String r = range.substring(6).trim();
                int dash = r.indexOf('-');
                if (dash >= 0) {
                    String a = r.substring(0, dash).trim(), b = r.substring(dash + 1).trim();
                    try {
                        if (a.length() == 0) {
                            long n = Long.parseLong(b);
                            start = Math.max(0, size - n);
                        } else {
                            start = Long.parseLong(a);
                            if (b.length() > 0) end = Math.min(size - 1, Long.parseLong(b));
                        }
                        partial = true;
                    } catch (NumberFormatException e) {
                        start = 0;
                        end = size - 1;
                        partial = false;
                    }
                }
            }
            if (start >= size || end < start) {
                head(out, "416 Range Not Satisfiable", "text/plain", 0, "Content-Range: bytes */" + size + "\r\n");
                out.flush();
                return;
            }
            long len = end - start + 1;
            head(out, partial ? "206 Partial Content" : "200 OK", type(path), len,
                    partial ? "Content-Range: bytes " + start + "-" + end + "/" + size + "\r\n" : null);
            if (!"HEAD".equals(method)) {
                raf = new RandomAccessFile(f, "r");
                raf.seek(start);
                byte[] buf = new byte[65536];
                long left = len;
                while (left > 0) {
                    int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n < 0) break;
                    out.write(buf, 0, n);
                    left -= n;
                }
            }
            out.flush();
        } catch (Exception ignored) {
            // the player closes connections all the time while seeking
        } finally {
            try { if (raf != null) raf.close(); } catch (IOException ignored) { }
            try { s.close(); } catch (IOException ignored) { }
        }
    }
}
