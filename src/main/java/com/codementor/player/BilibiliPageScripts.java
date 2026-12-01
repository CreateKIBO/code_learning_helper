package com.codementor.player;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Scripts injected into the Bilibili watch page. Only integers and a generated bridge name are
 * interpolated; no page text, URL or user input ever becomes script source.
 *
 * <p>Media access probes {@code window.player} methods first and falls back to the first
 * {@code video, bwp-video} element; every method is feature-detected and a missing or detached player
 * makes the script do nothing.
 */
public final class BilibiliPageScripts {
    public static final String STYLE_ID = "codementor-clean-style";
    public static final String ROOT_CLASS = "codementor-clean";
    public static final String PLAYER_MARK = "data-codementor-player";
    private static final Pattern BRIDGE_NAME = Pattern.compile("__codementor_[A-Za-z0-9]{8,40}");

    /** Candidate player containers, most specific first. A match must contain a media element. */
    static final String[] CONTAINERS = {"#bilibili-player", ".bpx-player-container", "#playerWrap", ".player-wrap"};

    static final String CLEAN_CSS = String.join("\n",
            "html." + ROOT_CLASS + ", html." + ROOT_CLASS + " body { overflow: hidden !important; }",
            "html." + ROOT_CLASS + " #biliMainHeader, html." + ROOT_CLASS + " .bili-header,",
            "html." + ROOT_CLASS + " .fixed-header, html." + ROOT_CLASS + " .right-container,",
            "html." + ROOT_CLASS + " #reco_list, html." + ROOT_CLASS + " .recommend-list-v1,",
            "html." + ROOT_CLASS + " #commentapp, html." + ROOT_CLASS + " #comment,",
            "html." + ROOT_CLASS + " .comment-container, html." + ROOT_CLASS + " .video-info-container,",
            "html." + ROOT_CLASS + " .video-toolbar-container, html." + ROOT_CLASS + " .fixed-sidenav-storage,",
            "html." + ROOT_CLASS + " .float-nav-exp, html." + ROOT_CLASS + " .bili-footer { display: none !important; }",
            "html." + ROOT_CLASS + " [" + PLAYER_MARK + "] { position: fixed !important; inset: 0 !important;",
            "  width: 100vw !important; height: 100vh !important; max-width: none !important;",
            "  margin: 0 !important; z-index: 999 !important; }");

    private BilibiliPageScripts() {}

    public static boolean isBridgeName(String name) {
        return name != null && BRIDGE_NAME.matcher(name).matches();
    }

    private static String bridge(String name) {
        if (!isBridgeName(name)) throw new IllegalArgumentException("invalid bridge name");
        return name;
    }

    private static String report(String bridge, long generation, String kind) {
        return "if (typeof window['" + bridge + "'] === 'function') window['" + bridge + "'](" + generation
                + ", '" + kind + "', -1, -1, '', 0);";
    }

    /** Reports playback once per second and on pause. Replaces any reporter from an older session. */
    public static String progressReporter(String bridgeName, long generation) {
        String bridge = bridge(bridgeName);
        return """
                (function () {
                  var g = %d, fn = '%s';
                  var old = window.__codementorReporter;
                  if (old && old.g === g) return;
                  if (old) { clearInterval(old.timer); document.removeEventListener('pause', old.onPause, true); }
                  function read() {
                    try {
                      if (typeof window[fn] !== 'function') return;
                      var p = window.player, v = document.querySelector('video, bwp-video');
                      if (v && !v.isConnected) v = null;
                      var t = NaN, d = NaN, paused = null;
                      if (p && typeof p.getCurrentTime === 'function') t = Number(p.getCurrentTime());
                      if (p && typeof p.getDuration === 'function') d = Number(p.getDuration());
                      if (p && typeof p.isPaused === 'function') paused = !!p.isPaused();
                      if (!(t >= 0) && v) t = Number(v.currentTime);
                      if (!(d > 0) && v) d = Number(v.duration);
                      if (paused === null && v) paused = !!v.paused;
                      if (!(t >= 0) || !isFinite(t) || paused === null) return;
                      var m = location.pathname.match(/\\/video\\/(BV[0-9A-Za-z]{10})/);
                      var part = Number(new URLSearchParams(location.search).get('p') || '1');
                      window[fn](g, paused ? 'paused' : 'playing', t, isFinite(d) ? d : -1,
                                 m ? m[1] : '', isFinite(part) ? part : 1);
                    } catch (e) {}
                  }
                  function onPause(e) {
                    var tag = e.target && e.target.tagName;
                    if (tag === 'VIDEO' || tag === 'BWP-VIDEO') read();
                  }
                  document.addEventListener('pause', onPause, true);
                  window.__codementorReporter = { g: g, timer: setInterval(read, 1000), onPause: onPause };
                  read();
                })();
                """.formatted(generation, bridge);
    }

