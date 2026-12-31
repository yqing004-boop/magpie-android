#!/bin/sh
# Fetch the newest cloud-built bun kernel from GitHub Actions artifacts.
# Artifacts are private to the repository and are never published to Releases.
# Usage: scripts/fetch-latest-bun-kernel.sh [destination]
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
REPO="${MAGPIE_PREBUILD_REPO:-yqing004-boop/magpie-android}"
DEST="${1:-$ROOT/app/src/main/assets/bin/magpie-bun.bin}"
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

command -v gh >/dev/null 2>&1 || { echo "需要 gh CLI（已登录）或用 GitHub Actions 页面下载 artifact" >&2; exit 2; }

if [ -n "${MAGPIE_PREBUILD_ARTIFACT_ID:-}" ]; then
  ARTIFACT_ID="$MAGPIE_PREBUILD_ARTIFACT_ID"
else
  JSON=$(gh api "repos/$REPO/actions/artifacts?per_page=100")
  ARTIFACT_ID=$(printf '%s' "$JSON" | python3 -c '
import json,sys,re
xs=json.load(sys.stdin).get("artifacts",[])
vs=[]
for x in xs:
 if x.get("expired"): continue
 m=re.fullmatch(r"magpie-bun-kernel-(\d+(?:\.\d+)+)",x.get("name",""))
 if m: vs.append((tuple(map(int,m.group(1).split("."))),int(x["id"])))
print(max(vs)[1] if vs else "")
')
fi
[ -n "$ARTIFACT_ID" ] || { echo "还没有 magpie-bun-kernel-* 的云编译 artifact" >&2; exit 1; }

gh api "repos/$REPO/actions/artifacts/$ARTIFACT_ID/zip" > "$TMP/kernel.zip"
python3 - "$TMP/kernel.zip" "$TMP" <<'PY'
import sys, zipfile
archive, out_dir = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(archive) as z:
    for name in ("magpie-bun.bin", "kernel-info.json"):
        try:
            data = z.read(name)
        except KeyError:
            raise SystemExit("artifact 缺少 " + name)
        open(out_dir + "/" + name, "wb").write(data)
PY
python3 - "$TMP/kernel-info.json" "$TMP/magpie-bun.bin" <<'PY'
import hashlib, json, sys
info=json.load(open(sys.argv[1],encoding='utf-8'))
h=hashlib.sha256(open(sys.argv[2],'rb').read()).hexdigest()
if info.get('sha256') != h: raise SystemExit('sha256 mismatch: '+h+' != '+str(info.get('sha256')))
if info.get('kind') != 'bun-patched-android-arm64': raise SystemExit('unexpected kernel kind')
print('kernel',info.get('version'),'commit',info.get('source_commit'),'sha256',h)
PY
mkdir -p "$(dirname "$DEST")"
cp "$TMP/magpie-bun.bin" "$DEST.tmp"
chmod 755 "$DEST.tmp"
mv "$DEST.tmp" "$DEST"
cp "$TMP/kernel-info.json" "$DEST.info.json"
echo "已更新 $DEST <- artifact $ARTIFACT_ID"
