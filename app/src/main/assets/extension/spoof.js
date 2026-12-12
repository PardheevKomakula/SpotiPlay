(function () {
  "use strict";
  if (window.__spotiPlaySpoofed) return;
  window.__spotiPlaySpoofed = true;

  // ─────────────────────────────────────────────────────────────────────────────
  // 1. DESKTOP FINGERPRINT SPOOFING (Page Context via wrappedJSObject/exportFunction)
  //    Ensures Spotify's headless web player grants free-tier on-demand playback.
  // ─────────────────────────────────────────────────────────────────────────────
  var pageWin = (typeof window.wrappedJSObject !== "undefined") ? window.wrappedJSObject : window;
  var pageNav = pageWin.navigator || navigator;
  var pageScr = pageWin.screen || window.screen;

  function safeDefine(obj, name, getter) {
    try {
      var fn = (typeof exportFunction === "function" && obj !== navigator && obj !== window.screen)
        ? exportFunction(getter, pageWin)
        : getter;
      Object.defineProperty(obj, name, { get: fn, configurable: true });
    } catch (e) {}
  }

  [window.screen, pageScr].forEach(function (scr) {
    if (!scr) return;
    safeDefine(scr, "width",       () => 1920);
    safeDefine(scr, "height",      () => 1080);
    safeDefine(scr, "availWidth",  () => 1920);
    safeDefine(scr, "availHeight", () => 1040);
  });

  var DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:130.0) Gecko/20100101 Firefox/130.0";
  [navigator, pageNav].forEach(function (nav) {
    if (!nav) return;
    safeDefine(nav, "userAgent",      () => DESKTOP_UA);
    safeDefine(nav, "appVersion",     () => "5.0 (Windows)");
    safeDefine(nav, "platform",       () => "Win32");
    safeDefine(nav, "oscpu",          () => "Windows NT 10.0; Win64; x64");
    safeDefine(nav, "maxTouchPoints", () => 0);
    safeDefine(nav, "webdriver",      () => false);
    safeDefine(nav, "vendor",         () => "");
    safeDefine(nav, "userAgentData",  () => undefined);
  });

  // ─────────────────────────────────────────────────────────────────────────────
  // 2. WIDEVINE L3 FALLBACK (Content-script scope only)
  // ─────────────────────────────────────────────────────────────────────────────
  try {
    if (navigator.requestMediaKeySystemAccess &&
        !navigator.requestMediaKeySystemAccess.__spotiPlayWrapped) {
      var origEME = navigator.requestMediaKeySystemAccess.bind(navigator);
      navigator.requestMediaKeySystemAccess = function (keySystem, configs) {
        if (keySystem === "com.widevine.alpha" && Array.isArray(configs)) {
          for (var i = 0; i < configs.length; i++) {
            var cfg = configs[i];
            [cfg.audioCapabilities, cfg.videoCapabilities].forEach(function (caps) {
              if (!Array.isArray(caps)) return;
              for (var j = 0; j < caps.length; j++) {
                if (caps[j].robustness && caps[j].robustness.indexOf("HW_") === 0) {
                  caps[j].robustness = "SW_SECURE_CRYPTO";
                }
              }
            });
          }
        }
        return origEME(keySystem, configs);
      };
      navigator.requestMediaKeySystemAccess.__spotiPlayWrapped = true;
    }
  } catch (e) {}

  // ─────────────────────────────────────────────────────────────────────────────
  // 2b. FETCH AD-SLOT INTERCEPTION (Returns empty JSON instead of fallback ads)
  // ─────────────────────────────────────────────────────────────────────────────
  try {
    if (pageWin && typeof pageWin.fetch === "function" && !pageWin.fetch.__spotiPlayWrapped) {
      var origFetch = pageWin.fetch.bind(pageWin);
      var wrappedFetch = function (input, init) {
        try {
          var urlStr = (typeof input === "string") ? input : (input && input.url) || "";
          if (/\/ad-logic\/|\/ads\/|\/ad-breaks\/|gabo-receiver-service\.spotify\.com/i.test(urlStr)) {
            if (typeof pageWin.Response === "function") {
              return pageWin.Promise.resolve(
                new pageWin.Response("{}", { status: 200, headers: { "Content-Type": "application/json" } })
              );
            }
          }
        } catch (err) {}
        return origFetch(input, init);
      };
      if (typeof exportFunction === "function" && pageWin !== window) {
        pageWin.fetch = exportFunction(wrappedFetch, pageWin);
      } else {
        pageWin.fetch = wrappedFetch;
      }
      pageWin.fetch.__spotiPlayWrapped = true;
    }
  } catch (e) {}

  // ─────────────────────────────────────────────────────────────────────────────
  // 3. NATIVE MESSAGING BRIDGE
  // ─────────────────────────────────────────────────────────────────────────────
  var api = (typeof browser !== "undefined" && browser.runtime) ? browser : chrome;

  function relayToNative(payload) {
    try {
      if (api && api.runtime) {
        api.runtime.sendNativeMessage("com.project.lol", payload).catch(function () {
          // The session delegate may be unavailable during navigation.
        });
      }
    } catch (e) {}
  }

  // ─────────────────────────────────────────────────────────────────────────────
  // 4. HEADLESS PLAYBACK COMMANDS
  // ─────────────────────────────────────────────────────────────────────────────
  function parseTimeToMs(str) {
    if (!str) return 0;
    var parts = str.trim().split(":").map(Number);
    if (parts.some(isNaN)) return 0;
    if (parts.length === 2) return (parts[0] * 60 + parts[1]) * 1000;
    if (parts.length === 3) return (parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000;
    return 0;
  }

  function seekToRatio(r) {
    r = Math.max(0, Math.min(1, r));
    var bar = document.querySelector('[data-testid="playback-progressbar"] [data-testid="progress-bar"]') ||
              document.querySelector('[data-testid="playback-progressbar"]');
    if (!bar) return;
    var rect    = bar.getBoundingClientRect();
    var clientX = rect.left + rect.width * r;
    var clientY = rect.top + rect.height / 2;
    ["pointerdown", "mousedown", "pointerup", "mouseup", "click"].forEach(function (evtName) {
      bar.dispatchEvent(new MouseEvent(evtName, { bubbles: true, cancelable: true, clientX: clientX, clientY: clientY }));
    });
  }

  function triggerSpotifyControl(action, positionMs, msgUrl) {
    var sel = {
      PLAY_PAUSE: '[data-testid="control-button-playpause"]',
      NEXT:       '[data-testid="control-button-skip-forward"]',
      PREVIOUS:   '[data-testid="control-button-skip-back"]',
      SHUFFLE:    '[data-testid="control-button-shuffle"]',
      REPEAT:     '[data-testid="control-button-repeat"]'
    };

    if (action === "CLICK_PLAY") {
      if (window.__spotiPlayClickTimer) {
        clearInterval(window.__spotiPlayClickTimer);
        window.__spotiPlayClickTimer = null;
      }
      var tries = 0;
      var clickCount = 0;
      window.__spotiPlayClickTimer = setInterval(function () {
        tries++;
        var playPauseBtn = document.querySelector(sel.PLAY_PAUSE);
        var aria = (playPauseBtn && playPauseBtn.getAttribute("aria-label") || "").toLowerCase();
        var audioEl = document.querySelector("audio");
        var isAlreadyPlaying = aria.indexOf("pause") !== -1 || (audioEl && !audioEl.paused && audioEl.currentTime > 0);
        if (clickCount > 0 && isAlreadyPlaying) {
          clearInterval(window.__spotiPlayClickTimer);
          window.__spotiPlayClickTimer = null;
          return;
        }
        var playActionBtn =
          document.querySelector('[data-testid="action-bar-row"] [data-testid="play-button"]') ||
          document.querySelector('main [data-testid="play-button"]');
        if (playActionBtn && (clickCount === 0 || tries % 3 === 0)) {
          clickCount++;
          playActionBtn.click();
          if (clickCount >= 4) {
            clearInterval(window.__spotiPlayClickTimer);
            window.__spotiPlayClickTimer = null;
          }
        } else if (tries > 60) {
          clearInterval(window.__spotiPlayClickTimer);
          window.__spotiPlayClickTimer = null;
        }
      }, 250);
      return;
    }

    if (action === "SEEK" && typeof positionMs === "number") {
      var durText = document.querySelector('[data-testid="playback-duration"]')?.textContent || "";
      var totalMs = parseTimeToMs(durText);
      if (totalMs > 0) seekToRatio(positionMs / totalMs);
      return;
    }

    if (action === "PLAY" || action === "PAUSE") {
      var playBtn = document.querySelector(sel.PLAY_PAUSE);
      if (playBtn) {
        var aria = (playBtn.getAttribute("aria-label") || "").toLowerCase();
        var currentlyPlaying = aria.indexOf("pause") !== -1;
        if ((action === "PLAY" && !currentlyPlaying) || (action === "PAUSE" && currentlyPlaying)) {
          playBtn.click();
        }
      }
      return;
    }

    var btn = sel[action] ? document.querySelector(sel[action]) : null;
    if (btn) btn.click();
  }

  if (api && api.runtime && api.runtime.onMessage) {
    api.runtime.onMessage.addListener(function (msg) {
      if (!msg) return;
      if (msg.type === "control") {
        triggerSpotifyControl(msg.action, msg.positionMs, msg.url);
      }
    });
  }

  // ─────────────────────────────────────────────────────────────────────────────
  // 5. AUTH STATE & PLAYBACK STATE SCRAPER (Headless → Kotlin)
  // ─────────────────────────────────────────────────────────────────────────────
  var lastAuthKey   = "";
  var lastProfileKey = "";
  var lastHomeKey   = "";
  var lastLibKey    = "";
  var lastSearchHistKey = "";
  var lastStateKey  = "";
  var lastPosBucket = -1;
  var widgetObserver = null;

  function importLocalSearchHistory() {
    try {
      var ls = (pageWin && pageWin.localStorage) ? pageWin.localStorage : window.localStorage;
      if (!ls) return;
      var items = [];
      for (var i = 0; i < ls.length; i++) {
        var k = ls.key(i) || "";
        if (k.indexOf("recent-searches") === -1) continue;
        var raw = ls.getItem(k);
        if (!raw) continue;
        var arr = JSON.parse(raw);
        if (!Array.isArray(arr)) continue;
        for (var j = 0; j < arr.length && items.length < 15; j++) {
          var entry = arr[j];
          var uri = (entry && (entry.uri || (entry.item && entry.item.uri))) || "";
          var m = uri.match(/^spotify:(track|album|artist|playlist):([a-zA-Z0-9]+)$/);
          if (!m) continue;
          var kind = m[1].toUpperCase();
          var id = m[2];
          var title = entry.name || (entry.item && entry.item.name) || "";
          if (!title) continue;
          var img = "";
          if (entry.images && entry.images[0]) img = entry.images[0].url || "";
          items.push({
            id: id,
            type: kind,
            title: title,
            subtitle: kind.charAt(0) + kind.slice(1).toLowerCase(),
            imageUrl: img
          });
        }
      }
      if (items.length > 0) {
        var key = items.map(function (x) { return x.id; }).join(",");
        if (key !== lastSearchHistKey) {
          lastSearchHistKey = key;
          relayToNative({ type: "search-history", items: items });
        }
      }
    } catch (e) {}
  }

  function scrapeHomeShelves() {
    try {
      if (!window.location || window.location.pathname !== "/") return;
      var shelves = document.querySelectorAll('section[data-testid="component-shelf"], section[aria-label]');
      if (!shelves || shelves.length === 0) return;
      var sections = [];
      for (var i = 0; i < shelves.length && sections.length < 10; i++) {
        var sec = shelves[i];
        var h2 = sec.querySelector("h2, [data-testid='shelf-header'] a, [data-testid='shelf-header'] span");
        var secTitle = (h2 && h2.textContent ? h2.textContent.trim() : "") || sec.getAttribute("aria-label") || "";
        if (!secTitle) continue;
        var links = sec.querySelectorAll('a[href*="/playlist/"], a[href*="/album/"], a[href*="/artist/"], a[href*="/track/"]');
        var items = [];
        var seen = {};
        for (var j = 0; j < links.length && items.length < 12; j++) {
          var a = links[j];
          var href = a.getAttribute("href") || "";
          var m = href.match(/\/(playlist|album|artist|track)\/([a-zA-Z0-9]+)/);
          if (!m) continue;
          var kind = m[1].toUpperCase();
          var id = m[2];
          if (seen[id]) continue;
          seen[id] = true;
          var card = a.closest('[data-testid="card"], [role="listitem"], div') || a.parentElement;
          var titleText = (a.textContent || "").trim();
          if (!titleText && card) {
            var tEl = card.querySelector('a[title], span[data-encore-id="text"], p');
            titleText = (tEl && tEl.textContent ? tEl.textContent.trim() : "");
          }
          if (!titleText) continue;
          var imgEl = card ? card.querySelector("img[src]") : null;
          var imgUrl = (imgEl && imgEl.src) || "";
          items.push({
            id: id,
            type: kind,
            title: titleText,
            subtitle: kind.charAt(0) + kind.slice(1).toLowerCase(),
            imageUrl: imgUrl
          });
        }
        if (items.length > 0) {
          sections.push({ title: secTitle, items: items });
        }
      }
      if (sections.length > 0) {
        var key = sections.map(function (s) { return s.title + ":" + s.items.length; }).join("|");
        if (key !== lastHomeKey) {
          lastHomeKey = key;
          relayToNative({ type: "home-shelves", sections: sections });
        }
      }
    } catch (e) {}
  }

  function reportAuthState() {
    try {
      var host = (window.location && window.location.hostname) || "";
      var href = (window.location && window.location.href) || "";
      var onAccounts = host.indexOf("accounts.spotify.com") !== -1;
      var hasLoginBtn = !!document.querySelector('[data-testid="login-button"], a[href*="/login"]');
      var userWidget = document.querySelector('[data-testid="user-widget-link"]');
      var hasUserWidget = !!userWidget;
      var isLoggedIn = !onAccounts && (hasUserWidget || !hasLoginBtn);
      var requiresLoginUi = onAccounts || (!hasUserWidget && hasLoginBtn);
      var key = isLoggedIn + "|" + requiresLoginUi + "|" + host;
      if (key !== lastAuthKey) {
        lastAuthKey = key;
        relayToNative({
          type: "auth-state",
          isLoggedIn: isLoggedIn,
          requiresLoginUi: requiresLoginUi,
          url: href
        });
      }
      if (userWidget) {
        var displayName = (userWidget.getAttribute("aria-label") || userWidget.getAttribute("title") || "").trim();
        var avatar = userWidget.querySelector("img")?.src || "";
        var pKey = displayName + "|" + avatar;
        if (displayName && pKey !== lastProfileKey) {
          lastProfileKey = pKey;
          relayToNative({
            type: "user-profile",
            displayName: displayName,
            imageUrl: avatar
          });
        }
      }
    } catch (e) {}
  }

  function readPlaybackFromMediaSession() {
    var ms = (pageNav && pageNav.mediaSession) ? pageNav.mediaSession : ((typeof navigator !== "undefined") ? navigator.mediaSession : null);
    if (!ms || !ms.metadata) return null;
    var art = "";
    try {
      if (ms.metadata.artwork && ms.metadata.artwork.length > 0) {
        art = ms.metadata.artwork[ms.metadata.artwork.length - 1].src || ms.metadata.artwork[0].src || "";
      }
    } catch (e) {}
    return { title: ms.metadata.title || "", artist: ms.metadata.artist || "", albumArt: art };
  }

  function syncPlaybackState() {
    syncPlaybackStateOnly();
  }

  var wasMutedByAd = false;

  function syncPlaybackStateOnly() {

    // Mute only while an ad is active, and restore only if we muted it (never override user mute/volume).
    var widget = document.querySelector('[data-testid="now-playing-widget"]');
    var msData = readPlaybackFromMediaSession();
    var msTitle = (msData && msData.title || "").trim().toLowerCase();
    var domTitle = (widget?.querySelector('[data-testid="context-item-info-title"]')?.textContent || "").trim().toLowerCase();
    var adBadge = widget ? widget.querySelector('[data-testid="context-item-info-ad"], [data-testid="ad-slot"]') : null;
    var isAdNow = !!adBadge || msTitle === "advertisement" || domTitle === "advertisement";
    var audioEl = document.querySelector("audio");
    if (isAdNow) {
      if (audioEl) {
        if (!audioEl.muted) {
          audioEl.muted = true;
          wasMutedByAd = true;
        }
        if (isFinite(audioEl.duration) && audioEl.duration > 0) {
          audioEl.currentTime = Math.max(0, audioEl.duration - 0.3);
        }
      }
      var skipBtn = document.querySelector('[data-testid="control-button-skip-forward"]');
      if (skipBtn && !skipBtn.disabled) skipBtn.click();
      return;
    } else if (wasMutedByAd) {
      if (audioEl) audioEl.muted = false;
      wasMutedByAd = false;
    }

    var title    = (msData && msData.title) || "";
    var artist   = (msData && msData.artist) || "";
    var albumArt = (msData && msData.albumArt) || "";

    if (!title && widget) {
      title = (widget.querySelector('[data-testid="context-item-info-title"]')?.textContent?.trim()) ||
              (widget.querySelector('a[data-testid="context-item-link"]')?.textContent?.trim()) || "";
    }
    if (!artist && widget) {
      artist = (widget.querySelector('[data-testid="context-item-info-subtitles"]')?.textContent?.trim()) || "";
    }
    if (!albumArt && widget) {
      albumArt = widget.querySelector('[data-testid="cover-art-image"]')?.src ||
                 widget.querySelector("img[src]")?.src || "";
    }

    var msState = (typeof navigator !== "undefined" && navigator.mediaSession) ? navigator.mediaSession.playbackState : null;
    var isPlaying = msState === "playing";
    if (!msState || msState === "none") {
      var playBtn = document.querySelector('[data-testid="control-button-playpause"]');
      var ariaLbl = (playBtn?.getAttribute("aria-label") || "").toLowerCase();
      isPlaying = ariaLbl.indexOf("pause") !== -1;
    }

    var posText    = document.querySelector('[data-testid="playback-position"]')?.textContent || "0:00";
    var durText    = document.querySelector('[data-testid="playback-duration"]')?.textContent || "0:00";
    var positionMs = parseTimeToMs(posText);
    var durationMs = parseTimeToMs(durText);

    if (!title) return;
    var posBucket = Math.floor(positionMs / 2000);
    var stateKey  = title + "|" + artist + "|" + albumArt + "|" + isPlaying + "|" + durationMs;
    if (stateKey !== lastStateKey || (isPlaying && posBucket !== lastPosBucket)) {
      lastStateKey  = stateKey;
      lastPosBucket = posBucket;
      relayToNative({
        type:       "playback-update",
        title:      title,
        artist:     artist,
        albumArt:   albumArt,
        isPlaying:  isPlaying,
        positionMs: positionMs,
        durationMs: durationMs
      });
    }
  }

  function attachWidgetObserver() {
    var widget = document.querySelector('[data-testid="now-playing-widget"]');
    if (widget) {
      if (widgetObserver) widgetObserver.disconnect();
      widgetObserver = new MutationObserver(syncPlaybackState);
      widgetObserver.observe(widget, {
        childList: true,
        subtree:   true,
        attributes: true,
        attributeFilter: ["aria-label", "src", "data-testid"]
      });
      return true;
    }
    return false;
  }

  var bodyInsertObserver = null;
  function watchForWidgetMount() {
    if (attachWidgetObserver()) return;
    if (bodyInsertObserver) return;
    if (!document.body) { setTimeout(watchForWidgetMount, 200); return; }
    bodyInsertObserver = new MutationObserver(function () {
      if (attachWidgetObserver()) {
        bodyInsertObserver.disconnect();
        bodyInsertObserver = null;
      }
    });
    bodyInsertObserver.observe(document.body, { childList: true, subtree: false });
  }

  function attachAudioListeners() {
    var audio = document.querySelector("audio");
    if (audio && !audio.__spotiAudioHooked) {
      audio.__spotiAudioHooked = true;
      ["play", "pause", "seeked"].forEach(function (evt) {
        audio.addEventListener(evt, syncPlaybackState);
      });
    }
  }

  function checkPendingAutoPlay() {
    try {
      var target = sessionStorage.getItem("spotiplay_autoplay_url");
      if (!target) return;
      var tries = 0;
      var timer = setInterval(function () {
        tries++;
        var playActionBtn =
          document.querySelector('[data-testid="action-bar-row"] [data-testid="play-button"]') ||
          document.querySelector('main [data-testid="play-button"]');
        if (playActionBtn) {
          clearInterval(timer);
          sessionStorage.removeItem("spotiplay_autoplay_url");
          playActionBtn.click();
        } else if (tries > 28) {
          clearInterval(timer);
          sessionStorage.removeItem("spotiplay_autoplay_url");
        }
      }, 250);
    } catch (e) {}
  }

  function scrapeLibrarySidebar() {
    try {
      var root = document.querySelector('#Desktop_LeftSidebar_Id') ||
                 document.querySelector('[aria-label="Your Library"]') ||
                 document.querySelector('nav');
      if (!root) return;
      var items = [];
      var seen = {};
      var rows = root.querySelectorAll('[role="listitem"], [data-testid="list-row"], a[href*="/playlist/"], a[href*="/album/"], a[href*="/artist/"]');
      rows.forEach(function (row) {
        var link = (row.tagName === "A") ? row : row.querySelector('a[href*="/playlist/"], a[href*="/album/"], a[href*="/artist/"]');
        var href = link ? (link.getAttribute("href") || "") : "";
        var m = href.match(/\/(playlist|album|artist)\/([a-zA-Z0-9]+)/);
        if (!m) {
          var rowId = row.getAttribute("aria-labelledby") || "";
          var uriEl = row.querySelector('[data-uri^="spotify:"]');
          var dataUri = uriEl ? uriEl.getAttribute("data-uri") : "";
          var um = dataUri.match(/^spotify:(playlist|album|artist):([a-zA-Z0-9]+)$/);
          if (um) m = um;
        }
        if (!m) return;
        var kind = m[1].toUpperCase();
        var id = m[2];
        if (seen[kind + ":" + id]) return;
        var titleEl = row.querySelector('[data-testid="listrow-title"], [dir="auto"], span[class*="Title"], p');
        var title = (titleEl ? titleEl.textContent : row.textContent || "").trim().split("\n")[0].trim();
        if (!title || title.length < 1) return;
        var subEl = row.querySelector('[data-testid="listrow-subtitle"]');
        var sub = subEl ? subEl.textContent.trim() : "";
        var imgEl = row.querySelector("img[src]");
        var img = imgEl ? imgEl.src : "";
        seen[kind + ":" + id] = true;
        items.push({ id: id, type: kind, title: title, subtitle: sub, imageUrl: img });
      });
      if (items.length === 0) return;
      var key = items.map(function (x) { return x.id + ":" + x.title; }).join("|");
      if (key === lastLibKey) return;
      lastLibKey = key;
      relayToNative({ type: "library-items", items: items });
    } catch (e) {}
  }

  function startAll() {
    watchForWidgetMount();
    attachAudioListeners();
    var tickCount = 0;
    setInterval(function () {
      tickCount++;
      attachAudioListeners();
      // Always check playback state every 1s, but throttle heavy DOM/localStorage scans to every 5s
      if (tickCount % 5 === 0) {
        reportAuthState();
        scrapeHomeShelves();
        scrapeLibrarySidebar();
        importLocalSearchHistory();
      }
      syncPlaybackStateOnly();
    }, 1000);
    reportAuthState();
    scrapeHomeShelves();
    scrapeLibrarySidebar();
    importLocalSearchHistory();
    syncPlaybackStateOnly();
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", startAll);
  } else {
    startAll();
  }
})();
