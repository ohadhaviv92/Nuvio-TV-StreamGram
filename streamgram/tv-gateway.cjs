'use strict';
const http = require('node:http');
const { randomBytes } = require('node:crypto');
const { networkInterfaces } = require('node:os');
const { BlockList, isIP } = require('node:net');
const SETUP_MS = 10 * 60 * 1000;
function localEntries() {
  return Object.values(networkInterfaces()).flat().filter(e => e && !e.internal && e.family === 'IPv4' &&
    /^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(e.address));
}
function sameLan(peer, entries) {
  peer = (peer || '').replace(/^::ffff:/, '');
  return isIP(peer) === 4 && entries.some(e => {
    if (!e.cidr) return false;
    const block = new BlockList();
    block.addSubnet(e.address, Number(e.cidr.split('/')[1]), 'ipv4');
    return block.check(peer, 'ipv4');
  });
}
function json(res, code, value) {
  res.writeHead(code, {'Content-Type':'application/json', 'Cache-Control':'no-store'});
  res.end(JSON.stringify(value));
}
async function body(req) {
  let data = '';
  for await (const part of req) {
    data += part;
    if (data.length > 65536) throw new Error('Request too large');
  }
  return data ? JSON.parse(data) : {};
}
function createGateway({secret, upstreamPort = 8770, bridgePort = 8771, lanPort = 8772, onAccount, getLocalEntries = localEntries, now = Date.now, setupMs = SETUP_MS}) {
  let lan, token = '', expires = 0, entries = [], adminCookie = '', closing;
  const loopback = `http://127.0.0.1:${upstreamPort}`;
  function capture(response) {
    const cookies = response.headers['set-cookie'] || [];
    for (const cookie of cookies) if (cookie.startsWith('streamgram_admin=')) adminCookie = cookie.split(';')[0];
  }
  async function closeLan() {
    token = ''; expires = 0;
    if (lan) {
      const old = lan; lan = undefined;
      closing = new Promise(resolve => old.close(resolve));
      old.closeAllConnections();
      await closing;
    }
  }
  async function openLan() {
    await closeLan();
    entries = getLocalEntries();
    if (!entries.length) throw new Error('Connect the TV and phone to the same local network first.');
    token = randomBytes(32).toString('base64url');
    expires = now() + setupMs;
    lan = http.createServer(async (req, res) => {
      try {
        const hosts = entries.map(e => `${e.address}:${lan.address().port}`);
        if (now() >= expires || !sameLan(req.socket.remoteAddress, entries) || !hosts.includes(req.headers.host) ||
            req.headers['sec-fetch-site'] === 'cross-site' ||
            (req.headers.origin && req.headers.origin !== `http://${req.headers.host}`)) return json(res, 403, {message:'Open a new setup QR on the TV.'});
        if (req.url === '/pair' && req.method === 'GET') {
          res.writeHead(200, {'Content-Type':'text/html', 'Cache-Control':'no-store', 'Referrer-Policy':'no-referrer',
            'Content-Security-Policy':"default-src 'none'; script-src 'unsafe-inline'; connect-src 'self'; style-src 'unsafe-inline'; frame-ancestors 'none'"});
          return res.end(`<!doctype html><meta name="viewport" content="width=device-width"><title>StreamGram TV setup</title><style>body{background:#141414;color:#eee;font:20px sans-serif;padding:32px}</style><h1>Connecting to your TV…</h1><p id="status"></p><script>const token=location.hash.slice(1);history.replaceState(null,'','/pair');fetch('/pair',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({token})}).then(r=>{if(!r.ok)throw Error();location.replace('/')}).catch(()=>document.getElementById('status').textContent='Setup expired. Open a new QR on your TV.')</script>`);
        }
        if (req.url === '/pair' && req.method === 'POST') {
          const input = await body(req);
          if (!token || input.token !== token) return json(res, 403, {message:'Invalid pairing code'});
          res.setHeader('Set-Cookie', `sg_tv_pair=${token}; HttpOnly; SameSite=Strict; Path=/; Max-Age=${Math.max(0, Math.floor((expires-now())/1000))}`);
          return json(res, 200, {success:true});
        }
        if (!(req.headers.cookie || '').split(';').some(c => c.trim() === `sg_tv_pair=${token}`)) return json(res, 403, {message:'Scan the setup QR on the TV.'});
        proxy(req, res);
      } catch { if (!res.headersSent) json(res, 400, {message:'Setup request failed'}); else res.destroy(); }
    });
    await new Promise((resolve, reject) => { lan.once('error', reject); lan.listen(lanPort, '0.0.0.0', resolve); });
    return {url:`http://${entries[0].address}:${lan.address().port}/pair#${token}`, expires};
  }
  function proxy(req, res) {
    const headers = {...req.headers, host:`127.0.0.1:${upstreamPort}`};
    for (const key of Object.keys(headers)) if (key.startsWith('x-forwarded') || key === 'forwarded' || key === 'x-nuvio-host') delete headers[key];
    if (headers.origin) headers.origin = loopback;
    const upstream = http.request(loopback + req.url, {method:req.method, headers}, response => {
      capture(response);
      const responseHeaders = {...response.headers, 'cache-control':'no-store'};
      delete responseHeaders['access-control-allow-origin'];
      res.writeHead(response.statusCode, responseHeaders);
      response.pipe(res);
    });
    upstream.on('error', () => { if (!res.headersSent) json(res, 502, {message:'StreamGram is unavailable'}); else res.destroy(); });
    req.on('aborted', () => upstream.destroy());
    req.pipe(upstream);
  }
  function requestApi(path, method, payload) {
    return new Promise((resolve, reject) => {
      const data = JSON.stringify(payload || {});
      const req = http.request(loopback + path, {method, headers:{'Content-Type':'application/json', 'Content-Length':Buffer.byteLength(data), cookie:adminCookie, origin:loopback}}, response => {
        capture(response);
        let raw='';
        response.on('data', b => { raw += b; if (raw.length > 2*1024*1024) response.destroy(); });
        response.on('end', () => { try { resolve({code:response.statusCode, data:JSON.parse(raw)}); } catch { reject(new Error('Invalid server response')); } });
        response.on('error', reject);
      });
      req.setTimeout(60000, () => req.destroy(new Error('Timed out')));
      req.on('error', reject); req.end(data);
    });
  }
  const bridge = http.createServer(async (req, res) => {
    if (req.headers.host !== `127.0.0.1:${bridge.address().port}` || req.headers['x-nuvio-host'] !== secret || req.method !== 'POST' || req.url !== '/rpc') return json(res, 403, {message:'Private TV bridge'});
    try {
      const input = await body(req);
      if (input.action === 'openSetup') return json(res, 200, await openLan());
      if (input.action === 'closeSetup') { await closeLan(); return json(res, 200, {success:true}); }
      if (input.action === 'account') { await onAccount(input.id); return json(res, 200, {success:true}); }
      if (input.action !== 'api' || !/^\/(setup\/(status|admin-status)|admin\/login|auth\/(send-code|verify-code|qr\/generate|qr\/status\/[A-Za-z0-9_-]+))$/.test(input.path) || !['GET','POST'].includes(input.method)) return json(res, 400, {message:'Unknown TV command'});
      json(res, 200, await requestApi(input.path, input.method, input.payload));
    } catch { json(res, 500, {message:'Operation failed. Check StreamGram setup, credentials, and connection.'}); }
  });
  const interval = setInterval(() => { if (expires && now() >= expires) void closeLan(); }, 1000);
  interval.unref();
  return {
    async start() { await new Promise((resolve,reject) => {bridge.once('error',reject); bridge.listen(bridgePort,'127.0.0.1',resolve);}); },
    async close() { clearInterval(interval); await closeLan(); await new Promise(resolve => {bridge.close(resolve);bridge.closeAllConnections();}); },
    address:() => bridge.address(),
  };
}
module.exports = {createGateway, sameLan};
