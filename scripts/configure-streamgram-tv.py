#!/usr/bin/env python3
"""Create persistent fork signing material and configure its repository secrets."""
import argparse
import base64
import json
import os
from pathlib import Path
import secrets
import subprocess

ROOT=Path(__file__).resolve().parents[1]
REPO='StreamGram-Apps/Nuvio-TV-StreamGram'

def run():
    parser=argparse.ArgumentParser()
    parser.add_argument('--github',action='store_true')
    parser.add_argument('--properties',type=Path)
    parser.add_argument('--credentials',type=Path)
    args=parser.parse_args()
    directory=Path.home()/'.config/nuvio-streamgram-tv-signing'
    directory.mkdir(parents=True,exist_ok=True,mode=0o700)
    config=directory/'signing.json'
    keystore=directory/'release.jks'
    if not config.exists():
        if keystore.exists():raise SystemExit('Existing keystore found without metadata; restore signing.json before continuing.')
        config.write_text(json.dumps({'alias':'streamgram-tv','password':secrets.token_urlsafe(32)}))
        config.chmod(0o600)
    signing=json.loads(config.read_text())
    if not keystore.exists():
        environment=os.environ|{'SG_SIGNING_PASSWORD':signing['password']}
        subprocess.run(['keytool','-genkeypair','-keystore',str(keystore),'-storepass:env','SG_SIGNING_PASSWORD','-keypass:env','SG_SIGNING_PASSWORD','-alias',signing['alias'],'-keyalg','RSA','-keysize','3072','-validity','10000','-dname','CN=Nuvio StreamGram TV, O=StreamGram'],env=environment,check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        keystore.chmod(0o600)
    # App client configuration only; never copy a developer's signing/SDK/telemetry settings.
    allowed=('NUVIO_SUPABASE_URL','NUVIO_SUPABASE_ANON_KEY','TMDB_API_KEY','TRAKT_CLIENT_ID','TRAKT_CLIENT_SECRET','MDBLIST_CLIENT_ID','SIMKL_CLIENT_ID')
    properties={}
    if args.properties:
        for line in args.properties.read_text().splitlines():
            key,separator,value=line.partition('=')
            if separator and key.strip() in allowed:properties[key.strip()]=value.strip()
    public_text='\n'.join(f'{k}={v}' for k,v in properties.items())+'\n'
    local=public_text+f'sdk.dir=/opt/homebrew/share/android-commandlinetools\nNUVIO_RELEASE_STORE_FILE={keystore}\nNUVIO_RELEASE_KEY_ALIAS={signing["alias"]}\nNUVIO_RELEASE_STORE_PASSWORD={signing["password"]}\nNUVIO_RELEASE_KEY_PASSWORD={signing["password"]}\n'
    (ROOT/'local.properties').write_text(local)
    (ROOT/'local.properties').chmod(0o600)
    if args.github:
        values={'NUVIO_RELEASE_KEYSTORE_BASE64':base64.b64encode(keystore.read_bytes()).decode(),'NUVIO_RELEASE_KEY_ALIAS':signing['alias'],'NUVIO_RELEASE_STORE_PASSWORD':signing['password'],'NUVIO_RELEASE_KEY_PASSWORD':signing['password'],'NUVIO_TV_LOCAL_PROPERTIES_BASE64':base64.b64encode(public_text.encode()).decode()}
        if args.credentials:
            credential_names={'TELEGRAM_API_ID':'STREAMGRAM_TELEGRAM_API_ID','TELEGRAM_API_HASH':'STREAMGRAM_TELEGRAM_API_HASH','TMDB_BEARER_TOKEN':'STREAMGRAM_TMDB_BEARER_TOKEN'}
            for line in args.credentials.read_text().splitlines():
                key,sep,value=line.partition('=')
                if sep and key.strip() in credential_names:values[credential_names[key.strip()]]=value.strip().strip('\"\'')
        for name,value in values.items():
            subprocess.run(['gh','secret','set',name,'--repo',REPO],input=value,text=True,check=True)
        print('Configured repository build/signing secrets; values not logged.')
    print('Signing backup directory: '+str(directory))

if __name__=='__main__':run()
