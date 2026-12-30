#!/usr/bin/env python3
"""Put dex and native libraries into aapt2's output, keeping stored entries 4-byte aligned."""
import sys, zipfile, glob, os
base, out, dexdir, libdir, abis = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4], sys.argv[5].split(",")
entries = []
with zipfile.ZipFile(base) as z:
    for i in z.infolist():
        entries.append((i.filename, z.read(i), i.compress_type))
for d in sorted(glob.glob(dexdir + "/*.dex")):
    entries.append((os.path.basename(d), open(d, "rb").read(), zipfile.ZIP_DEFLATED))
for abi in abis:
    for so in ("libffmpeg.so", "libspawn.so"):
        entries.append((f"lib/{abi}/{so}", open(f"{libdir}/{abi}/{so}", "rb").read(), zipfile.ZIP_DEFLATED))
with open(out, "wb") as f, zipfile.ZipFile(f, "w") as z:
    for name, data, kind in entries:
        if name == "resources.arsc" or name.endswith((".png", ".ttf", ".otf")):
            kind = zipfile.ZIP_STORED
        info = zipfile.ZipInfo(name, date_time=(1981, 1, 1, 0, 0, 0))
        info.compress_type = kind
        info.external_attr = 0o644 << 16
        if kind == zipfile.ZIP_STORED:
            # local header is 30 bytes + name + extra; pad the extra field to align the data
            start = f.tell() + 30 + len(name.encode())
            pad = (4 - start % 4) % 4
            if pad:
                pad += 4
                info.extra = (0xd935).to_bytes(2, "little") + (pad - 4).to_bytes(2, "little") + bytes(pad - 4)
        z.writestr(info, data, compresslevel=9 if kind == zipfile.ZIP_DEFLATED else None)
with zipfile.ZipFile(out) as z, open(out, "rb") as f:
    for i in z.infolist():
        if i.compress_type == zipfile.ZIP_STORED:
            f.seek(i.header_offset + 26); n = int.from_bytes(f.read(2), "little"); e = int.from_bytes(f.read(2), "little")
            assert (i.header_offset + 30 + n + e) % 4 == 0, i.filename
