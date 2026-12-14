package ai.arena.app

/**
 * JavaScript injected into every arena.ai document before the site's own scripts run.
 *
 * It is the only thing the app adds to the page: it never changes layout or styling.
 * It observes the page (scroll, URL, theme) and talks to [Bridge] over the WebView
 * message channel so the host can remember the session and colour the system bars.
 */
object InjectedScripts {

    const val DOCUMENT_START: String = """
(function () {
  'use strict';
  try { if (window.top !== window) return; } catch (e) { return; }

  var W = window;
  if (W.__arena && W.__arena.__v === 1) {
    try { W.__arena.reportAll(); } catch (e) {}
    return;
  }

  var VERSION = 1;
  var SCROLL_THROTTLE_MS = 220;
  var THEME_THROTTLE_MS = 250;
  var URL_POLL_MS = 1200;
  var RESTORE_TIMEOUT_MS = 4200;
  var PERSIST_SESSION_STORAGE = true;

  var scrollTimer = 0;
  var themeTimer = 0;
  var lastScrollSignature = '';
  var lastThemeSignature = '';
  var lastUrl = location.href;
  var restoreToken = 0;
  var userInteracted = false;

  // ---------------------------------------------------------------- session persistence
  // Android throws away sessionStorage when it reclaims the WebView renderer after the app sits
  // in the background for a long time. SPAs like arena.ai may keep an auth/session token there,
  // so a still-valid cookie session gets "lost" and the user is asked to log in again. Mirror
  // sessionStorage into localStorage (which survives the process) and restore it on a fresh
  // document, so returning to the app keeps the user signed in.
  if (PERSIST_SESSION_STORAGE) {
    try {
      var SS_PREFIX = '__arena_ss__:';
      var SS_INDEX = '__arena_ss_index__';
      var ss = W.sessionStorage;
      var ls = W.localStorage;

      var clearMirror = function () {
        try {
          var raw = ls.getItem(SS_INDEX);
          if (raw) {
            var keys = JSON.parse(raw) || [];
            for (var i = 0; i < keys.length; i++) {
              try { ls.removeItem(SS_PREFIX + keys[i]); } catch (e) {}
            }
          }
          ls.removeItem(SS_INDEX);
        } catch (e) {}
      };

      var saveSession = function () {
        try {
          if (!ss.length) { clearMirror(); return; }
          var keys = [];
          for (var i = 0; i < ss.length; i++) {
            var k = ss.key(i);
            keys.push(k);
            try { ls.setItem(SS_PREFIX + k, ss.getItem(k)); } catch (e) {}
          }
          ls.setItem(SS_INDEX, JSON.stringify(keys));
        } catch (e) {}
      };

      var restoreSession = function () {
        try {
          if (ss.length) return; // the site already populated it; leave it alone
          var raw = ls.getItem(SS_INDEX);
          if (!raw) return;
          var keys = JSON.parse(raw) || [];
          for (var i = 0; i < keys.length; i++) {
            var k = keys[i];
            var v = ls.getItem(SS_PREFIX + k);
            if (v != null) { try { ss.setItem(k, v); } catch (e) {} }
          }
        } catch (e) {}
      };

      restoreSession();
      W.addEventListener('pagehide', saveSession);
      W.addEventListener('visibilitychange', function () {
        if (document.visibilityState === 'hidden') saveSession();
      });
      W.setInterval(saveSession, 4000);
    } catch (e) {}
  }

  function bridgeTarget() {
    try {
      if (W.ArenaHost && typeof W.ArenaHost.postMessage === 'function') return W.ArenaHost;
      if (W.ArenaNative && typeof W.ArenaNative.postMessage === 'function') return W.ArenaNative;
    } catch (e) {}
    return null;
  }

  function post(payload) {
    var target = bridgeTarget();
    if (!target) return;
    payload.v = VERSION;
    var json;
    try { json = JSON.stringify(payload); } catch (e) { return; }
    try { target.postMessage(json); } catch (e) {}
  }

  function query(selector) {
    try { return document.querySelector(selector); } catch (e) { return null; }
  }

  function cssEscape(value) {
    var text = String(value);
    var out = '';
    for (var i = 0; i < text.length; i++) {
      var ch = text.charAt(i);
      out += /[a-zA-Z0-9_-]/.test(ch) ? ch : '\\' + ch;
    }
    return out;
  }

  function selectorPath(el) {
    if (!el || el.nodeType !== 1) return '';
    if (el === document.documentElement) return 'html';
    if (el === document.body) return 'body';
    var parts = [];
    var node = el;
    var depth = 0;
    while (node && node.nodeType === 1 && node !== document.body && depth < 6) {
      var parent = node.parentElement;
      if (!parent) break;
      var index = 1;
      var sibling = node;
      while ((sibling = sibling.previousElementSibling)) {
        if (sibling.tagName === node.tagName) index++;
      }
      var id = node.id ? '#' + cssEscape(node.id) : '';
      parts.unshift(node.tagName.toLowerCase() + id + ':nth-of-type(' + index + ')');
      node = parent;
      depth++;
    }
    if (!parts.length) return '';
    return parts.join(' > ');
  }

  function scrollerRatio(el) {
    var range = Math.max(0, el.scrollHeight - el.clientHeight);
    return range > 0 ? Math.min(1, el.scrollTop / range) : 0;
  }

  function collectScrollers() {
    var found = [];
    var docEl = document.scrollingElement || document.documentElement;
    if (docEl && docEl.scrollTop > 0) {
      found.push({ sel: '', top: docEl.scrollTop, ratio: scrollerRatio(docEl) });
    }
    var nodes = document.querySelectorAll('div,main,section,article,ul,ol,[role="log"]');
    var limit = Math.min(nodes.length, 4000);
    for (var i = 0; i < limit; i++) {
      var el = nodes[i];
      if (el.scrollTop <= 0 || el.clientHeight <= 0) continue;
      if (el.scrollHeight - el.clientHeight < 8) continue;
      var selector = selectorPath(el);
      if (!selector) continue;
      found.push({ sel: selector, top: el.scrollTop, ratio: scrollerRatio(el) });
    }
    found.sort(function (a, b) { return b.top - a.top; });
    return found.slice(0, 2);
  }

  function currentY() {
    if (typeof W.pageYOffset === 'number') return W.pageYOffset;
    var docEl = document.scrollingElement || document.documentElement;
    return docEl ? docEl.scrollTop : 0;
  }

  function reportScroll(force, urlOverride) {
    var url = urlOverride || location.href;
    var y = Math.round(currentY() || 0);
    var x = Math.round(W.pageXOffset || 0);
    var scrollers = collectScrollers();
    var signature = url + '|' + y + '|' + x + '|' + scrollers.length + '|' +
      (scrollers.length ? Math.round(scrollers[0].top) : 0);
    if (!force && signature === lastScrollSignature) return;
    lastScrollSignature = signature;
    post({ type: 'scroll', url: url, y: y, x: x, scrollers: scrollers });
  }

  function themeColorFromMeta() {
    var metas = document.querySelectorAll('meta[name="theme-color"]');
    if (!metas.length) return '';
    var dark = false;
    try { dark = W.matchMedia('(prefers-color-scheme: dark)').matches; } catch (e) {}
    var fallback = '';
    for (var i = 0; i < metas.length; i++) {
      var media = (metas[i].getAttribute('media') || '').toLowerCase();
      var content = (metas[i].getAttribute('content') || '').trim();
      if (!content) continue;
      if (!media) { if (!fallback) fallback = content; continue; }
      if (media.indexOf('dark') !== -1 && dark) return content;
      if (media.indexOf('light') !== -1 && !dark) return content;
    }
    return fallback;
  }

  function reportTheme() {
    if (!document.body) return;
    var scheme = 'light';
    try { scheme = W.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'; } catch (e) {}
    var bg = '';
    try {
      bg = getComputedStyle(document.body).backgroundColor || '';
      if (!bg) bg = getComputedStyle(document.documentElement).backgroundColor || '';
    } catch (e) {}
    var themeColor = '';
    try { themeColor = themeColorFromMeta(); } catch (e) {}
    var payload = { type: 'theme', scheme: scheme, bg: bg, themeColor: themeColor };
    var signature = JSON.stringify(payload);
    if (signature === lastThemeSignature) return;
    lastThemeSignature = signature;
    post(payload);
  }

  function reportUrl() {
    post({ type: 'url', url: location.href });
  }

  function onUrlMaybeChanged() {
    var now = location.href;
    if (now === lastUrl) return;
    var previous = lastUrl;
    lastUrl = now;
    reportScroll(true, previous);
    reportUrl();
  }

  function largestScroller() {
    var best = null;
    var bestRange = 0;
    var nodes = document.querySelectorAll('div,main,section,article,ul,ol');
    var limit = Math.min(nodes.length, 4000);
    for (var i = 0; i < limit; i++) {
      var el = nodes[i];
      if (el.clientHeight <= 0) continue;
      var range = el.scrollHeight - el.clientHeight;
      if (range <= bestRange || range < 8) continue;
      var overflowY = '';
      try { overflowY = getComputedStyle(el).overflowY; } catch (e) { continue; }
      if (overflowY !== 'auto' && overflowY !== 'scroll' && overflowY !== 'overlay') continue;
      best = el;
      bestRange = range;
    }
    return best;
  }

  function restorePosition(data) {
    if (!data || typeof data !== 'object') return;
    userInteracted = false;
    var token = ++restoreToken;
    var deadline = Date.now() + RESTORE_TIMEOUT_MS;
    var targets = data.s || data.scrollers || [];

    function attempt() {
      if (token !== restoreToken || userInteracted) return;
      var pending = false;

      var docEl = document.scrollingElement || document.documentElement;
      var wantY = Math.max(0, Math.round(data.y || 0));
      if (wantY > 2) {
        var rangeY = Math.max(0, (docEl ? docEl.scrollHeight : 0) - W.innerHeight);
        if (rangeY + 4 >= wantY) {
          W.scrollTo(Math.max(0, Math.round(data.x || 0)), wantY);
        } else {
          if (rangeY > 0) W.scrollTo(0, rangeY);
          pending = true;
        }
      }

      for (var i = 0; i < targets.length; i++) {
        var target = targets[i];
        if (!target) continue;
        var el = target.sel ? query(target.sel) : null;
        if (!el && i === 0) el = largestScroller();
        if (!el || el.nodeType !== 1) { pending = true; continue; }
        var range = Math.max(0, el.scrollHeight - el.clientHeight);
        var wantTop = Math.max(0, Math.round(target.top || 0));
        if (range + 4 >= wantTop) {
          el.scrollTop = wantTop;
        } else {
          if (range > 0 && target.ratio) el.scrollTop = Math.round(target.ratio * range);
          pending = true;
        }
      }

      if (pending && Date.now() < deadline) W.setTimeout(attempt, 160);
    }

    W.setTimeout(attempt, 0);
  }

  function markInteraction(event) {
    if (event && event.isTrusted === false) return;
    userInteracted = true;
    restoreToken++;
  }

  W.__arena = {
    __v: VERSION,
    restore: restorePosition,
    reportNow: function () { reportScroll(true); reportTheme(); },
    reportAll: function () { reportScroll(true); reportTheme(); reportUrl(); }
  };

  ['pointerdown', 'touchstart', 'wheel', 'keydown', 'mousedown'].forEach(function (name) {
    try { W.addEventListener(name, markInteraction, { capture: true, passive: true }); } catch (e) {}
  });

  try {
    W.addEventListener('scroll', function () {
      if (scrollTimer) return;
      scrollTimer = W.setTimeout(function () { scrollTimer = 0; reportScroll(false); }, SCROLL_THROTTLE_MS);
    }, { capture: true, passive: true });
  } catch (e) {}

  ['pushState', 'replaceState'].forEach(function (name) {
    try {
      var original = history[name];
      if (typeof original !== 'function') return;
      history[name] = function () {
        var result = original.apply(this, arguments);
        W.setTimeout(onUrlMaybeChanged, 0);
        return result;
      };
    } catch (e) {}
  });

  W.addEventListener('popstate', function () { W.setTimeout(onUrlMaybeChanged, 0); });
  W.addEventListener('hashchange', onUrlMaybeChanged);
  W.addEventListener('pagehide', function () { reportScroll(true); });
  W.addEventListener('load', function () { reportTheme(); reportUrl(); });
  W.addEventListener('visibilitychange', function () {
    if (document.visibilityState === 'hidden') reportScroll(true);
  });

  try {
    var observer = new MutationObserver(function () {
      if (themeTimer) return;
      themeTimer = W.setTimeout(function () { themeTimer = 0; reportTheme(); }, THEME_THROTTLE_MS);
    });
    observer.observe(document.documentElement, { attributes: true, attributeFilter: ['class', 'style'] });
    if (document.body) {
      observer.observe(document.body, { attributes: true, attributeFilter: ['class', 'style'] });
    } else {
      document.addEventListener('DOMContentLoaded', function () {
        try { observer.observe(document.body, { attributes: true, attributeFilter: ['class', 'style'] }); } catch (e) {}
        reportTheme();
      });
    }
  } catch (e) {}

  try {
    var query2 = W.matchMedia('(prefers-color-scheme: dark)');
    if (query2.addEventListener) query2.addEventListener('change', reportTheme);
    else if (query2.addListener) query2.addListener(reportTheme);
  } catch (e) {}

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', function () {
      reportTheme();
      W.setTimeout(reportTheme, 400);
      W.setTimeout(reportTheme, 1600);
    });
  } else {
    reportTheme();
    W.setTimeout(reportTheme, 400);
  }

  W.setInterval(onUrlMaybeChanged, URL_POLL_MS);
})();
"""

    /** Used by the host right before the app goes to the background. */
    const val REPORT_NOW: String =
        "(function(){try{window.__arena&&window.__arena.reportNow&&window.__arena.reportNow();}catch(e){}})();"
}