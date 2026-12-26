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
            "html." + ROOT_CLASS + ", html." + ROOT_CLASS + " body { overflow: hidden !important; background: #000 !important;",
            "  margin: 0 !important; padding: 0 !important; min-width: 0 !important; min-height: 0 !important; }",
            "html." + ROOT_CLASS + " #biliMainHeader, html." + ROOT_CLASS + " .bili-header,",
            "html." + ROOT_CLASS + " .fixed-header, html." + ROOT_CLASS + " .right-container,",
            "html." + ROOT_CLASS + " #reco_list, html." + ROOT_CLASS + " .recommend-list-v1,",
            "html." + ROOT_CLASS + " #commentapp, html." + ROOT_CLASS + " #comment,",
            "html." + ROOT_CLASS + " .comment-container, html." + ROOT_CLASS + " .video-info-container,",
            "html." + ROOT_CLASS + " .video-toolbar-container, html." + ROOT_CLASS + " .fixed-sidenav-storage,",
            "html." + ROOT_CLASS + " .float-nav-exp, html." + ROOT_CLASS + " .bili-footer,",
            "html." + ROOT_CLASS + " .bpx-player-sending-area, html." + ROOT_CLASS + " .bpx-player-sending-bar,",
            "html." + ROOT_CLASS + " .bpx-player-mini-warp, html." + ROOT_CLASS + " .mini-player,",
            "html." + ROOT_CLASS + " .ad-report, html." + ROOT_CLASS + " .activity-m-v1,",
            "html." + ROOT_CLASS + " .pop-live-small-mode, html." + ROOT_CLASS + " .vcd { display: none !important; }",
            "html." + ROOT_CLASS + " [" + PLAYER_MARK + "] { position: fixed !important; inset: 0 !important;",
            "  top: 0 !important; left: 0 !important; right: 0 !important; bottom: 0 !important;",
            "  width: 100vw !important; height: 100vh !important; min-width: 0 !important; min-height: 0 !important;",
            "  max-width: none !important; max-height: none !important; margin: 0 !important; padding: 0 !important;",
            "  transform: none !important; z-index: 9999 !important; background: #000 !important; }",
            "html." + ROOT_CLASS + " [" + PLAYER_MARK + "] .bpx-player-container,",
            "html." + ROOT_CLASS + " [" + PLAYER_MARK + "] .bpx-player-primary-area,",
            "html." + ROOT_CLASS + " [" + PLAYER_MARK + "] .bpx-player-video-area,",
            "html." + ROOT_CLASS + " [" + PLAYER_MARK + "] .bpx-player-video-wrap { width: 100% !important;",
            "  height: 100% !important; min-width: 0 !important; min-height: 0 !important;",
            "  max-width: none !important; max-height: none !important; margin: 0 !important; padding: 0 !important;",
            "  left: 0 !important; top: 0 !important; transform: none !important; }",
            "html." + ROOT_CLASS + " [" + PLAYER_MARK + "] .bpx-player-video-wrap video,",
            "html." + ROOT_CLASS + " [" + PLAYER_MARK + "] .bpx-player-video-wrap bwp-video { width: 100% !important;",
            "  height: 100% !important; max-width: none !important; max-height: none !important;",
            "  margin: 0 !important; padding: 0 !important; object-fit: contain !important; }");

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
                  var lastSec = -1, lastPaused = null, lastVid = '', lastPart = -1, idleTicks = 0;
                  function read(force) {
                    try {
                      if (typeof window[fn] !== 'function') return;
                      var p = window.player, v = document.querySelector('video, bwp-video');
                      if (v && !v.isConnected) v = null;
                      var t = NaN, d = NaN, paused = null;
                      if (p && typeof p.getCurrentTime === 'function') t = Number(p.getCurrentTime());
                      if (p && typeof p.getDuration === 'function') d = Number(p.getDuration());
                      if (v) paused = !!v.paused;
                      else if (p && typeof p.isPaused === 'function') paused = !!p.isPaused();
                      if (!(t >= 0) && v) t = Number(v.currentTime);
                      if (!(d > 0) && v) d = Number(v.duration);
                      if (!(t >= 0) || !isFinite(t) || paused === null) return;
                      var m = location.pathname.match(/\\/video\\/(BV[0-9A-Za-z]{10})/);
                      var vid = m ? m[1] : '';
                      var part = Number(new URLSearchParams(location.search).get('p') || '1');
                      var safePart = isFinite(part) ? part : 1;
                      var sec = Math.floor(t);
                      if (!force && paused && lastPaused === true && sec === lastSec && vid === lastVid && safePart === lastPart && ++idleTicks < 5) return;
                      idleTicks = 0; lastSec = sec; lastPaused = paused; lastVid = vid; lastPart = safePart;
                      window[fn](g, paused ? 'paused' : 'playing', t, isFinite(d) ? d : -1, vid, safePart);
                    } catch (e) {}
                  }
                  function onPause(e) {
                    var tag = e.target && e.target.tagName;
                    if ((tag === 'VIDEO' || tag === 'BWP-VIDEO') && e.target.readyState >= 2) read(true);
                  }
                  document.addEventListener('pause', onPause, true);
                  window.__codementorReporter = { g: g, timer: setInterval(function () { read(false); }, 1000), onPause: onPause };
                  read(true);
                })();
                """.formatted(generation, bridge);
    }

    /**
     * Applies clean mode only after positively identifying a visible player container that holds media.
     * Otherwise nothing changes and the page stays fully usable. Retries while the SPA renders and
     * re-verifies native web-fullscreen and layout sizing after episode switches or metadata load.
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
                  var old = window.__codementorClean;
                  if (old && typeof old.stop === 'function') old.stop();
                  var stopped = false, tries = 0, webTries = 0, lastWebClick = 0;
                  var timers = [];
                  function later(fn, ms) {
                    if (stopped) return;
                    var id = setTimeout(function () { if (!stopped) fn(); }, ms);
                    timers.push(id);
                  }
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
                  function nudgeResize() {
                    try {
                      if (window.scrollX || window.scrollY) window.scrollTo(0, 0);
                      window.dispatchEvent(new Event('resize'));
                    } catch (e) {}
                  }
                  function markPlayer(el) {
                    var marked = document.querySelectorAll('[%s]');
                    for (var i = 0; i < marked.length; i++) {
                      if (marked[i] !== el) marked[i].removeAttribute('%s');
                    }
                    el.setAttribute('%s', '');
                  }
                  function ensureWebFull(el) {
                    var bpx = el.matches && el.matches('.bpx-player-container') ? el : el.querySelector('.bpx-player-container');
                    if (!bpx) return true;
                    if (bpx.getAttribute('data-screen') === 'web') {
                      bpx.setAttribute('data-codementor-webfull', '1');
                      return true;
                    }
                    var now = Date.now();
                    if (now - lastWebClick >= 400) {
                      var webBtn = bpx.querySelector('.bpx-player-ctrl-web');
                      if (webBtn) {
                        lastWebClick = now;
                        bpx.setAttribute('data-codementor-webfull', '1');
                        webBtn.click();
                      }
                    }
                    return bpx.getAttribute('data-screen') === 'web';
                  }
                  function settle() {
                    if (stopped || !document.getElementById('%s')) return;
                    var el = document.querySelector('[%s]');
                    if (!el || !el.isConnected || !el.querySelector('video, bwp-video')) {
                      el = find();
                      if (el) markPlayer(el);
                    }
                    if (!el) return;
                    document.documentElement.classList.add('%s');
                    var webOk = ensureWebFull(el);
                    nudgeResize();
                    if (!webOk && ++webTries < 16) later(settle, 300);
                  }
                  function onMediaReady(e) {
                    var tag = e.target && e.target.tagName;
                    if (tag === 'VIDEO' || tag === 'BWP-VIDEO') {
                      settle();
                      later(nudgeResize, 200);
                    }
                  }
                  var controller = {
                    stop: function () {
                      stopped = true;
                      for (var i = 0; i < timers.length; i++) clearTimeout(timers[i]);
                      timers.length = 0;
                      document.removeEventListener('loadedmetadata', onMediaReady, true);
                    }
                  };
                  window.__codementorClean = controller;
                  document.addEventListener('loadedmetadata', onMediaReady, true);
                  function attempt() {
                    try {
                      if (stopped) return;
                      var el = find();
                      if (!el) {
                        if (++tries < 60) { later(attempt, 150); return; }
                        controller.stop();
                        %s
                        return;
                      }
                      markPlayer(el);
                      if (!document.getElementById('%s')) {
                        var style = document.createElement('style');
                        style.id = '%s';
                        style.textContent = %s;
                        (document.head || document.documentElement).appendChild(style);
                      }
                      document.documentElement.classList.add('%s');
                      webTries = 0;
                      settle();
                      later(settle, 250);
                      later(settle, 750);
                      later(nudgeResize, 1500);
                      %s
                    } catch (e) { controller.stop(); %s }
                  }
                  attempt();
                })();
                """.formatted(selectors, PLAYER_MARK, PLAYER_MARK, PLAYER_MARK, STYLE_ID, PLAYER_MARK, ROOT_CLASS,
                report(bridge, generation, "clean-unavailable"), STYLE_ID, STYLE_ID, jsString(CLEAN_CSS),
                ROOT_CLASS, report(bridge, generation, "clean-on"), report(bridge, generation, "clean-unavailable"));
    }

    /** Removes everything {@link #applyClean} added, without reloading the page. */
    public static String removeClean(String bridgeName, long generation) {
        String bridge = bridge(bridgeName);
        return """
                (function () {
                  try {
                    var old = window.__codementorClean;
                    if (old && typeof old.stop === 'function') old.stop();
                    window.__codementorClean = null;
                    var webMarked = document.querySelectorAll('[data-codementor-webfull]');
                    for (var j = 0; j < webMarked.length; j++) {
                      if (webMarked[j].getAttribute('data-screen') === 'web') {
                        var exitBtn = webMarked[j].querySelector('.bpx-player-ctrl-web');
                        if (exitBtn) exitBtn.click();
                      }
                      webMarked[j].removeAttribute('data-codementor-webfull');
                    }
                    var style = document.getElementById('%s');
                    if (style) style.remove();
                    document.documentElement.classList.remove('%s');
                    var marked = document.querySelectorAll('[%s]');
                    for (var i = 0; i < marked.length; i++) marked[i].removeAttribute('%s');
                    window.dispatchEvent(new Event('resize'));
                  } catch (e) {}
                  %s
                })();
                """.formatted(STYLE_ID, ROOT_CLASS, PLAYER_MARK, PLAYER_MARK, report(bridge, generation, "clean-off"));
    }

    /** Nudges Bilibili's player layout engine after the floating shell or notes drawer resizes. */
    public static String notifyResize() {
        return "(function () { try { if (window.scrollX || window.scrollY) window.scrollTo(0, 0); window.dispatchEvent(new Event('resize')); } catch (e) {} })();";
    }

    public static String togglePlay() {
        return media("""
                var ctrl = document.querySelector('.bpx-player-ctrl-play');
                if (ctrl) { ctrl.click(); return; }
                var paused = v ? !!v.paused : (p && typeof p.isPaused === 'function' ? !!p.isPaused() : null);
                if (paused === null) return;
                if (paused) { if (v) v.play(); else if (p && typeof p.play === 'function') p.play(); }
                else { if (v) v.pause(); else if (p && typeof p.pause === 'function') p.pause(); }
                """);
    }

    public static String pause() {
        return media("""
                var paused = v ? !!v.paused : (p && typeof p.isPaused === 'function' ? !!p.isPaused() : true);
                if (paused) return;
                var ctrl = document.querySelector('.bpx-player-ctrl-play');
                if (ctrl) { ctrl.click(); return; }
                if (v) v.pause(); else if (p && typeof p.pause === 'function') p.pause();
                """);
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
