#!/usr/bin/env python3
"""Fail unless the APK holds everything its libraries need at run time.

usage: check-apk.py APK DEPS_DIR APP_ASSETS_DIR ABI[,ABI...]
"""
import glob, os, sys, zipfile

apk_path, deps, app_assets, abis = sys.argv[1:5]
apk = zipfile.ZipFile(apk_path)
have = set(apk.namelist())
missing = []
needed = 0
for aar in sorted(glob.glob(os.path.join(deps, "*.aar"))):
    with zipfile.ZipFile(aar) as z:
        for name in z.namelist():
            if name.startswith("assets/") and not name.endswith("/"):
                needed += 1
                if name not in have or apk.read(name) != z.read(name):
                    missing.append(f"{name} (from {os.path.basename(aar)})")
for folder, _, files in os.walk(app_assets):
    for file in files:
        name = "assets/" + os.path.relpath(os.path.join(folder, file), app_assets)
        if name not in have:
            missing.append(name)
for name in ["classes.dex", "resources.arsc", "assets/shaders/vertex_shader_transformation_es2.glsl"] + [
        f"lib/{abi}/{so}" for abi in abis.split(",") for so in ("libffmpeg.so", "libspawn.so")]:
    if name not in have:
        missing.append(name)
if missing or not needed:
    sys.exit("APK is incomplete: " + ", ".join(missing or ["no library assets found"]))
print(f"{os.path.basename(apk_path)}: {needed} library assets present")
