(function () {
  var filterMode = "strict";
  var ALLOW_HOSTS = [
    "akamaized.net",
    "scdn.co",
    "spotifycdn.com",
    "api.spotify.com",
    "spclient.wg.spotify.com",
    "open.spotify.com",
    "accounts.spotify.com"
  ];
  var BALANCED_BLOCKS = [
    "adeventtracker.spotify.com",
    "analytics.spotify.com",
    "gabo-receiver-service.spotify.com",
    "doubleclick.net",
    "googlesyndication.com",
    "/ad-logic/",
    "/ads/",
    "/ad-breaks/",
    "googleadservices.com"
  ];
  var STRICT_EXTRA_BLOCKS = [
    "connect.facebook.net",
    "pixel.facebook.com",
    "segment.com",
    "mixpanel.com",
    "amplitude.com",
    "sentry.io"
  ];

  var api = (typeof browser !== "undefined" && browser.webRequest) ? browser : chrome;

  if (api && api.webRequest && api.webRequest.onBeforeRequest) {
    api.webRequest.onBeforeRequest.addListener(
      function (details) {
        var url = (details.url || "").toLowerCase();
        // Check ad & tracker blocks FIRST (before ALLOW_HOSTS like spclient.wg.spotify.com)
        for (var j = 0; j < BALANCED_BLOCKS.length; j++) {
          if (url.indexOf(BALANCED_BLOCKS[j]) !== -1) return { cancel: true };
        }
        if (filterMode === "strict") {
          for (var k = 0; k < STRICT_EXTRA_BLOCKS.length; k++) {
            if (url.indexOf(STRICT_EXTRA_BLOCKS[k]) !== -1) return { cancel: true };
          }
        }
        for (var i = 0; i < ALLOW_HOSTS.length; i++) {
          if (url.indexOf(ALLOW_HOSTS[i]) !== -1) return { cancel: false };
        }
        return { cancel: false };
      },
      { urls: ["<all_urls>"] },
      ["blocking"]
    );
  }

  if (api && api.webRequest && api.webRequest.onBeforeSendHeaders) {
    var lastAccessToken = "";
    var lastClientToken = "";
    var lastAppVersion = "";
    api.webRequest.onBeforeSendHeaders.addListener(
      function (details) {
        var headers = details.requestHeaders || [];
        var accessToken = "";
        var clientToken = "";
        var appVersion = "";
        for (var i = 0; i < headers.length; i++) {
          var name = (headers[i].name || "").toLowerCase();
          var val = headers[i].value || "";
          if (name === "authorization" && val.indexOf("Bearer ") === 0) {
            accessToken = val.slice(7).trim();
          } else if (name === "client-token" && val) {
            clientToken = val.trim();
          } else if (name === "spotify-app-version" && val) {
            appVersion = val.trim();
          }
        }
        if ((accessToken && accessToken !== lastAccessToken) ||
            (clientToken && clientToken !== lastClientToken) ||
            (appVersion && appVersion !== lastAppVersion)) {
          if (accessToken) lastAccessToken = accessToken;
          if (clientToken) lastClientToken = clientToken;
          if (appVersion) lastAppVersion = appVersion;
          ensureNativePort();
          if (nativePort) {
            try {
              nativePort.postMessage({
                type: "auth-tokens",
                accessToken: lastAccessToken,
                clientToken: lastClientToken,
                appVersion: lastAppVersion
              });
            } catch (e) {}
          }
        }
      },
      { urls: ["*://*.spotify.com/*"] },
      ["requestHeaders"]
    );
  }

  if (api && api.webRequest && api.webRequest.onBeforeRequest) {
    var seenHashes = {};
    api.webRequest.onBeforeRequest.addListener(
      function (details) {
        var url = details.url || "";
        if (url.indexOf("/pathfinder/") === -1) return;
        try {
          var opName = "";
          var hash = "";
          var varsJson = "";
          if (details.requestBody && details.requestBody.raw && details.requestBody.raw[0] && details.requestBody.raw[0].bytes) {
            var bodyStr = new TextDecoder("utf-8").decode(details.requestBody.raw[0].bytes);
            var parsed = JSON.parse(bodyStr);
            opName = parsed.operationName || "";
            hash = parsed.extensions && parsed.extensions.persistedQuery && parsed.extensions.persistedQuery.sha256Hash || "";
            if (parsed.variables) varsJson = JSON.stringify(parsed.variables);
          } else if (url.indexOf("operationName=") !== -1) {
            var u = new URL(url);
            opName = u.searchParams.get("operationName") || "";
            var extStr = u.searchParams.get("extensions") || "";
            if (extStr) {
              var ext = JSON.parse(extStr);
              hash = ext.persistedQuery && ext.persistedQuery.sha256Hash || "";
            }
            varsJson = u.searchParams.get("variables") || "";
          }
          if (opName && hash && seenHashes[opName] !== hash) {
            seenHashes[opName] = hash;
            ensureNativePort();
            if (nativePort) {
              nativePort.postMessage({
                type: "pathfinder-hash",
                op: opName,
                hash: hash,
                variables: varsJson,
                endpoint: url.split("?")[0]
              });
            }
          }
        } catch (e) {}
      },
      { urls: ["*://api-partner.spotify.com/pathfinder/*"] },
      ["requestBody"]
    );
  }

  var nativePort = null;
  function ensureNativePort() {
    if (nativePort || !api || !api.runtime || !api.runtime.connectNative) return;
    try {
      nativePort = api.runtime.connectNative("com.project.lol");
      nativePort.onMessage.addListener(function (msg) {
        if (!msg) return;
        if (msg.type === "clear-account") {
          lastAccessToken = "";
          lastClientToken = "";
          lastAppVersion = "";
          return;
        }
        if (msg.type === "settings" && msg.filterMode) {
          filterMode = msg.filterMode;
        }
        if (api.tabs && api.tabs.query) {
          api.tabs.query({ url: "*://open.spotify.com/*" }).then(function (tabs) {
            return Promise.all(tabs.map(function (tab) {
              return api.tabs.sendMessage(tab.id, msg, { frameId: 0 });
            }));
          }).catch(function () {
            // Tabs can close between lookup and delivery.
          });
        }
      });
      nativePort.onDisconnect.addListener(function () {
        nativePort = null;
        setTimeout(ensureNativePort, 2000);
      });
    } catch (e) {
      nativePort = null;
    }
  }

  ensureNativePort();
})();
