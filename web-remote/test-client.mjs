// Run with Node 24: node --experimental-transform-types --test test-client.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import { AuraWsClient } from './src/api.ts';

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
