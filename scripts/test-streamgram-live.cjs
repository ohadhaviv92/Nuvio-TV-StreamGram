'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const {EventEmitter} = require('node:events');
const {createRequire} = require('node:module');
const load = createRequire(require.resolve('../build/streamgram-tv/generated/assets/streamgram/server/package.json'));
const {LiveService} = load('./dist/modules/stream/live.service.js');
const remux = load('./dist/modules/stream/live-remux.js');
const {Api} = load('teleproto');

test('TV receiver survives a corrupt part and allows retry after repeated failures', async t => {
  const user = {token:'test', session_string:'session'};
  const channel = '-100123';
  const config = {events:new EventEmitter(), getUserByToken:() => ({
    sessionString:user.session_string, selectedLiveChannels:[channel]
  })};
  const noop = () => {};
  let parts = 0;
  const sender = {async send(request) {
    if (request instanceof Api.phone.GetGroupCallStreamChannels) {
      return new Api.phone.GroupCallStreamChannels({channels:[{channel:1, lastTimestampMs:1000000}]});
    }
    return new Api.upload.File({bytes:Buffer.from([++parts])});
  }};
  const client = {
    onDisconnect:() => noop,
    _leaseSender:async () => ({sender, release:noop}),
    invoke:async () => ({updates:[new Api.UpdateGroupCallConnection({
      params:{data:'{"stream":true,"rtmp":true}'}
    })]})
  };
  const live = new LiveService({getOrInitializeClient:async () => client, retainClient:() => noop}, config);
  live.inspect = async () => ({state:'live', title:'Test', call:{id:1}, dcId:1});
  const realRemux = remux.remuxLivePart;
  t.mock.method(remux, 'remuxLivePart', bytes => {
    const part = bytes[0];
    if (part === 120 || part >= 150) return realRemux(Buffer.alloc(0), 0);
    return {signature:'avc', init:bytes, media:bytes, startsWithKeyframe:part !== 121};
  });
  t.mock.timers.enable({apis:['Date','setTimeout'], now:Date.now()});
  try {
    const playlist = () => live.playlist(user, channel);
    const first = await playlist();
    const id = first.match(/URI="([^/]+)/)[1];
    const advance = async () => {
      t.mock.timers.tick(1000);
      await new Promise(resolve => setImmediate(resolve));
    };
    for (let i = 0; i < 130; i++) {
      await advance();
      const current = await playlist();
      assert.ok(current.includes(id));
      if (parts === 123) {
        assert.match(current, /#EXT-X-DISCONTINUITY\n/);
        assert.equal(live.asset(user, channel, id, 'segment-119.m4s')[0], 122);
      }
    }
    assert.ok(parts > 130);
    assert.match(await playlist(), /#EXT-X-DISCONTINUITY-SEQUENCE:1\n/);
    for (let i = 0; i < 20 && live.sessions.size; i++) await advance();
    assert.equal(parts, 153);
    assert.equal(live.sessions.size, 0);
    assert.equal((await live.streams(user, channel, 'http://localhost')).streams.length, 1);
  } finally {
    await live.onApplicationShutdown();
  }
});
