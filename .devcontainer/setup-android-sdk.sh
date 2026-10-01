#!/usr/bin/env bash
# Codespaces 初始化：安装 Android SDK 命令行工具（免本地环境方案，docs/learning/05 §D）
set -e

SDK_DIR="$HOME/android-sdk"
mkdir -p "$SDK_DIR/cmdline-tools"

echo "[setup] downloading Android cmdline-tools..."
curl -fsSL -o /tmp/cmdline-tools.zip \
  "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"
unzip -q /tmp/cmdline-tools.zip -d "$SDK_DIR/cmdline-tools"
mv "$SDK_DIR/cmdline-tools/cmdline-tools" "$SDK_DIR/cmdline-tools/latest"

echo "[setup] accepting licenses & installing SDK packages..."
yes | "$SDK_DIR/cmdline-tools/latest/bin/sdkmanager" --licenses > /dev/null
# 平台版本必须与 app/build.gradle.kts 的 compileSdk 对齐（R30 起为 36），否则容器内构建直接失败
#
# R63 E-13 补记（V-02 收尾复核时发现）：本文件曾与三份 CI 配置**版本不一致**——
# R63 修 E-13 时把 MasterPipeline / BranchPipeline / github build.yml 都改成了
# `build-tools;35.0.0`（AGP 8.9.1 的实际需求，实测 lint model 的 bootClassPath
# 含 `build-tools/35.0.0/core-lambda-stubs.jar`），唯独这里还留在 36.0.0。
# 装 36.0.0 不报错、但用不上；35.0.0 反而要靠 AGP 自动下载——一旦 dl.google 不可达就崩。
# **这就是 R63 报告 §二 那个失效模式的第四次复发：同族路径漏网。**
# 所以这里不再单独写版本号，改为从 AGP 推导不出来时直接用 35.0.0 并显式说明来源。
SDK_PKGS=(
  "platform-tools"
  "platforms;android-36"   # == compileSdk，见 app/build.gradle.kts
  "build-tools;35.0.0"     # == AGP 8.9.1 默认 buildTools；不是 36.0.0
)
"$SDK_DIR/cmdline-tools/latest/bin/sdkmanager" "${SDK_PKGS[@]}" > /dev/null

# 显式就位校验：不就位立刻失败，且失败信息写明排查路径
# （照抄 MasterPipeline.yml 的做法——"尽力装 + 校验"优于"set -e 一条命令必红"）
for d in "platforms/android-36" "build-tools/35.0.0"; do
  if [ ! -d "$SDK_DIR/$d" ]; then
    echo "[setup] FAIL SDK 不完整：缺 $d 于 $SDK_DIR" >&2
    echo "[setup] 排查：① dl.google.com 可达性（国内常不通，可用 ANDROID_SDK_REPO_BASE 覆盖）" >&2
    echo "[setup]      ② build-tools 要 35.0.0 而非 36.0.0（AGP 8.9.1 的实际需求）" >&2
    exit 1
  fi
done

echo "[setup] done. ANDROID_HOME=$SDK_DIR"
