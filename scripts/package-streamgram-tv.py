#!/usr/bin/env python3
"""Verify signed APK contents and prepare deterministic release assets."""
import hashlib
import json
import os
from pathlib import Path
import re
import tempfile
import shutil
import subprocess
import zipfile

ROOT=Path(__file__).resolve().parents[1]
ABIS=('arm64-v8a','armeabi-v7a','x86_64')

def sha(data):return hashlib.sha256(data).hexdigest()
def metadata():
    text=(ROOT/'app/build.gradle.kts').read_text()
    version=re.search(r'versionName = "([^"]+)"',text).group(1)
    code=int(re.search(r'versionCode = (\d+)',text).group(1))
    return version,code

def verify(apk,abi,configured):
    with zipfile.ZipFile(apk) as z:
        names=set(z.namelist())
        prefix='assets/streamgram/'
        integrity=json.loads(z.read(prefix+'integrity.json'))
        for name,checksum in integrity.items():
            if sha(z.read(prefix+name))!=checksum:raise ValueError('APK resource checksum mismatch: '+name)
        actual=json.loads(z.read(prefix+'build.json'))['configured']
        if actual!=configured:raise ValueError('APK credential variant mismatch')
        env=json.loads(z.read(prefix+'build-environment.json'))
        credentials=[env.get(k,'') for k in ('TELEGRAM_API_ID','TELEGRAM_API_HASH','TMDB_BEARER_TOKEN')]
        if (configured and not all(credentials)) or (not configured and any(credentials)):raise ValueError('APK credential policy mismatch')
        for name in ('libnode.so','libstreamgram_host.so','libc++_shared.so'):
            if f'lib/{abi}/{name}' not in names:raise ValueError('APK missing '+name)
        if any(n.startswith('lib/x86/') for n in names):raise ValueError('Unsupported x86 ABI packaged')
        sdk=Path(os.environ.get('ANDROID_HOME') or '/opt/homebrew/share/android-commandlinetools')
        host='darwin-x86_64' if os.uname().sysname=='Darwin' else 'linux-x86_64'
        readelf=sdk/'ndk/29.0.14206865/toolchains/llvm/prebuilt'/host/'bin/llvm-readelf'
        with tempfile.TemporaryDirectory() as directory:
            for name in ('libnode.so','libstreamgram_host.so','libc++_shared.so'):
                native=Path(directory)/name
                native.write_bytes(z.read(f'lib/{abi}/{name}'))
                segments=subprocess.check_output([str(readelf),'-lW',str(native)],text=True)
                loads=[line.split() for line in segments.splitlines() if line.strip().startswith('LOAD')]
                # Android's 16 KB requirement applies to 64-bit ABIs. The NDK's
                # 32-bit ARM libc++ retains 4 KB alignment.
                # https://developer.android.com/guide/practices/page-sizes
                minimum_alignment=4096 if abi=='armeabi-v7a' else 16384
                if not loads or any(int(line[-1],16)<minimum_alignment for line in loads):
                    raise ValueError(f'Native library has insufficient ELF alignment: {abi}/{name}')
    return True

def certificate_fingerprint(output):
    # Tools identify signers by signature version, SDK range, or "Signer #1".
    # https://android.googlesource.com/platform/build/+/master/tools/releasetools/check_target_files_signatures.py
    fingerprints = {
        value.lower() for value in re.findall(
            r"(?mi)^\s*(?:V\d+(?:\.\d+)?\s+)?Signer[^\r\n]* certificate SHA-256 digest:\s*([0-9a-f]{64})\s*$", output
        )
    }
    if len(fingerprints) != 1:
        raise ValueError('Expected one APK signing certificate; apksigner output:\n' + output)
    return fingerprints.pop()


def main():
    version,code=metadata()
    filename_version=version.replace('+sg.', '.sg.')
    configured=os.environ.get('STREAMGRAM_BUNDLE_CREDENTIALS')=='1'
    suffix='-configured' if configured else ''
    out=ROOT/'build/streamgram-tv/dist'
    shutil.rmtree(out,ignore_errors=True);out.mkdir(parents=True)
    sdk=Path(os.environ.get('ANDROID_HOME') or '/opt/homebrew/share/android-commandlinetools')
    apksigner=sorted((sdk/'build-tools').glob('*/apksigner'))[-1]
    certificates=set()
    for abi in ABIS:
        matches=list((ROOT/'app/build/outputs/apk/full/release').glob(f'*{abi}*.apk'))
        if len(matches)!=1:raise ValueError('Expected exactly one APK for '+abi)
        apk=matches[0]
        verify(apk,abi,configured)
        output=subprocess.check_output([str(apksigner),'verify','--verbose','--print-certs',str(apk)],text=True)
        certificate=certificate_fingerprint(output)
        certificates.add(certificate)
        shutil.copyfile(apk,out/f'Nuvio-StreamGram-TV-{filename_version}-{abi}{suffix}.apk')
    if len(certificates)!=1:raise ValueError('APK signing identities differ')
    info={'version':version,'versionCode':code,'tag':'streamgram-tv-v'+version,'commit':subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip(),'configured':configured,'abis':ABIS,'signerSha256':certificates.pop(),'pins':json.loads((ROOT/'streamgram/tv-versions.json').read_text())}
    (out/f'build-info{suffix}.json').write_text(json.dumps(info,indent=2)+'\n')
    (out/f'SHA256SUMS{suffix}.txt').write_text(''.join(f'{sha(p.read_bytes())}  {p.name}\n' for p in sorted(out.iterdir()) if p.is_file()))
    print('Verified signed APKs and bundled resources for all supported ABIs.')

if __name__=='__main__':main()
