#!/usr/bin/env python3
"""Exercise bundled phone setup and lifecycle without contacting Telegram or using an account."""
import http.cookiejar
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
import uuid

ROOT=Path(__file__).resolve().parents[1]
SCRIPT=ROOT/'build/streamgram-tv/generated/assets/streamgram/tv-bootstrap.cjs'

def main():
    opener=urllib.request.build_opener(urllib.request.ProxyHandler({}),urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
    def request(url,payload=None,headers=None):
        headers={'Content-Type':'application/json',**(headers or {})}
        req=urllib.request.Request(url,data=json.dumps(payload).encode() if payload is not None else None,headers=headers)
        try:
            with opener.open(req,timeout=20) as response:
                raw=response.read()
                return response.status,json.loads(raw) if response.headers.get_content_type()=='application/json' else raw
        except urllib.error.HTTPError as error:return error.code,json.loads(error.read())
    with tempfile.TemporaryDirectory() as directory:
        home=Path(directory)
        secret=uuid.uuid4().hex
        (home/'launch.json').write_text(json.dumps({'secret':secret}))
        def start():
            child=subprocess.Popen(['node',str(SCRIPT)],env=os.environ|{'NUVIO_SG_DATA':directory},stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
            for _ in range(160):
                time.sleep(.25)
                try:state=json.loads((home/'state.json').read_text())
                except (FileNotFoundError,json.JSONDecodeError):continue
                if state.get('nonce')!=secret:continue
                if state['phase']=='failed':stop(child);raise RuntimeError(state['error'])
                if state['phase']=='running':return child
            stop(child);raise RuntimeError('Bundled server startup timed out')
        def stop(child):
            child.terminate()
            try:child.wait(timeout=5)
            except subprocess.TimeoutExpired:child.kill();child.wait()
        def rpc(payload):return request('http://127.0.0.1:8771/rpc',payload,{'X-Nuvio-Host':secret})[1]
        child=start()
        try:
            setup=rpc({'action':'openSetup'})
            if 'url' not in setup:raise RuntimeError('No local setup address is available')
            pair_url,token=setup['url'].split('#',1)
            origin=pair_url.rsplit('/',1)[0]
            assert request(pair_url,{'token':'invalid'},{'Origin':origin})[0]==403
            assert request(pair_url,{'token':token},{'Origin':origin})[0]==200
            flags=request(origin+'/tv/bootstrap')[1]
            assert set(flags)=={'apiIdConfigured','apiHashConfigured','tmdbConfigured'}
            assert all(isinstance(value,bool) for value in flags.values())
            synthetic={'apiId':'12345','apiHash':'a'*32,'tmdbBearerToken':'synthetic-not-a-real-token','publicUrl':'http://127.0.0.1:8770','adminProtection':True,'adminPassword':'synthetic-admin-password'}
            assert request(origin+'/setup/initialize',synthetic,{'Origin':origin})[0]==200
            assert request(origin+'/setup/admin-status')[0]==200
            assert request(origin+'/tv/control')[1]==[]
            assert request(origin+'/tv/control',{'action':'restart'})[0]==200
            assert request(origin+'/setup/status')[1]['managementInitialized']
            if request(origin+'/tv/control')[0]==401:
                assert request(origin+'/admin/login',{'password':'synthetic-admin-password'})[0]==200
            assert request(origin+'/tv/control',{'action':'stop'})[0]==200
            assert b'Start server' in request(origin+'/')[1]
            assert request(origin+'/tv/start',{})[0]==200
            assert request(origin+'/setup/status')[1]['managementInitialized']
            rpc({'action':'closeSetup'})
        finally:stop(child)
        secret=uuid.uuid4().hex
        (home/'launch.json').write_text(json.dumps({'secret':secret}))
        opener=urllib.request.build_opener(urllib.request.ProxyHandler({}),urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
        child=start()
        try:
            pair_url,token=rpc({'action':'openSetup'})['url'].split('#',1)
            origin=pair_url.rsplit('/',1)[0]
            assert request(pair_url,{'token':token},{'Origin':origin})[0]==200
            assert request(origin+'/tv/control',{'action':'stop'})[0]==401
            assert request(origin+'/embedded/addon?source=tv')[0]==401
            assert request(origin+'/admin/login',{'password':'synthetic-admin-password'})[0]==200
            assert request(origin+'/tv/control')[0]==200
            assert request(origin+'/tv/control',{'action':'select','id':'unknown'})[0]==400
            assert json.loads((home/'state.json').read_text())['manifestUrl'] is None
        finally:stop(child)
    print('Bundled setup smoke passed: phone pairing, protected setup, phone server controls, persistence, and admin unlock after restart. No Telegram account used.')

if __name__=='__main__':main()
