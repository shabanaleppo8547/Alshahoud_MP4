#!/usr/bin/env python3
"""Download the libraries named in deps.lock and check each against its recorded digest.

usage: fetch.py OUTDIR
"""
import hashlib, os, sys, time, urllib.error, urllib.request

REPOS = ["https://dl.google.com/android/maven2", "https://repo1.maven.org/maven2",
         "https://plugins.gradle.org/m2"]


def download(path):
    for attempt in range(3):
        for repo in REPOS:
            try:
                with urllib.request.urlopen(f"{repo}/{path}", timeout=90) as response:
                    return response.read()
            except urllib.error.URLError:
                continue
        time.sleep(10 * (attempt + 1))
    raise SystemExit("not found: " + path)


out = sys.argv[1]
os.makedirs(out, exist_ok=True)
here = os.path.dirname(os.path.abspath(__file__))
for line in open(os.path.join(here, "deps.lock")):
    coordinate, kind, digest = line.split()
    group, artifact, version = coordinate.split(":")
    name = f"{artifact}-{version}.{kind}"
    target = os.path.join(out, name)
    data = open(target, "rb").read() if os.path.isfile(target) else None
    if data is None or (digest != "-" and hashlib.sha256(data).hexdigest() != digest):
        data = download(f"{group.replace('.', '/')}/{artifact}/{version}/{name}")
    actual = hashlib.sha256(data).hexdigest()
    if digest != "-" and actual != digest:
        raise SystemExit(f"digest mismatch for {coordinate}: {actual}")
    open(target, "wb").write(data)
    print(coordinate, actual)
