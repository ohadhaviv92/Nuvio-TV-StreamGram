'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {EventEmitter} = require('node:events');
const source = fs.readFileSync(require.resolve('../streamgram/tv-bootstrap.cjs'), 'utf8');
const settle = () => new Promise(resolve => setImmediate(resolve));

// Run the TV entry point with deterministic time, no credentials and no network.
async function runtime(connect) {
  const host = new EventEmitter();
  host.env = {NUVIO_SG_DATA:'/fixture'};
  const user = {token:'test', sessionString:'session'};
  const tv = {calls:0, closes:0, now:0, user};
  const service = {
    getConfig:() => ({telegram:{apiId:1, apiHash:'dummy'}, tmdb:{bearerToken:'dummy'}}),
    getUsers:() => ({test:user}),
    snapshot:() => ({manifestUrl:'http://localhost/test/manifest.json'}),
    getClientForUser:async () => connect(++tv.calls),
  };
  const app = {get:() => service, close:async () => tv.closes++};
  const modules = {
    'node:module':{
      enableCompileCache(dir) {tv.cache = dir;},
      flushCompileCache() {tv.flushes = (tv.flushes || 0) + 1;},
      createRequire:() => () => ({startStreamGram:async () => app}),
    },
    'node:fs':{
      existsSync:() => false, rmSync(){}, readFileSync:() => JSON.stringify({compileCache:'/private/cache'}),
      writeFileSync(_, data) {tv.tmp = JSON.parse(data);},
      renameSync() {
        if (tv.writeError) throw Object.assign(new Error('private path'), {code:'EIO', syscall:'rename'});
        tv.state = tv.tmp;
      },
    },
    './build-environment.cjs':{applyBuildEnvironment(){}},
    './tv-gateway.cjs':{createGateway({control}) {
      tv.control = control;
      return {start:async () => {}, close:async () => {}, pairing:() => tv.pairing};
    }},
  };
  vm.runInNewContext(source, {
    require:id => modules[id] || require(id), process:host, __dirname:'/fixture', URL,
    Date:{now:() => tv.now}, console,
    setInterval(fn) {tv.tick = async (ms=1000) => {tv.now += ms; fn(); await settle();};},
  });
  tv.fatal = error => host.emit('uncaughtException', error);
  await settle();
  return tv;
}

test('recover a dropped client without phone pairing or restarting the server', async () => {
  const first = {connected:true};
  const tv = await runtime(n => n === 1 ? first : {connected:true});
  assert.equal(tv.state.connected, true);
  first.connected = false;
  await tv.tick();
  assert.equal(tv.calls, 2);
  assert.equal(tv.state.connected, true);
  assert.equal(tv.closes, 0);
});

test('startup stays pending through retry backoff until Telegram is usable', async () => {
  const tv = await runtime(n => ({connected:n > 1}));
  assert.equal(tv.state.connectionPending, true);
  await tv.tick();
  assert.equal(tv.state.connectionPending, true);
  await tv.tick();
  assert.equal(tv.state.connected, true);
  assert.equal(tv.state.connectionPending, false);
});

test('transient failure retries with delay and shares one pending connection', async () => {
  let finish;
  const tv = await runtime(n => {
    if (n === 1) throw Object.assign(new Error('offline'), {code:'ECONNRESET'});
    return new Promise(resolve => {finish = resolve;});
  });
  await tv.tick();
  assert.equal(tv.calls, 1);
  await tv.tick(5000);
  assert.equal(tv.state.connectionPending, true);
  await tv.tick(90000);
  assert.equal(tv.calls, 2);
  await tv.control.run('stop');
  finish({connected:true});
  await settle();
  await tv.tick();
  assert.equal(tv.state.paused, true);
  assert.equal(tv.state.connectionPending, false);
  assert.equal(tv.state.connected, false);
  assert.equal(tv.closes, 1);
});

test('expired credentials stop retries until the session changes', async () => {
  const tv = await runtime(n => {
    if (n === 1) throw Object.assign(new Error('expired'), {code:401});
    return {connected:true};
  });
  assert.equal(tv.state.connectionPending, false);
  await tv.tick(120000);
  assert.equal(tv.calls, 1);
  tv.user.sessionString = 'renewed';
  await tv.tick();
  assert.equal(tv.calls, 2);
  assert.equal(tv.state.connected, true);
});

test('temporary status write error must not reach the fatal handler', async () => {
  const tv = await runtime(() => ({connected:true}));
  tv.writeError = true;
  await tv.tick();
  tv.writeError = false;
  await tv.tick();
  assert.equal(tv.state.updatedAt, 2000);
  assert.equal(tv.state.phase, 'running');
  assert.equal(tv.closes, 0);
});

test('fatal errors still close the server and never publish raw errors', async () => {
  const tv = await runtime(() => ({connected:true}));
  tv.fatal(new Error('secret payload'));
  await settle();
  assert.equal(tv.closes, 1);
  assert.equal(tv.state.phase, 'failed');
  assert.ok(!JSON.stringify(tv.state).includes('secret payload'));
});

test('healthy playback needs no periodic RPC and a failed pairing probe must be revalidated', async () => {
  let probes = 0;
  const client = {connected:true, async getMe() {
    if (++probes === 1) throw new Error('temporary network failure');
  }};
  const tv = await runtime(() => client);
  await tv.tick(60000);
  assert.equal(probes, 0);
  tv.pairing = true;
  await tv.tick(60000);
  assert.equal(tv.state.connected, false);
  tv.pairing = false;
  await tv.tick(2000);
  assert.equal(probes, 2);
  assert.equal(tv.state.connected, true);
});

test('late connection from a previous session cannot override the selected account', async () => {
  let finish;
  const tv = await runtime(n => n === 1 ? new Promise(resolve => {finish = resolve;}) : {connected:true});
  tv.user.sessionString = 'replacement';
  await tv.tick();
  finish({connected:false});
  await settle();
  assert.equal(tv.state.connected, true);
  assert.equal(tv.calls, 2);
});

test('respect Telegram retry intervals even beyond the normal retry cap', async () => {
  const tv = await runtime(n => {
    if (n === 1) throw Object.assign(new Error('FLOOD_WAIT'), {seconds:120});
    return {connected:true};
  });
  await tv.tick(119000);
  assert.equal(tv.calls, 1);
  await tv.tick();
  assert.equal(tv.state.connected, true);
});

test('flush compiled server modules once after Telegram finishes connecting', async () => {
  let finish;
  const tv = await runtime(() => new Promise(resolve => {finish = resolve;}));
  assert.equal(tv.cache, '/private/cache');
  await tv.tick();
  assert.equal(tv.flushes, undefined);
  finish({connected:true});
  await settle();
  await tv.tick();
  await tv.tick();
  assert.equal(tv.flushes, 1);
});
