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
function createGateway({secret, upstreamPort = 8770, bridgePort = 8771, lanPort = 8772, control, getLocalEntries = localEntries, now = Date.now, setupMs = SETUP_MS}) {
  let lan, token = '', expires = 0, entries = [], closing;
  const loopback = `http://127.0.0.1:${upstreamPort}`;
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
        if (control) {
          if (control.stopped()) {
            if (req.method === 'POST' && req.url === '/tv/start') {
              await control.run('start');
              res.writeHead(303, {Location:'/', 'Cache-Control':'no-store'});
              return res.end();
            }
            if (req.method !== 'GET' || req.url !== '/') return json(res, 503, {message:'Server stopped'});
            res.writeHead(200, {'Content-Type':'text/html', 'Cache-Control':'no-store',
              'Content-Security-Policy':"default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'"});
            return res.end(`<!doctype html><meta name="viewport" content="width=device-width"><title>StreamGram TV</title>
              <style>body{background:#141414;color:white;font:18px system-ui;padding:32px}button{padding:14px 24px;border-radius:24px;font:inherit}</style>
              <h1>StreamGram</h1><p>Server stopped</p><form method="post" action="/tv/start"><button>Start server</button></form>`);
          }
          if (req.url === '/tv/bootstrap' && req.method === 'GET') return json(res, 200, control.credentials());
          // Embedded discovery trusts loopback, so authorize it before proxying from the LAN.
          const route = new URL(loopback + req.url).pathname.toLowerCase();
          if (req.url === '/tv/control' || route.startsWith('/embedded/')) {
            const authorized = await adminAuthorized(req.headers.cookie);
            if (!authorized) return json(res, 401, {message:'Sign in as administrator.'});
            if (req.url === '/tv/control') {
              if (req.method === 'GET') return json(res, 200, control.accounts());
              if (req.method !== 'POST') return json(res, 405, {});
              const {action, id} = await body(req);
              if (!['stop','restart','select'].includes(action)) return json(res, 400, {});
              await control.run(action, id);
              return json(res, 200, {success:true});
            }
          }
        }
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
      const responseHeaders = {...response.headers, 'cache-control':'no-store'};
      delete responseHeaders['access-control-allow-origin'];
      res.writeHead(response.statusCode, responseHeaders);
      response.pipe(res);
    });
    upstream.on('error', () => { if (!res.headersSent) json(res, 502, {message:'StreamGram is unavailable'}); else res.destroy(); });
    req.on('aborted', () => upstream.destroy());
    req.pipe(upstream);
  }
  function adminAuthorized(cookie) {
    // Check this browser's session on every command. Never reuse another paired phone's admin cookie.
    return new Promise((resolve, reject) => {
      const request = http.get(loopback + '/setup/admin-status', {headers:{cookie:cookie || ''}}, response => {
        response.resume();
        resolve(response.statusCode === 200);
      });
      request.setTimeout(5000, () => request.destroy(new Error('Timed out')));
      request.on('error', reject);
    });
  }
  const bridge = http.createServer(async (req, res) => {
    if (req.headers.host !== `127.0.0.1:${bridge.address().port}` || req.headers['x-nuvio-host'] !== secret || req.method !== 'POST' || req.url !== '/rpc') return json(res, 403, {message:'Private TV bridge'});
    try {
      const input = await body(req);
      if (input.action === 'openSetup') return json(res, 200, await openLan());
      if (input.action === 'closeSetup') { await closeLan(); return json(res, 200, {success:true}); }
      return json(res, 400, {message:'Unknown TV command'});
    } catch { json(res, 500, {message:'Operation failed. Check StreamGram setup, credentials, and connection.'}); }
  });
  const interval = setInterval(() => { if (expires && now() >= expires) void closeLan(); }, 1000);
  interval.unref();
  return {
    async start() { await new Promise((resolve,reject) => {bridge.once('error',reject); bridge.listen(bridgePort,'127.0.0.1',resolve);}); },
    async close() { clearInterval(interval); await closeLan(); await new Promise(resolve => {bridge.close(resolve);bridge.closeAllConnections();}); },
    address:() => bridge.address(),
    pairing:() => !!token && now() < expires,
  };
}
module.exports = {createGateway, sameLan};
