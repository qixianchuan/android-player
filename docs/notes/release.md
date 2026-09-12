# 发布流程（R28）

## 签名
- keystore：`keystore/release.keystore`（**不入库**，gitignore 覆盖 `keystore/`）
- 凭据：`local.properties`（gitignored）四项：`RELEASE_STORE_FILE / RELEASE_STORE_PASSWORD / RELEASE_KEY_ALIAS / RELEASE_KEY_PASSWORD`
- `app/build.gradle.kts` 读 local.properties 组装 signingConfigs；未配置时 release 回退未签名（CI 场景）

## 构建
- `gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`
- minifyEnabled 暂为 false：media3 自带 consumer rules，但 ijk/Cast 组合的混淆回归需真机全功能冒烟后再开启（届时从 proguard-android-optimize.txt 起步）

## 发布检查清单
- [x] debug + release 双构建通过
- [ ] 真机全功能冒烟（连播/滤镜/下载/投屏/直播/EQ/截图）
- [ ] 混淆开启回归（后续版本）
- [ ] versionCode 递增 + tag
