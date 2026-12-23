#!/usr/bin/env python3
"""Publish verified assets without moving tags or silently publishing drafts."""
import argparse
from streamgram_channels import validate_channel
import json
import os
from pathlib import Path
import subprocess
import tempfile

ROOT=Path(__file__).resolve().parents[1]

def gh(*args,check=True):
    return subprocess.run(['gh',*args],cwd=ROOT,text=True,capture_output=True,check=check)

def publish(mode):
    repository=os.environ['GITHUB_REPOSITORY']
    commit=os.environ['GITHUB_SHA']
    configured=os.environ.get('STREAMGRAM_BUNDLE_CREDENTIALS')=='1'
    suffix='-configured' if configured else ''
    dist=ROOT/'build/streamgram-tv/dist'
    info=json.loads((dist/f'build-info{suffix}.json').read_text())
    if info['commit']!=commit:raise ValueError('Build source mismatch')
    tag=info['tag']
    beta=validate_channel(info)
    # Existing tags must always resolve to this exact source commit.
    ref=gh('api',f'repos/{repository}/git/ref/tags/{tag}',check=False)
    if ref.returncode==0:
        subprocess.run(['git','fetch','origin','tag',tag],cwd=ROOT,check=True,stdout=subprocess.DEVNULL)
        target=subprocess.check_output(['git','rev-parse',tag+'^{}'],cwd=ROOT,text=True).strip()
        if target!=commit:raise ValueError('Existing release tag points to different source')
    existing=gh('api',f'repos/{repository}/releases/tags/{tag}',check=False)
    if existing.returncode==0:
        release=json.loads(existing.stdout)
        if release['prerelease'] != beta:raise ValueError('Existing release channel differs')
        if release['draft']!=(mode=='draft'):raise ValueError('Existing release visibility differs; change it explicitly in GitHub')
        gh('release','upload',tag,*map(str,sorted(dist.iterdir())),'--clobber','--repo',repository)
        print('Uploaded matching-source release assets.')
        return
    # Every new version must install over every previously distributed version.
    releases=json.loads(gh('api',f'repos/{repository}/releases?per_page=100').stdout)
    for release in releases:
        for asset in release.get('assets',[]):
            if asset['name'].startswith('build-info') and asset['name'].endswith('.json'):
                old=json.loads(gh('api',f'repos/{repository}/releases/assets/{asset["id"]}','-H','Accept: application/octet-stream').stdout)
                if int(old.get('versionCode',0))>=info['versionCode']:
                    raise ValueError('Increase versionCode above every existing fork release before creating a new version')
    notes='''Nuvio StreamGram TV with bundled StreamGram and Node.\n\nInstall the APK matching your TV CPU. APKs ending in -configured include Telegram/TMDB build credentials; other APKs collect them during setup. Configured credentials can be extracted from the APK. Both variants share one installation identity and preserve private sessions on update.\n\nEnable StreamGram in Settings → Integrations → StreamGram. Scan the setup QR with your phone on the same Wi-Fi; complete setup and connect Telegram on your phone.\n\nSee STREAMGRAM-TV.md for setup, source pins, signing, and validation. Automated checks do not establish real-account playback or physical-TV compatibility.\n'''
    with tempfile.NamedTemporaryFile('w',suffix='.md') as f:
        f.write(notes);f.flush()
        args=['release','create',tag,'--repo',repository,'--target',commit,'--title','Nuvio StreamGram TV '+info['version'],'--notes-file',f.name]
        if mode=='draft':args+=['--draft']
        if beta:args+=['--prerelease']
        elif mode=='publish':args+=['--latest']
        gh(*args,*map(str,sorted(dist.iterdir())))
    print('Created '+mode+' release.')

if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('mode',choices=['draft','publish']);publish(parser.parse_args().mode)
