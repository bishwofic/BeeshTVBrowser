package com.beeshtv.browser;

import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;

/**
 * Live streams from far-away servers. The WebView fetches every piece of a stream over one shared
 * connection, and from a server on the other side of the world (a quarter of a second away) one
 * connection carries 2-5 Mbit/s however fast the line is: less than a 1080p stream needs, so the
 * picture plays a few seconds, stops for more, and the player gives up and reloads. A stream's
 * pieces (.ts and .m4s, a few seconds of video each) are fetched here instead, the first quarter
 * as it arrives and the rest over three more connections at once, which together keep up.
 *
 * Anything else, a small piece, a server that can't send parts of a file, or an answer other than
 * a plain 200, goes back to the WebView as usual (null).
 */
final class Segments {
    private static final Pattern SEGMENT = Pattern.compile("(?i).*\\.(ts|m4s)$");
    private static final int PARTS = 4;
    /** Below this a piece comes quickly enough over one connection. */
    private static final int MIN_SPLIT = 1 << 20;
    private static final int TIMEOUT_MS = 15000;
    private static final ExecutorService POOL = Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "segments");
        t.setDaemon(true);
        return t;
    });

    private Segments() { }

    static boolean wants(WebResourceRequest r) {
        if (r.isForMainFrame() || !"GET".equals(r.getMethod())) return false;
        String scheme = r.getUrl().getScheme(), path = r.getUrl().getPath();
        if (!"https".equals(scheme) && !"http".equals(scheme) || path == null || !SEGMENT.matcher(path).matches()) return false;
        // The player asking for part of a file already knows what it wants.
        for (String k : r.getRequestHeaders().keySet()) if ("range".equalsIgnoreCase(k)) return false;
        return true;
    }

    /** The piece, fetched over several connections; null to let the WebView fetch it itself. */
    static WebResourceResponse fetch(WebResourceRequest r, String userAgent) {
        Map<String, String> base = requestHeaders(r, userAgent);
        String at = r.getUrl().toString();
        Map<String, String> headers = withCookies(base, at);
        HttpURLConnection first = null;
        try {
            // Redirects are followed here, so the piece's real address (a CDN, often) is known once
            // and the other connections go straight to it, and each server gets only its own cookies.
            for (int hop = 0; ; hop++) {
                first = open(at, headers, null);
                int code = first.getResponseCode();
                String to = first.getHeaderField("Location");
                if (code < 300 || code >= 400 || to == null) break;
                // Read to the end rather than disconnect, so the connection is kept for the next piece.
                release(first);
                first = null;
                if (hop >= 5) return null;
                at = new URL(new URL(at), to).toString();
                if (!at.startsWith("https:") && !at.startsWith("http:")) return null;
                headers = withCookies(base, at);
            }
            int code = first.getResponseCode();
            long length = first.getContentLengthLong();
            if (code != 200) { first.disconnect(); return null; }
            boolean ranges = "bytes".equalsIgnoreCase(first.getHeaderField("Accept-Ranges"));
            String enc = first.getHeaderField("Content-Encoding");
            boolean plain = enc == null || "identity".equalsIgnoreCase(enc);
            InputStream body;
            if (!ranges || !plain || length < MIN_SPLIT) {
                body = first.getInputStream();
            } else {
                long part = (length + PARTS - 1) / PARTS;
                String target = at;
                Map<String, String> sent = headers;
                // The other parts start now, alongside the first.
                @SuppressWarnings("unchecked")
                Future<byte[]>[] rest = new Future[PARTS - 1];
                for (int i = 1; i < PARTS; i++) {
                    long from = i * part, to = Math.min(length, (i + 1) * part) - 1;
                    rest[i - 1] = POOL.submit(() -> range(target, sent, from, to));
                }
                body = new Joined(first, part, rest, target, sent, length);
            }
            return response(first, body, length);
        } catch (Exception e) {
            if (first != null) first.disconnect();
            return null;
        }
    }

    /** The page's request as the WebView would send it, less cookies (see withCookies). */
    private static Map<String, String> requestHeaders(WebResourceRequest r, String userAgent) {
        Map<String, String> h = new HashMap<>();
        for (Map.Entry<String, String> e : r.getRequestHeaders().entrySet())
            if (!"cookie".equalsIgnoreCase(e.getKey())) h.put(e.getKey(), e.getValue());
        h.put("User-Agent", userAgent);
        h.put("Accept-Encoding", "identity");
        return h;
    }

    /** The headers plus the cookies of the server at this address, and no other's. */
    private static Map<String, String> withCookies(Map<String, String> base, String url) {
        Map<String, String> h = new HashMap<>(base);
        String cookies = CookieManager.getInstance().getCookie(url);
        if (cookies != null && !cookies.isEmpty()) h.put("Cookie", cookies);
        return h;
    }

    private static HttpURLConnection open(String url, Map<String, String> headers, String range) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(TIMEOUT_MS);
        c.setReadTimeout(TIMEOUT_MS);
        c.setUseCaches(false);
        for (Map.Entry<String, String> e : headers.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
        if (range != null) c.setRequestProperty("Range", range);
        return c;
    }

    /** Bytes from..to (inclusive) of the piece. */
    private static byte[] range(String url, Map<String, String> headers, long from, long to) throws IOException {
        HttpURLConnection c = open(url, headers, "bytes=" + from + "-" + to);
        try {
            if (c.getResponseCode() != 206) throw new IOException("no range: " + c.getResponseCode());
            int n = (int) (to - from + 1);
            ByteArrayOutputStream out = new ByteArrayOutputStream(n);
            byte[] buf = new byte[64 * 1024];
            try (InputStream in = c.getInputStream()) {
                for (int k; out.size() < n && (k = in.read(buf)) > 0; ) out.write(buf, 0, k);
            }
            if (out.size() != n) throw new IOException("short range");
            return out.toByteArray();
        } finally {
            // A fresh connection each time: keeping them for the next piece measured no faster, and
            // a new one starts without what a stalled one may have left behind.
            c.disconnect();
        }
    }

    /** Reads a small answer (a redirect) to its end, so its connection can be used again. */
    private static void release(HttpURLConnection c) {
        try {
            InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) {
                byte[] buf = new byte[8192];
                int total = 0;
                for (int k; total < 65536 && (k = in.read(buf)) > 0; ) total += k;
                in.close();
            }
        } catch (IOException e) {
            c.disconnect();
        }
    }

    private static WebResourceResponse response(HttpURLConnection c, InputStream body, long length) {
        String type = c.getContentType();
        String mime = type == null ? "video/mp2t" : type.split(";")[0].trim();
        Map<String, String> out = new HashMap<>();
        for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
            String k = e.getKey();
            if (k == null || e.getValue().isEmpty()) continue;
            String lk = k.toLowerCase(Locale.ROOT);
            if (lk.equals("content-length") || lk.equals("transfer-encoding") || lk.equals("connection")
                    || lk.equals("content-encoding") || lk.equals("set-cookie")) continue;
            out.put(k, e.getValue().get(0));
        }
        if (length >= 0) out.put("Content-Length", String.valueOf(length));
        boolean cors = false;
        for (String k : out.keySet()) if ("access-control-allow-origin".equalsIgnoreCase(k)) cors = true;
        if (!cors) out.put("Access-Control-Allow-Origin", "*");
        return new WebResourceResponse(mime, null, 200, "OK", out, body);
    }

    /** The first part straight from the first connection as it arrives, then the others in turn. */
    private static final class Joined extends InputStream {
        private final HttpURLConnection first;
        private final InputStream head;
        private final Future<byte[]>[] rest;
        private final String url;
        private final Map<String, String> headers;
        private final long part, length;
        private long headLeft;
        private int next;
        private byte[] cur;
        private int pos;

        Joined(HttpURLConnection first, long part, Future<byte[]>[] rest, String url,
               Map<String, String> headers, long length) throws IOException {
            this.first = first;
            this.head = first.getInputStream();
            this.part = part;
            this.headLeft = part;
            this.rest = rest;
            this.url = url;
            this.headers = headers;
            this.length = length;
        }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) == 1 ? one[0] & 0xFF : -1;
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (headLeft > 0) {
                int k = head.read(b, off, (int) Math.min(len, headLeft));
                if (k < 0) throw new IOException("short first part");
                headLeft -= k;
                if (headLeft == 0) first.disconnect();
                return k;
            }
            while (cur == null || pos >= cur.length) {
                if (next >= rest.length) return -1;
                int i = next++;
                try {
                    cur = rest[i].get();
                } catch (Exception e) {
                    // One more try for a part that failed, on this thread.
                    long from = (i + 1) * part, to = Math.min(length, (i + 2) * part) - 1;
                    cur = range(url, headers, from, to);
                }
                pos = 0;
            }
            int k = Math.min(len, cur.length - pos);
            System.arraycopy(cur, pos, b, off, k);
            pos += k;
            return k;
        }

        @Override public void close() {
            for (Future<byte[]> f : rest) f.cancel(true);
            first.disconnect();
        }
    }
}