    /**
     * Applies clean mode only after positively identifying a visible player container that holds media.
     * Otherwise nothing changes and the page stays fully usable. Retries while the SPA renders.
     */
    public static String applyClean(String bridgeName, long generation) {
        String bridge = bridge(bridgeName);
        StringBuilder selectors = new StringBuilder();
        for (String selector : CONTAINERS) {
            if (!selectors.isEmpty()) selectors.append(", ");
            selectors.append('\'').append(selector).append('\'');
        }
        return """
                (function () {
                  var tries = 0;
                  function find() {
                    var list = [%s];
                    for (var i = 0; i < list.length; i++) {
                      var el = document.querySelector(list[i]);
                      if (!el || !el.querySelector('video, bwp-video')) continue;
                      var box = el.getBoundingClientRect();
                      if (box.width > 0 && box.height > 0) return el;
                    }
                    return null;
                  }
                  function attempt() {
                    try {
                      if (document.getElementById('%s')) { %s return; }
                      var el = find();
                      if (!el) {
                        if (++tries < 20) { setTimeout(attempt, 500); return; }
                        %s
                        return;
                      }
                      el.setAttribute('%s', '');
                      var style = document.createElement('style');
                      style.id = '%s';
                      style.textContent = %s;
                      (document.head || document.documentElement).appendChild(style);
                      document.documentElement.classList.add('%s');
                      %s
                    } catch (e) { %s }
                  }
                  attempt();
                })();
                """.formatted(selectors, STYLE_ID, report(bridge, generation, "clean-on"),
                report(bridge, generation, "clean-unavailable"), PLAYER_MARK, STYLE_ID, jsString(CLEAN_CSS),
                ROOT_CLASS, report(bridge, generation, "clean-on"), report(bridge, generation, "clean-unavailable"));
    }

    /** Removes everything {@link #applyClean} added, without reloading the page. */
    public static String removeClean(String bridgeName, long generation) {
        String bridge = bridge(bridgeName);
        return """
                (function () {
                  try {
                    var style = document.getElementById('%s');
                    if (style) style.remove();
                    document.documentElement.classList.remove('%s');
                    var marked = document.querySelectorAll('[%s]');
                    for (var i = 0; i < marked.length; i++) marked[i].removeAttribute('%s');
                  } catch (e) {}
                  %s
                })();
                """.formatted(STYLE_ID, ROOT_CLASS, PLAYER_MARK, PLAYER_MARK, report(bridge, generation, "clean-off"));
    }

    public static String togglePlay() {
        return media("""
                var paused = p && typeof p.isPaused === 'function' ? !!p.isPaused() : (v ? !!v.paused : null);
                if (paused === null) return;
                if (paused) { if (p && typeof p.play === 'function') p.play(); else if (v) v.play(); }
                else { if (p && typeof p.pause === 'function') p.pause(); else if (v) v.pause(); }
                """);
    }

    public static String pause() {
        return media("if (p && typeof p.pause === 'function') p.pause(); else if (v) v.pause();");
    }

    public static String seekBy(int deltaSeconds) {
        return media("""
                var t = p && typeof p.getCurrentTime === 'function' ? Number(p.getCurrentTime()) : (v ? Number(v.currentTime) : NaN);
                if (!isFinite(t)) return;
                var target = Math.max(0, t + (%d));
                if (p && typeof p.seek === 'function') p.seek(target); else if (v) v.currentTime = target;
                """.formatted(deltaSeconds));
    }

    /** Seeks the loaded lesson in place and resumes playback. */
    public static String seekTo(int seconds) {
        if (seconds < 0) throw new IllegalArgumentException("negative seek");
        return media("""
                var target = %d;
                if (p && typeof p.seek === 'function') p.seek(target); else if (v) v.currentTime = target;
                if (p && typeof p.play === 'function') p.play(); else if (v) v.play();
                """.formatted(seconds));
    }

    private static String media(String body) {
        return "(function () { try {\n"
                + "  var p = window.player, v = document.querySelector('video, bwp-video');\n"
                + "  if (v && !v.isConnected) v = null;\n"
                + "  if (!p && !v) return;\n"
                + body
                + "} catch (e) {} })();";
    }

    static String jsString(String text) {
        StringBuilder result = new StringBuilder("'");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '\\' -> result.append("\\\\");
                case '\'' -> result.append("\\'");
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '<' -> result.append("\\x3c");
                default -> {
                    if (c < 0x20 || c == 0x2028 || c == 0x2029) result.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else result.append(c);
                }
            }
        }
        return result.append('\'').toString();
    }
}
