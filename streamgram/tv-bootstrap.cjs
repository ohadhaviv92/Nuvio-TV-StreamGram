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
let lastCheck, checkedAt = 0, connected = false;
const state = {nonce:launch.secret, phase:'starting', manifestUrl:null};
function publish(patch) {
  Object.assign(state, patch, {updatedAt:Date.now(), pid:process.pid});
  fs.writeFileSync(stateFile+'.tmp', JSON.stringify(state), {mode:0o600});
  fs.renameSync(stateFile+'.tmp',stateFile);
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
}
function snapshot() {
  if (!app || busy) return publish({paused:!app, manifestUrl:null, connected:false, selectionRequired:false});
  const configured = Object.values(credentials()).every(Boolean);
  const users = instance.getUsers();
  if (selected && !users[selected]?.sessionString) select('');
  const {manifestUrl, status} = addon.snapshot();
  const pathname = manifestUrl && new URL(manifestUrl).pathname;
  const url = configured && /^\/[A-Za-z0-9_-]+\/manifest\.json$/.test(pathname)
    ? `http://127.0.0.1:${port}${pathname}` : null;
  const user = url && users[pathname.split('/')[1]];
  // Start the selected session once. Catalog requests share the in-flight client.
  if (!user || lastCheck?.session !== user.sessionString) {
    lastCheck = null;
    connected = false;
  }
  if (user && (!lastCheck || (gateway.pairing() && !lastCheck.pending && Date.now() - checkedAt > 60000))) {
    const initial = !lastCheck;
    const check = lastCheck = {session:user.sessionString, pending:true};
    // Initial client creation already validates the session with getMe().
    const probe = initial
      ? telegram.getClientForUser(user.token, user.sessionString).then(client => client.connected)
      : telegram.checkTelegramConnection(user.token, user.sessionString);
    probe
      .then(ok => { if (lastCheck === check) connected = ok; })
      .catch(() => { if (lastCheck === check) connected = false; })
      .finally(() => {
        if (lastCheck !== check) return;
        check.pending = false;
        checkedAt = Date.now();
        if (!failed) publish({connected, connectionPending:false});
      });
  }
  publish({paused:false, configured, connected, connectionPending:!!lastCheck?.pending, manifestUrl:url, selectionRequired:status === 'selection-required'});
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
        await previous.close();
      }
      if (action !== 'stop') await openServer();
    } finally {
      busy = false;
      snapshot();
    }
  }
};
async function fail(error) {
  if (failed) return;
  failed=true;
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
  else await openServer();
  await gateway.start();
  state.phase = 'running';
  snapshot();
  setInterval(()=>{if (!failed) snapshot();},1000);
}
process.on('uncaughtException',fail);
process.on('unhandledRejection',fail);
start().catch(fail);
