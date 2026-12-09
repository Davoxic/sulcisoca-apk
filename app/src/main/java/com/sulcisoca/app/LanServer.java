package com.sulcisoca.app;

import android.content.res.AssetManager;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Server HTTP minimale per il multigiocatore locale: serve i file del gioco (assets/www) agli altri telefoni
 *  e passa le richieste /api/... alla pagina dell'host (LanServer.req in lan.js), che risponde con lanReply. */
public class LanServer {
    public interface Forward { void request(int rid, String method, String path, String query, String body); }

    private static final Map<String, String> MIME = new HashMap<>();
    static {
        MIME.put("html", "text/html; charset=utf-8"); MIME.put("js", "text/javascript; charset=utf-8");
        MIME.put("css", "text/css; charset=utf-8"); MIME.put("json", "application/json; charset=utf-8");
        MIME.put("png", "image/png"); MIME.put("jpg", "image/jpeg"); MIME.put("jpeg", "image/jpeg");
        MIME.put("svg", "image/svg+xml"); MIME.put("mp3", "audio/mpeg"); MIME.put("ogg", "audio/ogg");
        MIME.put("wav", "audio/wav"); MIME.put("m4a", "audio/mp4"); MIME.put("webp", "image/webp");
    }

    private static class Pending { final CountDownLatch done = new CountDownLatch(1); int status = 500; String body = "{}"; }

    private final AssetManager assets;
    private final Forward forward;
    private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();
    private final AtomicInteger ids = new AtomicInteger();
    private ServerSocket server;

    public LanServer(AssetManager assets, Forward forward) { this.assets = assets; this.forward = forward; }

    public synchronized void start(int port) throws Exception {
        if (server != null && !server.isClosed()) return;
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress((InetAddress) null, port));
        server = s;
        Thread t = new Thread(() -> {
            while (!s.isClosed()) {
                try {
                    Socket c = s.accept();
                    new Thread(() -> handle(c), "lan-conn").start();
                } catch (Exception e) { /* chiuso */ }
            }
        }, "lan-accept");
        t.setDaemon(true);
        t.start();
    }

    public synchronized void stop() {
        try { if (server != null) server.close(); } catch (Exception ignored) {}
        server = null;
        for (Pending p : pending.values()) p.done.countDown();
        pending.clear();
    }

    public void reply(int rid, int status, String body) {
        Pending p = pending.remove(rid);
        if (p == null) return;
        p.status = status; p.body = body == null ? "{}" : body;
        p.done.countDown();
    }

    private static String readLine(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 16384) throw new Exception("riga troppo lunga");
        }
        if (c < 0 && b.size() == 0) return null;
        return b.toString("UTF-8");
    }

    private void handle(Socket c) {
        try (Socket sock = c) {
            sock.setSoTimeout(30000);
            InputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();
            String line = readLine(in);
            if (line == null) return;
            String[] parts = line.split(" ");
            if (parts.length < 2) return;
            String method = parts[0].toUpperCase(Locale.ROOT), target = parts[1];
            int len = 0;
            String h;
            while ((h = readLine(in)) != null && !h.isEmpty()) {
                int k = h.indexOf(':');
                if (k > 0 && h.substring(0, k).trim().equalsIgnoreCase("content-length")) len = Integer.parseInt(h.substring(k + 1).trim());
            }
            byte[] body = new byte[Math.max(0, Math.min(len, 4 * 1024 * 1024))];
            int n = 0;
            while (n < body.length) { int r = in.read(body, n, body.length - n); if (r < 0) break; n += r; }
            String path = target, query = "";
            int q = target.indexOf('?');
            if (q >= 0) { path = target.substring(0, q); query = target.substring(q + 1); }
            path = java.net.URLDecoder.decode(path, "UTF-8");
            if (method.equals("OPTIONS")) { send(out, 204, "text/plain", new byte[0]); return; }
            if (path.startsWith("/api/")) {
                int rid = ids.incrementAndGet();
                Pending p = new Pending();
                pending.put(rid, p);
                forward.request(rid, method, path, query, new String(body, 0, n, StandardCharsets.UTF_8));
                if (!p.done.await(25, TimeUnit.SECONDS)) { pending.remove(rid); p.status = 504; p.body = "{\"error\":\"L'host non risponde\"}"; }
                send(out, p.status, "application/json", p.body.getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (path.equals("/") || path.isEmpty()) path = "/index.html";
            if (path.contains("..")) { send(out, 403, "text/plain", "no".getBytes(StandardCharsets.UTF_8)); return; }
            String ext = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            String type = MIME.containsKey(ext) ? MIME.get(ext) : "application/octet-stream";
            byte[] data;
            try (InputStream a = assets.open("www" + path)) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[65536]; int r;
                while ((r = a.read(buf)) > 0) b.write(buf, 0, r);
                data = b.toByteArray();
            } catch (Exception e) {
                send(out, 404, "text/plain", "non trovato".getBytes(StandardCharsets.UTF_8));
                return;
            }
            send(out, 200, type, method.equals("HEAD") ? null : data);
        } catch (Exception ignored) {}
    }

    private static void send(OutputStream out, int status, String type, byte[] data) throws Exception {
        String reason = status == 200 ? "OK" : status == 204 ? "No Content" : status == 404 ? "Not Found" : "Status";
        int len = data == null ? 0 : data.length;
        String head = "HTTP/1.1 " + status + " " + reason + "\r\nContent-Type: " + type + "\r\nContent-Length: " + len
                + "\r\nCache-Control: no-store\r\nAccess-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: Content-Type\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        if (data != null) out.write(data);
        out.flush();
    }
}
