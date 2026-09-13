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
"$SDK_DIR/cmdline-tools/latest/bin/sdkmanager" \
  "platform-tools" "platforms;android-36" "build-tools;36.0.0" > /dev/null

echo "[setup] done. ANDROID_HOME=$SDK_DIR"
