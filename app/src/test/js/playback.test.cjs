const { test } = require("node:test");
const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const { resolve } = require("node:path");
const vm = require("node:vm");

function startPlayer(muted, volume) {
  const messages = [];
  const audio = { muted, volume, addEventListener() {} };
  const navigator = {
    mediaSession: { metadata: { title: "Example", artist: "Artist" }, playbackState: "playing" }
  };
  let tick;
  const runtime = {
    onMessage: { addListener() {} },
    sendMessage(message) { messages.push(message); return Promise.resolve(); },
    sendNativeMessage(app, message) { messages.push(message); return Promise.resolve(); }
  };
  vm.runInNewContext(readFileSync(resolve(__dirname, "../../main/assets/extension/spoof.js"), "utf8"), {
    window: { navigator, screen: {}, location: { hostname: "open.spotify.com", pathname: "/track/example" } },
    navigator,
    browser: { runtime },
    document: { readyState: "complete", body: {}, querySelector: s => s === "audio" ? audio : null },
    MutationObserver: class { observe() {} },
    setInterval(callback) { tick = callback; }
  });
  return { audio, messages, tick };
}

test("ordinary playback preserves mute, silence and user-selected volume across polling", () => {
  for (const [muted, volume] of [[true, 0], [false, 0], [true, 0.3], [false, 0.7]]) {
    const player = startPlayer(muted, volume);
    player.tick();
    assert.equal(player.audio.muted, muted);
    assert.equal(player.audio.volume, volume);
  }
});

test("one state change produces one native playback update", () => {
  const player = startPlayer(false, 0.5);
  player.tick();
  assert.equal(player.messages.filter(m => m.type === "playback-update").length, 1);
});

test("background routes a playback control to the player's main frame", async () => {
  let receive;
  const delivered = [];
  const port = {
    onMessage: { addListener(callback) { receive = callback; } },
    onDisconnect: { addListener() {} }
  };
  const browser = {
    webRequest: {},
    runtime: { connectNative: () => port },
    tabs: {
      query: async () => [{ id: 42 }],
      async sendMessage(id, message, options) { delivered.push([id, message.action, options.frameId]); }
    }
  };
  vm.runInNewContext(readFileSync(resolve(__dirname, "../../main/assets/extension/background.js"), "utf8"), { browser });
  receive({ type: "control", action: "PAUSE" });
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(delivered, [[42, "PAUSE", 0]]);
});
