#!/usr/bin/env python3
"""Pinned official dependencies for Lab; no owner values, audio or runtime download."""
import hashlib, json, pathlib, tarfile, urllib.request
ROOT=pathlib.Path(__file__).resolve().parent.parent
OUT=ROOT/'.local/hearing'
LOCK=json.loads((ROOT/'scripts/hearing_models.lock.json').read_text())
def digest(p):
    with p.open('rb') as f: return hashlib.file_digest(f,'sha256').hexdigest()
def fetch(url, sha, dest):
    if dest.exists() and digest(dest)==sha:return
    dest.parent.mkdir(parents=True,exist_ok=True)
    temp=dest.with_suffix(dest.suffix+'.partial')
    try:
        with urllib.request.urlopen(url, timeout=90) as r, temp.open('wb') as f:
            while block:=r.read(1024*1024):f.write(block)
        if digest(temp)!=sha:raise RuntimeError('Dependency checksum mismatch: '+dest.name)
        temp.replace(dest)
    finally:temp.unlink(missing_ok=True)
for item in LOCK['runtime']:fetch(item['url'],item['sha256'],OUT/item['path'])
archive=OUT/'russian-asr.tar.bz2'
if not all((OUT/'assets/hearing'/m['name']).exists() and digest(OUT/'assets/hearing'/m['name'])==m['sha256'] for m in LOCK['models']):
    fetch(LOCK['model_archive']['url'],LOCK['model_archive']['sha256'],archive)
    with tarfile.open(archive) as t:
        for m in LOCK['models']:
            target=OUT/'assets/hearing'/m['name'];target.parent.mkdir(parents=True,exist_ok=True)
            member=t.getmember(LOCK['model_archive']['directory']+'/'+m['name'])
            if not member.isfile() or member.size>120_000_000:raise RuntimeError('Invalid model member')
            with t.extractfile(member) as source,target.open('wb') as dest:
                while block:=source.read(1024*1024):dest.write(block)
            if digest(target)!=m['sha256']:raise RuntimeError('Model checksum mismatch')
print('Hearing official dependencies: SHA-256 PASS')
