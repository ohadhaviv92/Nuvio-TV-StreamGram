'use strict';
const fs = require('node:fs');
const path = require('node:path');
const {createRequire} = require('node:module');
const {createGateway} = require('./tv-gateway.cjs');
const home = process.env.NUVIO_SG_DATA;
const launch = JSON.parse(fs.readFileSync(path.join(home, 'launch.json')));
const port = 8770;
const stateFile = path.join(home, 'state.json');
const addonFile = path.join(home, 'addon.json');
let app, gateway, failed = false;
const state = {nonce:launch.secret, phase:'starting', manifestUrl:null, accounts:[]};
function publish(patch) {
  Object.assign(state, patch, {updatedAt:Date.now(), pid:process.pid});
  fs.writeFileSync(stateFile+'.tmp', JSON.stringify(state), {mode:0o600});
  fs.renameSync(stateFile+'.tmp',stateFile);
}
function snapshot() {
  let accounts=[], manifestUrl=null;
  try {
    const config=JSON.parse(fs.readFileSync(path.join(home,'data/config.json')));
    accounts=Object.entries(config.users || {}).filter(([,u])=>u.sessionString).map(([id,u],i)=>({id,label:u.name || `Telegram account ${i+1}`}));
    const addon=JSON.parse(fs.readFileSync(addonFile));
    const url=new URL(addon.manifestUrl);
    if (/^\/[A-Za-z0-9_-]+\/manifest\.json$/.test(url.pathname)) manifestUrl=`http://127.0.0.1:${port}${url.pathname}`;
  } catch {}
  publish({accounts,manifestUrl});
}
async function fail(error) {
  if (failed) return;
  failed=true;
  publish({phase:'failed',manifestUrl:null,accounts:[],error:error?.code==='EADDRINUSE' ? 'A StreamGram port is already in use. Restart after closing the other server.' : 'StreamGram stopped. Restart it and check available storage and network.'});
  try {await gateway?.close();}catch{}
  try {await app?.close();}catch{}
  // The Android host owns this process and can stop/restart it safely.
}
async function start() {
  require('./build-environment.cjs').applyBuildEnvironment(__dirname);
  Object.assign(process.env,{NODE_ENV:'production',STREAMGRAM_EMBEDDED:'1',HOST:'127.0.0.1',PORT:String(port),PUBLIC_URL:`http://127.0.0.1:${port}`,DATA_DIR:path.join(home,'data'),STREAMGRAM_ADDON_EXPORT_FILE:addonFile,STREAMGRAM_ADDON_ACCOUNT_TOKEN:launch.account || ''});
  fs.rmSync(addonFile,{force:true});
  publish({phase:'starting'});
  const load=createRequire(path.join(__dirname,'server/package.json'));
  const {startStreamGram}=load('./dist/bootstrap.js');
  app=await startStreamGram({embedded:true});
  gateway=createGateway({secret:launch.secret,onAccount:async id=>{
    if (!state.accounts.some(a=>a.id===id)) throw new Error('Unknown account');
    // Persist selection privately; host restarts the service with this account.
    fs.writeFileSync(path.join(home,'selection.json'),JSON.stringify({id}),{mode:0o600});
  }});
  await gateway.start();
  publish({phase:'running'});
  snapshot();
  setInterval(()=>{if (!failed) snapshot();},1000);
}
process.on('uncaughtException',fail);
process.on('unhandledRejection',fail);
start().catch(fail);
