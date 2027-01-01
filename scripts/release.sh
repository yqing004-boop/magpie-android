#!/bin/sh
# 一键发版：编三个包 → 校验 → 推源码与 tag → 建 GitHub Release 传资产。
#
# 用法：
#   scripts/release.sh 1.8.377
#
# 依赖：ANDROID_SDK、gh（已 gh auth login）、git 远程 origin 已配置。
#
# 说明：
#   · 凭据完全交给 gh 和 git 自己的凭据存储处理 —— 脚本里不出现 token，
#     也不把 token 当命令行参数传给任何子进程（旧版本把 token 拼进
#     python sys.argv，本机任何进程都能从 ps 里看到，S18 已修）。
#   · 三个包的命名必须和历史一致：magpie-android-X.Y.Z[-bun|-shell].apk
#     （有的流程会先把文件拷成别的名字再上传，Release 资产名必须是这个）。
set -eu

VER="${1:-}"
if [ -z "$VER" ]; then
    echo "用法：$0 <version_name>　例：$0 1.8.377" >&2
    exit 2
fi

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
: "${ANDROID_SDK:?需要 ANDROID_SDK}"
export ANDROID_SDK

OWNER_REPO="yqing004-boop/magpie-android"
DIST="$ROOT/dist"
TAG="v$VER"

echo "== 1/5 编完整版（101MB 级）"
VERSION_NAME="$VER" sh scripts/build-apk-local.sh
echo "== 2/5 编轻量包（1.3MB）"
VERSION_NAME="$VER" SKIP_KERNEL=1 sh scripts/build-apk-local.sh
echo "== 3/5 取最新自动云编译 bun 内核并编 bun 版（209MB 级）"
if [ "${MAGPIE_USE_LOCAL_BUN:-0}" != "1" ]; then
    sh scripts/fetch-latest-bun-kernel.sh
fi
VERSION_NAME="$VER" BUNDLE_BUN=1 sh scripts/build-apk-local.sh

echo "== 4/5 校验三个包"
for suffix in "" "-bun" "-shell"; do
    f="$DIST/magpie-android-$VER$suffix.apk"
    [ -f "$f" ] || { echo "✗ 缺少 $f" >&2; exit 1; }
    printf "  %-34s %12s bytes  %s\n" "$(basename "$f")" \
        "$(wc -c < "$f" | tr -d ' ')" "$(md5sum "$f" | cut -d' ' -f1)"
done

echo "== 5/5 推源码 + tag，建 Release"
git push origin HEAD:main
git tag -f "$TAG"
git push origin "refs/tags/$TAG"

# 每版 Release 正文末尾固定附上网盘备用下载（用户 2027-01-01 定）。
# 单独写进临时文件再交给 gh：直接管道给 --notes-file 就没法追加了。
NOTES_TMP="$(mktemp)"
trap 'rm -f "$NOTES_TMP"' EXIT
cat "${NOTES:-/dev/stdin}" > "$NOTES_TMP"
cat >> "$NOTES_TMP" <<'NETDISK'

---

**网盘备用下载（打不开 GitHub 时用）**：https://share.feijipan.com/s/ESic3oLj
NETDISK

gh release create "$TAG" \
    --repo "$OWNER_REPO" \
    --title "$VER" \
    --notes-file "$NOTES_TMP" \
    "$DIST/magpie-android-$VER.apk" \
    "$DIST/magpie-android-$VER-bun.apk" \
    "$DIST/magpie-android-$VER-shell.apk"

echo "完成：https://github.com/$OWNER_REPO/releases/tag/$TAG"

# 完整版 / bun 版体积大（101MB / 209MB），发布成功后不在本地留档；
# 只保留轻量包（用户 2026-12-21 定）。gh release create 失败时 set -e 会先退出，
# 走到这里说明三个资产已经传上去了。
rm -f "$DIST/magpie-android-$VER.apk" "$DIST/magpie-android-$VER.apk.idsig" \
      "$DIST/magpie-android-$VER-bun.apk" "$DIST/magpie-android-$VER-bun.apk.idsig"
echo "已删除本地完整版 / bun 版，只留轻量包"
