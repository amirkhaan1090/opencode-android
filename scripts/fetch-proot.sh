#!/usr/bin/env bash
# Fetches Termux's aarch64 proot + its two libs, renames/patches them so Android packages them as
# native libs (the only place an app may exec binaries from on Android 10+), into app/src/main/jniLibs/arm64-v8a.
set -euo pipefail
OUT="$(cd "$(dirname "$0")/.." && pwd)/app/src/main/jniLibs/arm64-v8a"
BASE=https://packages-cf.termux.dev/apt/termux-main
WORK=$(mktemp -d); cd "$WORK"
pip install -q patchelf >/dev/null 2>&1 || true
PE=$(command -v patchelf || echo "$HOME/.local/bin/patchelf")
curl -fsSL "$BASE/dists/stable/main/binary-aarch64/Packages" -o Packages
for p in proot libtalloc libandroid-shmem; do
  fn=$(awk -v P="$p" '$0=="Package: "P{f=1} f&&/^Filename:/{print $2; exit}' Packages)
  curl -fsSL "$BASE/$fn" -o "$p.deb"
  python3 - "$p" <<'PY'
import sys, tarfile, io
p = sys.argv[1]; b = open(p + ".deb", "rb").read(); i = 8
while i < len(b):
    name = b[i:i+16].decode().strip(); size = int(b[i+48:i+58].decode().strip())
    data = b[i+60:i+60+size]; i += 60 + size + (size % 2)
    if name.startswith("data.tar"): tarfile.open(fileobj=io.BytesIO(data)).extractall(p)
PY
done
U=data/data/com.termux/files/usr
mkdir -p "$OUT"
cp proot/$U/bin/proot            "$OUT/libproot.so"
cp proot/$U/libexec/proot/loader "$OUT/libproot-loader.so"
cp libtalloc/$U/lib/libtalloc.so.2.*   "$OUT/libtalloc.so"
cp libandroid-shmem/$U/lib/libandroid-shmem.so "$OUT/libandroid-shmem.so"
"$PE" --replace-needed libtalloc.so.2 libtalloc.so "$OUT/libproot.so"
"$PE" --remove-rpath "$OUT/libproot.so"
"$PE" --set-soname libtalloc.so "$OUT/libtalloc.so"
chmod 755 "$OUT"/*.so
ls -la "$OUT"
