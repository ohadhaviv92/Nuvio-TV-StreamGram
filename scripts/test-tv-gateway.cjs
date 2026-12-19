'use strict';
const {test}=require('node:test');
const assert=require('node:assert/strict');
const http=require('node:http');
const {createGateway,sameLan}=require('../streamgram/tv-gateway.cjs');
const listen=server=>new Promise(resolve=>server.listen(0,'127.0.0.1',()=>resolve(server.address().port)));
test('LAN boundary uses socket subnet, not forwarded headers',()=>{
  const entries=[{address:'192.168.1.10',cidr:'192.168.1.10/24'}];
  assert(sameLan('::ffff:192.168.1.50',entries));
  assert(!sameLan('192.168.2.50',entries));assert(!sameLan('8.8.8.8',entries));assert(!sameLan('127.0.0.1',entries));
});
test('private bridge requires host authorization and constrains upstream APIs',async()=>{
  let requests=0;
  const upstream=http.createServer((req,res)=>{requests++;res.writeHead(200,{'Content-Type':'application/json'});res.end(JSON.stringify({embedded:true}));});
  const port=await listen(upstream);
  const gateway=createGateway({secret:'private-host-secret',upstreamPort:port,bridgePort:0,onAccount:()=>{}});
  await gateway.start();const base=`http://127.0.0.1:${gateway.address().port}`;
  const rpc=(data,secret='private-host-secret')=>fetch(base+'/rpc',{method:'POST',headers:{'Content-Type':'application/json','X-Nuvio-Host':secret},body:JSON.stringify(data)});
  try {
    assert.equal((await rpc({action:'api',path:'/setup/status',method:'GET'},'wrong')).status,403);
    assert.equal((await rpc({action:'api',path:'http://evil.test/',method:'GET'})).status,400);
    assert.equal((await rpc({action:'api',path:'/setup/config/export',method:'GET'})).status,400);
    assert.equal(requests,0);
    const result=await (await rpc({action:'api',path:'/setup/status',method:'GET'})).json();
    assert.deepEqual(result,{code:200,data:{embedded:true}});assert.equal(requests,1);
    assert.equal((await rpc({action:'closeSetup'})).status,200);
  } finally {await gateway.close();await new Promise(resolve=>upstream.close(resolve));}
});
test('phone setup requires pairing, rejects foreign origins, and revokes cookies on close',async()=>{
  const upstream=http.createServer((req,res)=>{res.writeHead(200,{'Content-Type':'text/plain'});res.end('setup page');});
  const port=await listen(upstream);let time=Date.now();
  const gateway=createGateway({secret:'host',upstreamPort:port,bridgePort:0,lanPort:0,onAccount:()=>{},now:()=>time,getLocalEntries:()=>[{address:'127.0.0.1',cidr:'127.0.0.1/8'}]});
  await gateway.start();const bridge=`http://127.0.0.1:${gateway.address().port}/rpc`;
  const rpc=async action=>(await fetch(bridge,{method:'POST',headers:{'X-Nuvio-Host':'host'},body:JSON.stringify({action})})).json();
  try {
    const first=await rpc('openSetup');const url=new URL(first.url);const token=url.hash.slice(1);const base=url.origin;
    assert.equal((await fetch(base+'/')).status,403);
    assert.equal((await fetch(base+'/pair',{method:'POST',body:JSON.stringify({token:'wrong'})})).status,403);
    assert.equal((await fetch(base+'/pair',{method:'POST',headers:{Origin:'https://evil.test'},body:JSON.stringify({token})})).status,403);
    const paired=await fetch(base+'/pair',{method:'POST',headers:{Origin:base},body:JSON.stringify({token})});
    assert.equal(paired.status,200);const cookie=paired.headers.get('set-cookie').split(';')[0];
    assert.equal(await (await fetch(base+'/',{headers:{Cookie:cookie}})).text(),'setup page');
    time=first.expires+1;
    assert.equal((await fetch(base+'/',{headers:{Cookie:cookie}})).status,403);
    await rpc('closeSetup');
    const next=await rpc('openSetup');assert.notEqual(new URL(next.url).hash,url.hash);
    assert.equal((await fetch(new URL(next.url).origin+'/',{headers:{Cookie:cookie}})).status,403);
  } finally {await gateway.close();await new Promise(resolve=>upstream.close(resolve));}
});
