'use strict';
const fs = require('node:fs');
const path = require('node:path');
const {createRequire} = require('node:module');
const {createGateway} = require('./tv-gateway.cjs');
const home = process.env.NUVIO_SG_DATA;
const launch = JSON.parse(fs.readFileSync(path.join(home, 'launch.json')));
const port = 8770;
const stateFile = path.join(home, 'state.json');
const pausedFile = path.join(home, 'paused.json');
const selectionFile = path.join(home, 'selection.json');
let app, gateway, instance, settings, addon, telegram;
let failed = false, busy = false, selected = launch.account || '';
let lastCheck, connected = false, statusWriteFailed = false;
const state = {nonce:launch.secret, phase:'starting', manifestUrl:null};
function publish(patch) {
  Object.assign(state, patch, {updatedAt:Date.now(), pid:process.pid});
  const data = JSON.stringify(state);
  try {
    fs.writeFileSync(stateFile+'.tmp', data, {mode:0o600});
    fs.renameSync(stateFile+'.tmp',stateFile);
    statusWriteFailed = false;
  } catch (error) {
    // The next heartbeat retries the atomic write. A status file is not the video stream.
    if (!error.syscall) throw error;
    if (!statusWriteFailed) console.warn('StreamGram TV: status write failed');
    statusWriteFailed = true;
  }
}
function credentials() {
  const config = instance.getConfig();
  return {apiIdConfigured:!!config.telegram.apiId, apiHashConfigured:!!config.telegram.apiHash,
    tmdbConfigured:!!config.tmdb.bearerToken};
}
function accounts() {
  return Object.values(instance.getUsers()).filter(user => user.sessionString && user.token)
    .map((user,i) => ({id:user.token, label:user.name || 'Telegram •••• ' + (user.phone?.slice(-4) || (i+1))}));
}
function select(id) {
  fs.writeFileSync(selectionFile, JSON.stringify({id}), {mode:0o600});
  settings.set('integration.addonAccountToken', id);
  selected = id;
  lastCheck = null;
  connected = false;
}
function isConnected(client) {
  try { return !!client?.connected; } catch { return false; }
}
async function checkClient(check, previous) {
  let terminal = false;
  let retryAfter = 0;
  let ok = false;
  try {
    // The manager reuses an active client and validates new connections with getMe().
    check.client = await telegram.getClientForUser(check.token, check.session);
    if (lastCheck !== check || failed) return;
    // A cached transport alone cannot confirm recovery after an RPC failure.
    // Keep the original RPC error here so revoked sessions stop retrying.
    if (isConnected(check.client) && (check.failures || gateway.pairing()) &&
        check.client === previous) await check.client.getMe();
    ok = isConnected(check.client);
  } catch (error) {
    if (Number.isFinite(error?.seconds)) retryAfter = error.seconds * 1000;
    terminal = error?.code === 401 || ['AUTH_KEY_UNREGISTERED', 'SESSION_REVOKED',
      'SESSION_EXPIRED', 'USER_DEACTIVATED'].includes(error?.errorMessage);
  }
  if (lastCheck !== check || failed) return;
  connected = ok;
  check.pending = false;
  check.failures = ok ? 0 : check.failures + 1;
  const delay = ok ? 60000 : [2000, 4000, 8000, 16000, 32000][check.failures - 1] ?? 60000;
  check.nextAt = terminal ? Infinity : Date.now() + Math.max(delay, retryAfter);
  if (terminal) check.client = null;
  if (terminal || check.failures === 1) console.warn(terminal
    ? 'StreamGram TV: Telegram authorization expired'
    : 'StreamGram TV: Telegram unavailable, retry scheduled');
  publish({connected, connectionPending:connectionPending()});
}
// A scheduled retry is still part of startup. Android bounds the wait independently.
function connectionPending() {
  return !!lastCheck && (lastCheck.pending || (!connected && Number.isFinite(lastCheck.nextAt)));
}
function snapshot() {
  if (!app || busy) return publish({paused:!app, manifestUrl:null, connected:false, connectionPending:false, selectionRequired:false});
  const configured = Object.values(credentials()).every(Boolean);
  const users = instance.getUsers();
  if (selected && !users[selected]?.sessionString) select('');
  const {manifestUrl, status} = addon.snapshot();
  const pathname = manifestUrl && new URL(manifestUrl).pathname;
  const url = configured && /^\/[A-Za-z0-9_-]+\/manifest\.json$/.test(pathname)
    ? `http://127.0.0.1:${port}${pathname}` : null;
  const user = url && users[pathname.split('/')[1]];
  if (!user || lastCheck?.session !== user.sessionString || lastCheck?.token !== user.token) {
    lastCheck = null;
    connected = false;
  }
  // Inspect the local transport on each heartbeat. Only pairing needs a periodic RPC.
  if (user && !lastCheck?.pending) {
    const dropped = connected && !isConnected(lastCheck.client);
    if (dropped) {
      connected = false;
      console.warn('StreamGram TV: Telegram transport disconnected');
    }
    if (!lastCheck || dropped || Date.now() >= lastCheck.nextAt) {
      const previous = lastCheck?.client;
      const check = lastCheck = {session:user.sessionString, token:user.token,
        failures:lastCheck?.failures ?? 0, pending:true};
      void checkClient(check, previous);
    }
  }
  publish({paused:false, configured, connected, connectionPending:connectionPending(), manifestUrl:url, selectionRequired:status === 'selection-required'});
}
async function openServer() {
  const load = createRequire(path.join(__dirname, 'server/package.json'));
  process.env.STREAMGRAM_ADDON_ACCOUNT_TOKEN = selected;
  const startStreamGram = load('./dist/bootstrap.js').startStreamGram;
  app = await startStreamGram({embedded:true});
  telegram = app.get(load('./dist/modules/telegram/telegram.service.js').TelegramNestService);
  instance = app.get(load('./dist/modules/user/instance-config.service.js').InstanceConfigService);
  settings = app.get(load('@nestjs/config').ConfigService);
  addon = app.get(load('./dist/modules/user/addon-manifest-export.service.js').AddonManifestExportService);
  fs.rmSync(pausedFile,{force:true});
}
const control = {
  stopped:() => !app, credentials, accounts,
  async run(action, id) {
    if (busy) throw new Error('Server busy');
    if (action === 'select') {
      if (!accounts().some(account => account.id === id)) throw new Error('Unknown account');
      select(id);
      snapshot();
      return;
    }
    busy = true;
    try {
      if (app) {
        fs.writeFileSync(pausedFile, JSON.stringify({configured:state.configured}), {mode:0o600});
        lastCheck = null;
        connected = false;
        const previous = app;
        app = null;
        snapshot();
        console.info('StreamGram TV: closing server by control request');
        await previous.close();
      }
      if (action !== 'stop') await openServer();
    } finally {
      busy = false;
      snapshot();
    }
  }
};
async function fail(error, source) {
  if (failed) return;
  failed=true;
  console.error('StreamGram TV: fatal failure during', source);
  publish({phase:'failed',manifestUrl:null,error:error?.code==='EADDRINUSE' ? 'A StreamGram port is already in use.' : 'StreamGram stopped. Check available storage and network.'});
  try {await gateway?.close();}catch{}
  try {await app?.close();}catch{}
}
async function start() {
  require('./build-environment.cjs').applyBuildEnvironment(__dirname);
  Object.assign(process.env,{NODE_ENV:'production',STREAMGRAM_EMBEDDED:'1',HOST:'127.0.0.1',PORT:String(port),PUBLIC_URL:`http://127.0.0.1:${port}`,DATA_DIR:path.join(home,'data')});
  publish({phase:'starting'});
  gateway = createGateway({secret:launch.secret, control});
  // Previous versions exported the selected account's private URL to disk.
  fs.rmSync(path.join(home, 'addon.json'), {force:true});
  if (fs.existsSync(pausedFile)) state.configured = JSON.parse(fs.readFileSync(pausedFile)).configured;
  else {
    // Cache compiled server modules across process restarts in Android's private code cache.
    if (launch.compileCache) {
      try { require('node:module').enableCompileCache?.(launch.compileCache); } catch {}
    }
    await openServer();
  }
  await gateway.start();
  state.phase = 'running';
  snapshot();
  // Android kills the service on unbind, so Node's normal exit flush never runs.
  let flushPending = !!launch.compileCache;
  setInterval(() => {
    if (failed) return;
    snapshot();
    if (flushPending && !connectionPending()) {
      flushPending = false;
      try { require('node:module').flushCompileCache?.(); } catch {}
    }
  }, 1000);
}
process.on('uncaughtException', error => fail(error, 'uncaughtException'));
process.on('unhandledRejection', error => fail(error, 'unhandledRejection'));
start().catch(error => fail(error, 'startup'));
