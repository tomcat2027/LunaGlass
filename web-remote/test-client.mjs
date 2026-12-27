// Run with Node 24: node --experimental-transform-types --test test-client.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import {
  AuraWsClient, browseLibrary, groupCommand,
  deleteSource,
  getAuthToken,
  listSources,
  pingServer,
  saveSource,
  searchLibrary,
  testSourceConnection,
  uploadLyrics
} from './src/api.ts';

function setupBrowserEnv({ search = '', protocol = 'http:', host = 'localhost', token = 'fixture' } = {}) {
  const storage = new Map(token ? [['aura_token', token]] : []);
  const listeners = new Map();
  const timers = [];
  let visibilityState = 'visible';

  globalThis.document = {
    get visibilityState() { return visibilityState; },
    set visibilityState(v) { visibilityState = v; },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, new Set());
      listeners.get(type).add(fn);
    },
    removeEventListener(type, fn) {
      listeners.get(type)?.delete(fn);
    }
  };
  globalThis.window = {
    location: { host, protocol, search },
    setTimeout(fn, delay) {
      const id = timers.length + 1;
      timers.push({ id, fn, delay, cleared: false });
      return id;
    },
    clearTimeout(id) {
      const t = timers.find(item => item.id === id);
      if (t) t.cleared = true;
    }
  };
  globalThis.localStorage = {
    getItem: (k) => storage.has(k) ? storage.get(k) : null,
    setItem: (k, v) => { storage.set(k, String(v)); }
  };

  return {
    storage,
    timers,
    triggerVisibility(state) {
      visibilityState = state;
      for (const fn of listeners.get('visibilitychange') || []) fn();
    }
  };
}

test('one live connection, ordered progress, replacement snapshots and revocation', () => {
  const sockets = [], states = [];
  let expired = false, retry = null;
  globalThis.document = { addEventListener() {}, removeEventListener() {} };
  globalThis.window = {
    location: { host: 'localhost', protocol: 'http:', search: '' },
    setTimeout(fn) { retry = fn; return 1; },
    clearTimeout() { retry = null; }
  };
  globalThis.localStorage = { getItem: () => 'fixture' };
  globalThis.WebSocket = class {
    static OPEN = 1;
    static CONNECTING = 0;
    readyState = 0;
    constructor(url) {
      assert.equal(new URL(url).searchParams.get('progress'), '1');
      sockets.push(this);
    }
    close() { this.readyState = 3; }
    emit(data) { this.onmessage({ data: JSON.stringify(data) }); }
  };
  const client = new AuraWsClient(s => states.push(s), () => {}, () => {}, () => { expired = true; });
  client.connect();
  client.connect();
  assert.equal(sockets.length, 1);
  const first = sockets[0];
  const tick = { type: 'playback_progress', positionMs: 150, durationMs: 1200 };
  first.emit(tick);
  assert.equal(states.length, 0);
  first.emit({ type: 'playback_state', playback: { queue: [{ id: 'A' }], positionMs: 0 } });
  first.emit(tick);
  assert.equal(states[1].positionMs, 150);
  assert.equal(states[0].positionMs, 0);
  assert.equal(states[0].queue, states[1].queue);
  first.onclose({ code: 1006 });
  retry();
  const next = sockets[1];
  first.emit(tick);
  next.emit(tick);
  assert.equal(states.length, 2);
  next.emit({ type: 'playback_state', playback: { queue: [{ id: 'B' }] } });
  next.emit(tick);
  assert.equal(states.at(-1).queue[0].id, 'B');
  next.onclose({ code: 1008 });
  assert.equal(expired, true);
  assert.equal(retry, null);
  client.dispose();
  client.connect();
  assert.equal(sockets.length, 2);
});

test('getAuthToken trims URL token, persists safely, and tolerates localStorage errors', () => {
  const env = setupBrowserEnv({ search: '?token=%20abc%231%20', token: '' });
  assert.equal(getAuthToken(), 'abc#1');
  assert.equal(env.storage.get('aura_token'), 'abc#1');

  globalThis.window.location.search = '?token=%20%20';
  assert.equal(getAuthToken(), 'abc#1');

  globalThis.window.location.search = '';
  globalThis.localStorage = {
    getItem() { throw new Error('blocked'); },
    setItem() { throw new Error('quota'); }
  };
  assert.equal(getAuthToken(), '');
  globalThis.window.location.search = '?token=fresh';
  assert.equal(getAuthToken(), 'fresh');
});

