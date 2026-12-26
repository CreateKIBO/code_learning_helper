package com.codementor.player;

import com.codementor.course.LocalSubtitleParser;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Loopback-only HTTP Range streaming server for local course videos.
 *
 * <p>Binds strictly to {@code 127.0.0.1} on an ephemeral port and only serves opaque, registered media
 * tokens scoped to a per-session random secret. Supports HTTP {@code 206 Partial Content} so large local
 * videos seek instantaneously inside WebView2 without loading files into memory.
 */
@Service(Service.Level.APP)
public final class LocalMediaServer implements Disposable {
    private static final Logger LOG = Logger.getInstance(LocalMediaServer.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int MAX_REGISTERED = 8;
    private static final int STREAM_BUFFER_BYTES = 64 * 1024;

    private record Entry(Path videoFile, @Nullable Path subtitleFile, String bridgeName, long generation,
                         String videoId, int part, int startSeconds) {}

    private record CachedSubtitle(Path file, long lastModifiedMillis, byte[] vtt) {}

    private final Object lock = new Object();
    private final String sessionToken = randomToken(24);
    private volatile CachedSubtitle cachedSubtitle;
    private final Map<String, Entry> entries = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
            return size() > MAX_REGISTERED;
        }
    };
    private HttpServer server;
    private ExecutorService executor;
    private int port;
    private boolean disposed;

    public LocalMediaServer() {}

    public static LocalMediaServer getInstance() {
        return ApplicationManager.getApplication().getService(LocalMediaServer.class);
    }

    /** Files checked and normalised by {@link #prepare}; registering them needs no further disk access. */
    public record Prepared(Path videoFile, @Nullable Path subtitleFile) {}

    /**
     * Disk and socket work for one local video: checks the files and starts the loopback server.
     * Call it on a background thread; a removable or network drive can stall here.
     */
    public Prepared prepare(Path videoFile, @Nullable Path subtitleFile) throws IOException {
        if (videoFile == null || !Files.isRegularFile(videoFile)) {
            throw new IOException("本地视频文件不存在：" + videoFile);
        }
        Path cleanVideo = videoFile.toAbsolutePath().normalize();
        Path cleanSub = subtitleFile != null && Files.isRegularFile(subtitleFile)
                ? subtitleFile.toAbsolutePath().normalize() : null;
        synchronized (lock) {
            if (disposed) throw new IOException("本地媒体服务已关闭。");
            ensureStarted();
        }
        return new Prepared(cleanVideo, cleanSub);
    }

    /** Registers prepared files under a fresh token. Only touches memory, so it is safe on the EDT. */
    public URI register(Prepared prepared, String bridgeName, long generation,
                        String videoId, int part, int startSeconds) throws IOException {
        if (!BilibiliPageScripts.isBridgeName(bridgeName)) {
            throw new IllegalArgumentException("invalid bridge name");
        }
        // The ID is written into the player page's script; it comes from catalog.json, so check its shape.
        if (!PlayerNavigationPolicy.isVideo(videoId)) {
            throw new IllegalArgumentException("invalid video id");
        }
        String token = randomToken(16);
        int activePort;
        synchronized (lock) {
            if (disposed || server == null) throw new IOException("本地媒体服务已关闭。");
            entries.put(token, new Entry(prepared.videoFile(), prepared.subtitleFile(), bridgeName, generation,
                    videoId, Math.max(1, part), Math.max(0, startSeconds)));
            activePort = port;
        }
        return URI.create("http://127.0.0.1:" + activePort + "/" + sessionToken + "/player/" + token);
    }

    /** Registers one local video (and optional subtitle) and returns its loopback player URI. */
    public URI register(Path videoFile, @Nullable Path subtitleFile, String bridgeName, long generation,
                        String videoId, int part, int startSeconds) throws IOException {
        if (!BilibiliPageScripts.isBridgeName(bridgeName)) {
            throw new IllegalArgumentException("invalid bridge name");
        }
        return register(prepare(videoFile, subtitleFile), bridgeName, generation, videoId, part, startSeconds);
    }

    public boolean isOwnPlayerUrl(@Nullable String location) {
        if (location == null || location.isBlank()) return false;
        int activePort;
        synchronized (lock) {
            if (server == null || port <= 0) return false;
            activePort = port;
        }
        try {
            URI uri = URI.create(location);
            return "http".equalsIgnoreCase(uri.getScheme())
                    && "127.0.0.1".equals(uri.getHost())
                    && uri.getPort() == activePort
                    && uri.getUserInfo() == null
                    && uri.getPath() != null
                    && uri.getPath().startsWith("/" + sessionToken + "/");
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private void ensureStarted() throws IOException {
        if (server != null) return;
        HttpServer created = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        created.createContext("/" + sessionToken + "/", this::handle);
        ThreadPoolExecutor pool = new ThreadPoolExecutor(4, 4, 30L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), runnable -> {
            Thread thread = new Thread(runnable, "CodeMentor LocalMedia");
            thread.setDaemon(true);
            return thread;
        });
        pool.allowCoreThreadTimeOut(true);
        created.setExecutor(pool);
        created.start();
        server = created;
        executor = pool;
        port = created.getAddress().getPort();
    }

    private void handle(HttpExchange exchange) {
        try {
            String method = exchange.getRequestMethod();
            if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
                sendEmpty(exchange, 405);
                return;
            }
            String prefix = "/" + sessionToken + "/";
            String path = exchange.getRequestURI().getPath();
            if (path == null || !path.startsWith(prefix)) {
                sendEmpty(exchange, 403);
                return;
            }
            String rest = path.substring(prefix.length());
            int slash = rest.indexOf('/');
            if (slash <= 0 || slash + 1 >= rest.length()) {
                sendEmpty(exchange, 404);
                return;
            }
            String kind = rest.substring(0, slash);
            String token = rest.substring(slash + 1);
            Entry entry;
            synchronized (lock) {
                entry = entries.get(token);
            }
            if (entry == null) {
                sendEmpty(exchange, 404);
                return;
            }
            switch (kind) {
                case "player" -> servePlayerHtml(exchange, token, entry, "HEAD".equalsIgnoreCase(method));
                case "video" -> serveVideo(exchange, entry.videoFile(), "HEAD".equalsIgnoreCase(method));
                case "subtitle" -> serveSubtitle(exchange, entry.subtitleFile(), "HEAD".equalsIgnoreCase(method));
                default -> sendEmpty(exchange, 404);
            }
        } catch (IOException ignored) {
            // Client aborted mid-stream (normal during video scrubbing or window close).
        } catch (RuntimeException error) {
            LOG.debug("Local media request error", error);
        } finally {
            exchange.close();
        }
    }

    private void servePlayerHtml(HttpExchange exchange, String token, Entry entry, boolean headOnly) throws IOException {
        String videoSrc = "/" + sessionToken + "/video/" + token;
        String subtitleSrc = entry.subtitleFile() != null ? "/" + sessionToken + "/subtitle/" + token : "";
        byte[] body = playerHtml(videoSrc, subtitleSrc, entry).getBytes(StandardCharsets.UTF_8);
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", "text/html; charset=utf-8");
        headers.set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, headOnly ? -1 : body.length);
        if (!headOnly) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        }
    }

    private void serveSubtitle(HttpExchange exchange, @Nullable Path subtitleFile, boolean headOnly) throws IOException {
        if (subtitleFile == null || !Files.isRegularFile(subtitleFile)) {
            sendEmpty(exchange, 404);
            return;
        }
        long modified = Files.getLastModifiedTime(subtitleFile).toMillis();
        CachedSubtitle cached = cachedSubtitle;
        byte[] vtt;
        if (cached != null && cached.file().equals(subtitleFile) && cached.lastModifiedMillis() == modified) {
            vtt = cached.vtt();
        } else {
            vtt = LocalSubtitleParser.toWebVtt(subtitleFile).getBytes(StandardCharsets.UTF_8);
            cachedSubtitle = new CachedSubtitle(subtitleFile, modified, vtt);
        }
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", "text/vtt; charset=utf-8");
        headers.set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, headOnly ? -1 : vtt.length);
        if (!headOnly) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(vtt);
            }
        }
    }

    private void serveVideo(HttpExchange exchange, Path videoFile, boolean headOnly) throws IOException {
        if (!Files.isRegularFile(videoFile)) {
            // Moved, deleted or on a disconnected drive; the player page tells the learner which.
            sendEmpty(exchange, 404);
            return;
        }
        if (!Files.isReadable(videoFile)) {
            sendEmpty(exchange, 403);
            return;
        }
        long total = Files.size(videoFile);
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", contentType(videoFile));
        headers.set("Accept-Ranges", "bytes");
        headers.set("Cache-Control", "no-store");

        String rangeHeader = exchange.getRequestHeaders().getFirst("Range");
        long start = 0;
        long end = total > 0 ? total - 1 : 0;
        boolean partial = false;
        if (rangeHeader != null && !rangeHeader.isBlank()) {
            long[] parsed = parseByteRange(rangeHeader, total);
            if (parsed == null) {
                headers.set("Content-Range", "bytes */" + total);
                exchange.sendResponseHeaders(416, -1);
                return;
            }
            start = parsed[0];
            end = parsed[1];
            partial = true;
        }

        long length = total == 0 ? 0 : (end - start + 1);
        // Open before any header is sent: a file locked or denied at this point becomes a clean 403
        // instead of a connection that dies after a 200/206 promise.
        RandomAccessFile opened = null;
        if (!headOnly && length > 0) {
            try {
                opened = new RandomAccessFile(videoFile.toFile(), "r");
            } catch (IOException denied) {
                headers.remove("Content-Type");
                headers.remove("Accept-Ranges");
                sendEmpty(exchange, 403);
                return;
            }
        }
        // The file is closed even when the client aborts while the headers are being sent (scrubbing).
        try (RandomAccessFile raf = opened) {
            if (partial) {
                headers.set("Content-Range", "bytes " + start + "-" + end + "/" + total);
                exchange.sendResponseHeaders(206, headOnly ? -1 : length);
            } else {
                exchange.sendResponseHeaders(200, headOnly ? -1 : length);
            }
            if (raf == null) return;
            try (OutputStream out = exchange.getResponseBody()) {
                raf.seek(start);
                byte[] buffer = new byte[STREAM_BUFFER_BYTES];
                long remaining = length;
                while (remaining > 0) {
                    int toRead = (int) Math.min(buffer.length, remaining);
                    int read = raf.read(buffer, 0, toRead);
                    if (read < 0) break;
                    out.write(buffer, 0, read);
                    remaining -= read;
                }
            }
        }
    }

    @Nullable
    static long[] parseByteRange(String header, long total) {
        if (total <= 0 || header == null) return null;
        String value = header.strip();
        if (!value.regionMatches(true, 0, "bytes=", 0, 6)) return null;
        String spec = value.substring(6).strip();
        int comma = spec.indexOf(',');
        if (comma >= 0) spec = spec.substring(0, comma).strip();
        int dash = spec.indexOf('-');
        if (dash < 0) return null;
        String left = spec.substring(0, dash).strip();
        String right = spec.substring(dash + 1).strip();
        try {
            if (left.isEmpty()) {
                long suffix = Long.parseLong(right);
                if (suffix <= 0) return null;
                long start = Math.max(0, total - suffix);
                return new long[]{start, total - 1};
            }
            long start = Long.parseLong(left);
            long end = right.isEmpty() ? total - 1 : Math.min(total - 1, Long.parseLong(right));
            if (start < 0 || start >= total || end < start) return null;
            return new long[]{start, end};
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    static String contentType(Path file) {
        String name = file.getFileName() == null ? "" : file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".mp4") || name.endsWith(".m4v")) return "video/mp4";
        if (name.endsWith(".webm")) return "video/webm";
        if (name.endsWith(".mov")) return "video/quicktime";
        if (name.endsWith(".mkv")) return "video/x-matroska";
        if (name.endsWith(".avi")) return "video/x-msvideo";
        if (name.endsWith(".flv")) return "video/x-flv";
        return "application/octet-stream";
    }

    private static String playerHtml(String videoSrc, String subtitleSrc, Entry entry) {
        String track = subtitleSrc.isEmpty() ? "" :
                "<track kind=\"subtitles\" srclang=\"zh\" label=\"字幕\" default src=\"" + subtitleSrc + "\">";
        return """
                <!doctype html>
                <html lang="zh-CN">
                <head>
                  <meta charset="utf-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1">
                  <style>
                    html, body { margin: 0; padding: 0; width: 100%%; height: 100%%; background: #000; overflow: hidden;
                      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "Microsoft YaHei", sans-serif; }
                    #stage { position: relative; width: 100vw; height: 100vh; background: #000; }
                    video { width: 100%%; height: 100%%; display: block; background: #000; outline: none; }
                    #speed-box { position: fixed; top: 10px; right: 12px; z-index: 20; opacity: 0;
                      transition: opacity 0.18s ease; }
                    #stage:hover #speed-box, #speed-box:focus-within { opacity: 1; }
                    #speed { background: rgba(20, 22, 24, 0.84); color: #f1f5f9; border: 1px solid rgba(255,255,255,0.22);
                      border-radius: 999px; padding: 4px 10px; font-size: 12px; cursor: pointer; outline: none;
                      backdrop-filter: blur(6px); }
                    #speed:hover { background: rgba(34, 38, 42, 0.94); border-color: rgba(255,255,255,0.36); }
                    #hud { position: fixed; top: 14px; left: 50%%; transform: translateX(-50%%); z-index: 25;
                      background: rgba(18, 20, 22, 0.82); color: #f8fafc; border: 1px solid rgba(255,255,255,0.16);
                      border-radius: 999px; padding: 4px 12px; font-size: 12px; pointer-events: none;
                      opacity: 0; transition: opacity 0.16s ease; }
                    #hud.show { opacity: 1; }
                    #err { display: none; position: fixed; inset: 0; z-index: 30; background: rgba(0,0,0,0.88);
                      color: #e5e5e5; align-items: center; justify-content: center; text-align: center; padding: 24px; }
                    #err p { max-width: 420px; line-height: 1.6; font-size: 14px; }
                  </style>
                </head>
                <body>
                  <div id="stage">
                    <video id="cm-video" controls autoplay playsinline preload="metadata" src="%s">%s</video>
                    <div id="hud"></div>
                    <div id="speed-box">
                      <select id="speed" title="播放倍速">
                        <option value="0.75">0.75x</option>
                        <option value="1" selected>1.0x</option>
                        <option value="1.25">1.25x</option>
                        <option value="1.5">1.5x</option>
                        <option value="2">2.0x</option>
                      </select>
                    </div>
                    <div id="err"><p id="err-text">该视频格式或编码暂不支持内置播放。<br>请点击右上角「更多 → 用系统默认播放器打开」。</p></div>
                  </div>
                  <script>
                    (function () {
                      var v = document.getElementById('cm-video');
                      var speed = document.getElementById('speed');
                      var hud = document.getElementById('hud');
                      var err = document.getElementById('err');
                      var g = %d, fn = '%s', videoId = '%s', part = %d, startSec = %d;
                      var seekedInitial = false, hudTimer = null, idleTicks = 0, lastSec = -1, lastPaused = null;
                      function flash(msg) {
                        hud.textContent = msg;
                        hud.classList.add('show');
                        clearTimeout(hudTimer);
                        hudTimer = setTimeout(function () { hud.classList.remove('show'); }, 900);
                      }
                      try {
                        var savedRate = localStorage.getItem('codementor_local_rate');
                        if (savedRate && ['0.75','1','1.25','1.5','2'].indexOf(savedRate) >= 0) {
                          speed.value = savedRate;
                          v.playbackRate = Number(savedRate);
                        }
                      } catch (e) {}
                      speed.addEventListener('change', function () {
                        v.playbackRate = Number(speed.value) || 1;
                        try { localStorage.setItem('codementor_local_rate', speed.value); } catch (e) {}
                        flash('倍速 ' + speed.value + 'x');
                      });
                      v.addEventListener('loadedmetadata', function () {
                        if (!seekedInitial && startSec > 0 && isFinite(v.duration) && v.duration > 1) {
                          seekedInitial = true;
                          v.currentTime = Math.min(startSec, Math.max(0, v.duration - 1));
                        }
                        v.playbackRate = Number(speed.value) || 1;
                      });
                      var problemShown = false;
                      function showProblem(kind) {
                        if (problemShown) return;
                        problemShown = true;
                        var text = document.getElementById('err-text');
                        if (kind === 'missing') {
                          text.textContent = '找不到这个视频文件：它可能已被移动、删除，或所在磁盘已断开。'
                              + '恢复文件后，在 IDEA「跟课助手」中刷新本地课程再播放。';
                        } else if (kind === 'unreadable') {
                          text.textContent = '没有权限读取这个视频文件，或它正被其他程序独占。请检查文件权限后重试。';
                        }
                        err.style.display = 'flex';
                        try {
                          if (typeof window[fn] === 'function') window[fn](g, kind, -1, -1, videoId, part);
                        } catch (e) {}
                      }
                      v.addEventListener('error', function () {
                        // A 404 or 403 also surfaces as a media error; ask the server which it was.
                        fetch(v.currentSrc || v.src, { method: 'HEAD', cache: 'no-store' })
                          .then(function (r) {
                            showProblem(r.status === 404 ? 'missing' : r.status === 403 ? 'unreadable' : 'unsupported');
                          })
                          .catch(function () { showProblem('unsupported'); });
                      });
                      function report(force) {
                        try {
                          if (typeof window[fn] !== 'function') return;
                          var t = Number(v.currentTime), d = Number(v.duration);
                          if (!(t >= 0) || !isFinite(t)) return;
                          var sec = Math.floor(t), paused = !!v.paused;
                          if (!force && paused && lastPaused === true && sec === lastSec && ++idleTicks < 3) return;
                          idleTicks = 0; lastSec = sec; lastPaused = paused;
                          window[fn](g, paused ? 'paused' : 'playing', t, isFinite(d) ? d : -1, videoId, part);
                        } catch (e) {}
                      }
                      v.addEventListener('play', function () { report(true); });
                      v.addEventListener('pause', function () { if (v.readyState >= 2) report(true); });
                      v.addEventListener('seeked', function () { report(true); });
                      setInterval(function () { report(false); }, 1000);
                      document.addEventListener('keydown', function (e) {
                        if (e.target && (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA' || e.target.tagName === 'SELECT')) return;
                        if (e.code === 'Space') { e.preventDefault(); if (v.paused) { v.play(); flash('播放'); } else { v.pause(); flash('暂停'); } }
                        else if (e.code === 'ArrowLeft') { e.preventDefault(); v.currentTime = Math.max(0, v.currentTime - 5); flash('后退 5 秒'); }
                        else if (e.code === 'ArrowRight') { e.preventDefault(); v.currentTime = Math.min(isFinite(v.duration) ? v.duration : v.currentTime + 5, v.currentTime + 5); flash('前进 5 秒'); }
                      });
                    })();
                  </script>
                </body>
                </html>
                """.formatted(videoSrc, track, entry.generation(), entry.bridgeName(), entry.videoId(),
                entry.part(), entry.startSeconds());
    }

    private static void sendEmpty(HttpExchange exchange, int code) throws IOException {
        exchange.sendResponseHeaders(code, -1);
    }

    private static String randomToken(int length) {
        String alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) sb.append(alphabet.charAt(RANDOM.nextInt(alphabet.length())));
        return sb.toString();
    }

    /** Releases cached subtitle bytes when local playback closes. */
    void clearCachedSubtitle() {
        cachedSubtitle = null;
    }

    @Override
    public void dispose() {
        HttpServer toStop;
        ExecutorService pool;
        synchronized (lock) {
            disposed = true;
            toStop = server;
            pool = executor;
            server = null;
            executor = null;
            port = 0;
            entries.clear();
            cachedSubtitle = null;
        }
        if (toStop != null) toStop.stop(0);
        if (pool != null) pool.shutdownNow();
    }
}
