/* LiteTube 去广告脚本：在页面脚本之前注入 */
(function () {
  if (window.__lt) return;
  window.__lt = 1;

  var KILL = [
    'adSlotRenderer', 'promotedSparklesWebRenderer', 'promotedSparklesTextSearchRenderer',
    'displayAdRenderer', 'compactPromotedVideoRenderer', 'promotedVideoRenderer',
    'searchPyvRenderer', 'inFeedAdLayoutRenderer', 'adBreakServiceRenderer',
    'videoMastheadAdV3Renderer', 'primetimePromoRenderer', 'brandVideoSingletonRenderer',
    'brandVideoShelfRenderer', 'playerLegacyDesktopWatchAdsRenderer'
  ];
  var DEL = { adPlacements: 1, adSlots: 1, playerAds: 1, adBreakHeartbeatParams: 1 };

  function isAd(it) {
    var i, c;
    for (i = 0; i < KILL.length; i++) if (it[KILL[i]]) return true;
    c = it.richItemRenderer && it.richItemRenderer.content;
    if (c) for (i = 0; i < KILL.length; i++) if (c[KILL[i]]) return true;
    return false;
  }

  function strip(o, d) {
    if (!o || typeof o !== 'object' || d > 14) return;
    var i, k, v;
    if (Array.isArray(o)) {
      for (i = o.length - 1; i >= 0; i--) {
        v = o[i];
        if (v && typeof v === 'object') {
          if (isAd(v)) { o.splice(i, 1); continue; }
          strip(v, d + 1);
        }
      }
      return;
    }
    for (k in o) {
      if (!Object.prototype.hasOwnProperty.call(o, k)) continue;
      if (DEL[k]) { delete o[k]; continue; }
      v = o[k];
      if (v && typeof v === 'object') strip(v, d + 1);
    }
  }

  // 1) 所有 JSON.parse / fetch().json() 的结果里剔除广告字段
  try {
    var P = JSON.parse;
    JSON.parse = function () {
      var r = P.apply(this, arguments);
      try { strip(r, 0); } catch (e) {}
      return r;
    };
  } catch (e) {}
  try {
    if (window.Response && Response.prototype.json) {
      var J = Response.prototype.json;
      Response.prototype.json = function () {
        return J.apply(this, arguments).then(function (r) {
          try { strip(r, 0); } catch (e) {}
          return r;
        });
      };
    }
  } catch (e) {}

  // 2) 网页内联的初始数据（手机版 m.youtube.com）
  ['ytInitialPlayerResponse', 'ytInitialData'].forEach(function (n) {
    var v;
    try {
      Object.defineProperty(window, n, {
        configurable: true,
        get: function () { return v; },
        set: function (x) { try { strip(x, 0); } catch (e) {} v = x; }
      });
    } catch (e) {}
  });

  // 3) 兜底：隐藏广告元素 + 自动跳过前贴片
  function css() {
    if (document.getElementById('__lt_css')) return;
    var s = document.createElement('style');
    s.id = '__lt_css';
    s.textContent =
      'ytm-promoted-sparkles-web-renderer,ytm-promoted-video-renderer,ytm-companion-ad-renderer,' +
      'ytm-display-ad-renderer,ad-slot-renderer,ytd-ad-slot-renderer,ytm-statement-banner-renderer,' +
      '.ytp-ad-module,.ytp-ad-overlay-container,.video-ads,#player-ads,#masthead-ad{display:none!important}';
    (document.head || document.documentElement).appendChild(s);
  }
  css();
  document.addEventListener('DOMContentLoaded', css);

  setInterval(function () {
    try {
      var p = document.querySelector('.html5-video-player');
      if (p && (p.classList.contains('ad-showing') || p.classList.contains('ad-interrupting'))) {
        var v = document.querySelector('video');
        if (v && isFinite(v.duration) && v.duration > 0) v.currentTime = v.duration;
        var b = document.querySelector('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button');
        if (b) b.click();
      }
    } catch (e) {}
  }, 400);

  // 供 App 调用：模拟遥控器按键（返回键 = 27）
  window.__ltKey = function (c) {
    ['keydown', 'keyup'].forEach(function (t) {
      var e = new KeyboardEvent(t, { bubbles: true, cancelable: true, key: 'Escape' });
      try {
        Object.defineProperty(e, 'keyCode', { get: function () { return c; } });
        Object.defineProperty(e, 'which', { get: function () { return c; } });
      } catch (x) {}
      (document.activeElement || document.body).dispatchEvent(e);
    });
  };
})();