test('HTTP helpers handle 401/403, malformed JSON, non-array payloads, network errors and URL encoding', async () => {
  setupBrowserEnv({ token: 'tok#1' });
  const calls = [];
  globalThis.fetch = async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/ping') return { ok: false, status: 403 };
    if (url.startsWith('/api/library/search')) {
      return { ok: true, status: 200, async json() { return { tracks: 'not-an-array' }; } };
    }
    if (url === '/api/sources' && (!init?.method || init.method === 'GET')) {
      return { ok: true, status: 200, async json() { throw new SyntaxError('bad json'); } };
    }
    if (url === '/api/sources/test') {
      return { ok: true, status: 200, async json() { throw new SyntaxError('html error page'); } };
    }
    if (url.startsWith('/api/sources/')) return { ok: true, status: 200 };
    if (url === '/api/sources' && init?.method === 'POST') throw new Error('offline');
    if (url === '/api/lyrics/upload') return { ok: false, status: 500 };
    throw new Error(`Unexpected URL: ${url}`);
  };

  assert.deepEqual(await pingServer(), { ok: false, unauthorized: true });
  assert.deepEqual(await searchLibrary('周杰伦 #1 50%?'), []);
  assert.equal(calls[1].url, `/api/library/search?q=${encodeURIComponent('周杰伦 #1 50%?')}`);
  assert.equal(calls[1].init.headers['X-Aura-Token'], 'tok#1');

  // listSources catches rejected res.json() instead of leaking unhandled rejection
  assert.deepEqual(await listSources(), []);

  // testSourceConnection catches rejected res.json()
  const badJsonTest = await testSourceConnection({
    name: 'NAS', type: 'SMB', host: '192.168.1.2', shareOrRootPath: '/music', username: 'u', password: 'p'
  });
  assert.equal(badJsonTest.success, false);

  assert.equal(await deleteSource('src/1#a?b'), true);
  assert.equal(calls[4].url, `/api/sources/${encodeURIComponent('src/1#a?b')}`);
  assert.equal(await saveSource({
    name: 'NAS', type: 'SMB', host: '192.168.1.2', shareOrRootPath: '/music', username: 'u', password: 'p'
  }), false);
  assert.equal(await uploadLyrics('t1', '[00:01.00]hi'), false);

  // testSourceConnection validates 403 and invalid JSON shape
  globalThis.fetch = async () => ({ ok: false, status: 403 });
  const forbidden = await testSourceConnection({
    name: 'NAS', type: 'SMB', host: 'h', shareOrRootPath: '/', username: '', password: ''
  });
  assert.equal(forbidden.success, false);
  assert.match(forbidden.message, /配对码已失效/);

  globalThis.fetch = async () => ({ ok: true, status: 200, async json() { return { foo: 'bar' }; } });
  const badShape = await testSourceConnection({
    name: 'NAS', type: 'SMB', host: 'h', shareOrRootPath: '/', username: '', password: ''
  });
  assert.equal(badShape.success, false);
});

