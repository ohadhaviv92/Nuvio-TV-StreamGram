#!/usr/bin/env python3
"""Stage pinned StreamGram assets and Android libnode. No runtime downloads."""
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/streamgram-tv'
ABIS = ('arm64-v8a', 'armeabi-v7a', 'x86_64')

def digest(p):
    with p.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()

def download(pin):
    cache = OUT / 'downloads'
    cache.mkdir(parents=True, exist_ok=True)
    target = cache / pin['sha256']
    if not target.exists() or digest(target) != pin['sha256']:
        temp = target.with_suffix('.tmp')
        with urllib.request.urlopen(pin['url'], timeout=120) as src, temp.open('wb') as dst:
            shutil.copyfileobj(src, dst)
        if digest(temp) != pin['sha256']:
            temp.unlink()
            raise ValueError('Download checksum mismatch')
        temp.replace(target)
    return target

def safe(name):
    if Path(name).is_absolute() or '..' in Path(name).parts or '\\' in name or ':' in name:
        raise ValueError('Unsafe archive path')

def prepare():
    spec = importlib.util.spec_from_file_location('config', ROOT / 'scripts/streamgram-build-config.py')
    config = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(config)
    values = config.build_config(os.environ)
    versions = json.loads((ROOT / 'streamgram/tv-versions.json').read_text())
    server, runtime = download(versions['streamgram']), download(versions['node'])
    stage = OUT / 'stage'
    shutil.rmtree(stage, ignore_errors=True)
    assets = stage / 'assets/streamgram'
    app = assets / 'server'
    app.mkdir(parents=True)
    with tarfile.open(server) as archive:
        for member in archive.getmembers():
            safe(member.name)
            if not (member.isfile() or member.isdir()):
                raise ValueError('Unexpected archive link/special file')
        archive.extractall(app, filter='data')
    metadata = json.loads((app / 'streamgram-release.json').read_text())
    for key in ('version', 'commit'):
        if metadata[key] != versions['streamgram'][key]:
            raise ValueError('StreamGram provenance mismatch')
    # Apply before hashing assets. Fail the build if the pinned server changes incompatibly.
    for patch_name in ('tv-live.patch', 'tv-auth-code.patch'):
        subprocess.run(['patch', '-p1', '-F0', '-f', '-i', str(ROOT / 'streamgram' / patch_name)],
                       cwd=app, check=True)
    web = app / 'public/js'
    shutil.copyfile(ROOT / 'streamgram/tv-embedded.js', web / 'embedded.js')
    # The same phone scans the pairing QR and receives the Telegram code.
    auth = web / 'auth.js'
    source = auth.read_text()
    if source.count('\n  qr();') != 1:
        raise ValueError('Check the Telegram sign-in mode in the pinned web app')
    auth.write_text(source.replace('\n  qr();', '\n  phoneMode();'))
    for p in app.rglob('.gitattributes'):
        p.unlink()
    for p in app.rglob('*'):
        if p.suffix.lower() in ('.node', '.so', '.dll', '.dylib', '.exe'):
            raise ValueError('Unexpected platform-dependent server dependency')
    with zipfile.ZipFile(runtime) as archive:
        for member in archive.namelist():
            safe(member)
            parts = Path(member).parts
            if member.endswith('/libnode.so') or member == 'libnode.so':
                abi = next((a for a in ABIS if a in parts), None)
                if abi:
                    dest = stage / 'jniLibs' / abi / 'libnode.so'
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    dest.write_bytes(archive.read(member))
            elif 'include/node/' in member and not member.endswith('/'):
                relative = member.split('include/node/', 1)[1]
                dest = stage / 'include/node' / relative
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(archive.read(member))
            elif Path(member).name in ('LICENSE', 'LICENSE.md') and 'node_modules' not in member:
                (assets / 'NODE_LICENSE').write_bytes(archive.read(member))
    for abi in ABIS:
        if not (stage / 'jniLibs' / abi / 'libnode.so').exists():
            raise ValueError('Runtime missing ' + abi)
    if not (stage / 'include/node/node.h').exists():
        raise ValueError('Runtime missing Node headers')
    for name in ('tv-bootstrap.cjs', 'tv-gateway.cjs', 'build-environment.cjs', 'tv-versions.json', 'TV-NOTICES.md'):
        shutil.copyfile(ROOT / 'streamgram' / name, assets / name)
    if not (assets / 'NODE_LICENSE').exists():
        shutil.copyfile(download(versions['node']['license']), assets / 'NODE_LICENSE')
    (assets / 'build-environment.json').write_text(json.dumps(values))
    (assets / 'build.json').write_text(json.dumps({'configured':os.environ.get('STREAMGRAM_BUNDLE_CREDENTIALS')=='1', 'node':versions['node']['version']}))
    dependencies=[]
    for p in (app/'node_modules').rglob('package.json'):
        package=json.loads(p.read_text())
        if package.get('name') and package.get('version'):
            dependencies.append({k:package.get(k,'SEE PACKAGE LICENSE') for k in ('name','version','license')})
    (assets/'dependencies.json').write_text(json.dumps(dependencies,indent=2))
    (assets / 'integrity.json').write_text(json.dumps({p.relative_to(assets).as_posix():digest(p) for p in sorted(assets.rglob('*')) if p.is_file()}, indent=2))
    destination = OUT / 'generated'
    shutil.rmtree(destination, ignore_errors=True)
    stage.rename(destination)
    print('Prepared verified Android assets for ' + ', '.join(ABIS))

if __name__ == '__main__':
    prepare()
