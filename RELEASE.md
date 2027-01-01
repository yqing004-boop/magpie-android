# 发布说明

发版说明的正式位置是 GitHub Release；App 内「本版更新」与公开 Release 页保持一致。

- 最新版：https://github.com/yqing004-boop/magpie-android/releases/latest
- 全部版本：https://github.com/yqing004-boop/magpie-android/releases
- App 内查看：⋮ → 设置 → 关于 → 本版更新

## 发布流程（维护者）

### 1. 更新内核并核对固定哈希

- 完整版内核 `app/src/main/assets/bin/magpie.bin`：从上游最新版
  `https://usemagpie.ai/api/latest` 的 `magpie-cli-android-arm64` 下载并核对 `sha256`。
- 内置 bun 版内核 `app/src/main/assets/bin/magpie-bun.bin`：运行
  `sh scripts/fetch-latest-bun-kernel.sh` 获取最新 GitHub Actions artifact
  （`magpie-bun-kernel-<version>`；脚本会校验 sha256 与 kind）。没有新 artifact 时，
  先在 Actions 手动触发 `Build Android kernel`（只上传 artifact，不发布 Release 资产）。
- 把两个内核的 sha256 写入 `scripts/pinned-hashes.txt`；构建脚本会校验不一致并退出。
- bun 运行时固定使用 `/tmp/bun-1.5.0`（`BUN_BIN`）。

### 2. 更新版本号与文案

- 本地开发用 `VERSION_NAME=<当前已装版本>-dev.N`；正式发布时去掉 `-dev` 并升正常版本号。
- `WhatsNew.java`：把本版 dev 条目合并成一个正式版 versionCode 条目（如 `1.8.544` 对应
  `18544000`），删掉旧 dev 条目；新文案补齐英/俄/韩翻译并重新生成：
  `python3 /root/workspace/i18n-work/gen_i18n.py`。
- `version.json` 由构建脚本按 `VERSION_NAME` 自动更新。

### 3. 构建三个包（不用 Gradle）

```sh
cd /root/workspace/magpie-android
ANDROID_SDK=/root/android-sdk VERSION_NAME=X.Y.Z sh scripts/build-apk-local.sh
ANDROID_SDK=/root/android-sdk VERSION_NAME=X.Y.Z SKIP_KERNEL=1 sh scripts/build-apk-local.sh
ANDROID_SDK=/root/android-sdk VERSION_NAME=X.Y.Z BUNDLE_BUN=1 BUN_BIN=/tmp/bun-1.5.0 sh scripts/build-apk-local.sh
```

构建脚本会做变体自检（完整版 assets=True；bun 版 lib=True、bun=True；轻量包全 False）。
脚本输出 `dist/magpie-android-X.Y.Z[-bun|-shell].apk`。

### 4. 校验与交付

- 三个包 versionCode / versionName 一致；签名指纹与发布钥
  `b7662bc979aa4efe3618b6ade5537134e7af2480475619f0e844db9e8ad1c40a` 一致。
- `classes.dex` 三包一致；完整版含 `assets/bin/magpie.bin`；bun 版含
  `lib/arm64-v8a/libmagpie.so` + `libmagpiebun.so`；轻量包不含内核。
- 复制三包到 `/sdcard/Download/DSH-Go/Magpie-agent-X.Y.Z*.apk` 并核对字节/md5。

### 5. 正式发布

```sh
git add -A && git commit
git tag vX.Y.Z
git push origin HEAD:main
git push origin refs/tags/vX.Y.Z
gh release create vX.Y.Z --repo yqing004-boop/magpie-android \
  --title "X.Y.Z：一句话摘要" --notes-file RELEASE-X.Y.Z.md \
  dist/magpie-android-X.Y.Z.apk \
  dist/magpie-android-X.Y.Z-bun.apk \
  dist/magpie-android-X.Y.Z-shell.apk
```

- Release 正文只用本次更新，不列往期、不写测试细节、不写「AI 辅助完成」；中英双语，
  英文段注明 AI 翻译可能有误。
- Release 正文**末尾固定附网盘备用下载**：`https://share.feijipan.com/s/ESic3oLj`
  （`scripts/release.sh` 会自动追加，手工建 Release 时别忘了抄上）。
- 不要在正式发布前把新的 `version.json` 单独推到 main：旧版 App（≤1.8.423）会读 main
  上的 `version.json`，提前推送会提示未发布的版本。main、tag、Release 一起发。

### 6. 同步私有仓库

```sh
cd /tmp/bake-wt13
sh scripts/sync-src.sh
cp /root/workspace/magpie-android/RELEASE-X.Y.Z.md docs/releases/
# 更新 dist-sha256/APK-SHA256.md（三包大小/md5/sha256）与 memory/magpie-android.md
git add -A && git commit -m "发布记录：X.Y.Z" && git push origin main
```

### 7. 清理

发布确认成功后，删除 `dist` 里的旧 dev/历史包、`build-local/`、旧 `RELEASE-*.md`；
完整版/bun 版可由发布记录复现，保留轻量包和下载目录三包即可。不要清理 `/tmp/bake-wt13`。

## 发版检查清单

- [ ] 完整版与 bun 版内核已更新到同一版本并写入 `pinned-hashes.txt`
- [ ] 三个包都出了，变体自检全绿
- [ ] 三包 versionName / versionCode 一致、签名一致、classes.dex 一致
- [ ] 只有内置 bun 版 targetSdk 34，另外两个 targetSdk 28
- [ ] `WhatsNew` 已合并为正式版条目，四语言 i18n 已重新生成
- [ ] 三包已复制到 `/sdcard/Download/DSH-Go/` 并核对 md5
- [ ] GitHub Release 三资产齐全，私有仓库记录与项目记忆已推送
- [ ] 工作区旧构建与旧发布说明已清理