test('AuraWsClient handles malformed frames, negative progress, backoff, visibilitychange and send errors', () => {
  const env = setupBrowserEnv({ protocol: 'https:', host: 'tv.local:8765', token: 'a b#c' });
  const sockets = [];
  const states = [];
  const scans = [];
  const connected = [];
  let unauthCount = 0;

  globalThis.WebSocket = class {
    static OPEN = 1;
    static CONNECTING = 0;
    static CLOSED = 3;
    readyState = 0;
    sent = [];
    throwOnSend = false;
    constructor(url) {
      this.url = url;
      sockets.push(this);
    }
    send(payload) {
      if (this.throwOnSend) throw new Error('broken pipe');
      this.sent.push(payload);
    }
    close() { this.readyState = 3; }
    emitRaw(raw) { this.onmessage({ data: raw }); }
  };

  const client = new AuraWsClient(
    s => states.push(s),
    p => scans.push(p),
    c => connected.push(c),
    () => { unauthCount += 1; }
  );
  client.connect();
  assert.equal(sockets.length, 1);
  assert.equal(sockets[0].url, `wss://tv.local:8765/ws?progress=1&token=${encodeURIComponent('a b#c')}`);

  // Connecting state ignores visibilitychange duplicate connect
  env.triggerVisibility('visible');
  assert.equal(sockets.length, 1);

  sockets[0].readyState = 1;
  sockets[0].onopen();
  assert.deepEqual(connected, [true]);

  // Malformed JSON, null, missing fields, negative/NaN progress are ignored safely
  sockets[0].emitRaw('{broken');
  sockets[0].emitRaw('null');
  sockets[0].emitRaw(JSON.stringify({ type: 'playback_state', playback: null }));
  sockets[0].emitRaw(JSON.stringify({ type: 'scan_progress', scan: null }));
  sockets[0].emitRaw(JSON.stringify({ type: 'playback_state', playback: { queue: [], positionMs: 10 } }));
  sockets[0].emitRaw(JSON.stringify({ type: 'playback_progress', positionMs: -5, durationMs: 100 }));
  sockets[0].emitRaw(JSON.stringify({ type: 'playback_progress', positionMs: 50, durationMs: -1 }));
  sockets[0].emitRaw(JSON.stringify({ type: 'scan_progress', scan: { isScanning: true, scannedCount: 3 } }));
  assert.equal(states.length, 1);
  assert.equal(scans.length, 1);

  // send() returns true on open, false if socket.send throws
  assert.equal(client.send({ action: 'toggle' }), true);
  assert.equal(sockets[0].sent.length, 1);
  sockets[0].throwOnSend = true;
  assert.equal(client.send({ action: 'next' }), false);

  // Exponential backoff on consecutive disconnects, reset after open
  sockets[0].onclose({ code: 1006 });
  assert.equal(env.timers.at(-1).delay, 2000);
  env.timers.at(-1).fn();
  assert.equal(sockets.length, 2);
  sockets[1].onclose({ code: 1006 });
  assert.equal(env.timers.at(-1).delay, 4000);
  env.timers.at(-1).fn();
  assert.equal(sockets.length, 3);
  sockets[2].readyState = 1;
  sockets[2].onopen();
  sockets[2].onclose({ code: 1006 });
  assert.equal(env.timers.at(-1).delay, 2000);

  // After 1008 unauthorized, visibilitychange does NOT auto-reconnect with revoked token
  env.timers.at(-1).fn();
  assert.equal(sockets.length, 4);
  sockets[3].onclose({ code: 1008 });
  assert.equal(unauthCount, 1);
  env.triggerVisibility('visible');
  assert.equal(sockets.length, 4);

  client.dispose();
  assert.equal(client.send({ action: 'toggle' }), false);
});

test('browse filters use paired headers and preserve group order', async () => {
  setupBrowserEnv();
  const urls = [];
  globalThis.fetch = async (url, options) => {
    assert.equal(options.headers['X-Aura-Token'], 'fixture');
    urls.push(url);
    return { ok: true, json: async () => [] };
  };
  for (const kind of ['albums', 'artists', 'folders']) {
    await browseLibrary(kind, null);
    assert.equal(urls.at(-1), '/api/library/' + kind);
    await browseLibrary(kind, { name: '红 & 黑/+', sourceId: 'usb#1' });
    const url = new URL(urls.at(-1), 'http://tv');
    assert.equal(url.pathname, '/api/library/tracks');
    assert.equal(url.searchParams.get(kind.slice(0, -1)), '红 & 黑/+');
    assert.equal(url.searchParams.get('sourceId'), 'usb#1');
  }
  const tracks = [{ id: 'b' }, { id: 'a' }];
  assert.deepEqual(groupCommand(tracks, true), { action: 'enqueueTracks', trackIds: ['b', 'a'] });
  assert.deepEqual(groupCommand(tracks, false), { action: 'playTracks', trackIds: ['b', 'a'] });
  globalThis.fetch = async () => ({ ok: false });
  await assert.rejects(browseLibrary('artists', null));
});

test('IP hint follows three failures and clears on recovery', () => {
  const { timers } = setupBrowserEnv();
  const hints = [], sockets = [];
  globalThis.WebSocket = class {
    static OPEN = 1;
    static CONNECTING = 0;
    constructor() { sockets.push(this); }
    close() {}
  };
  const noop = () => {};
  const client = new AuraWsClient(noop, noop, noop, noop, hint => hints.push(hint));
  client.connect();
  for (let i = 0; i < 3; i++) {
    assert.deepEqual(hints, []);
    sockets[i].onclose({ code: 1006 });
    timers.at(-1).fn();
  }
  assert.deepEqual(hints, [true]);
  sockets.at(-1).onopen();
  assert.deepEqual(hints, [true, false]);
  client.dispose();
});
