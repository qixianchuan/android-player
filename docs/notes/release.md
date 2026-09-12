# 发布流程（R28）

## 签名
- keystore：`keystore/release.keystore`（**不入库**，gitignore 覆盖 `keystore/`）
- 凭据：`local.properties`（gitignored）四项：`RELEASE_STORE_FILE / RELEASE_STORE_PASSWORD / RELEASE_KEY_ALIAS / RELEASE_KEY_PASSWORD`
- `app/build.gradle.kts` 读 local.properties 组装 signingConfigs；未配置时 release 回退未签名（CI 场景）

## 构建
- `gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`（未配置签名时回退未签名 APK）
- R37 混淆已开启（R8 + shrinkResources）：keep 规则见 `app/proguard-rules.pro`（ijk JNI 边界 + 行号保留）；
  自有代码无反射/JNI/Parcelable（内核选择是编译期常量），media3/play-services 自带 consumer rules
- **mapping.txt 归档**：`app/build/outputs/mapping/release/mapping.txt`，每次发版必须随版本留存，否则混淆后崩溃堆栈无法回溯
- 已知警告（无功能影响）：R8 解析 Kotlin metadata 报 warning——Kotlin 2.2.10 比 AGP 8.9.1 内置 R8 新，
  仅损失 Kotlin 元数据级优化；AGP 升级时自愈

## Lint 基线（R41）
- `lintDebug` 已设 `abortOnError = true` + 基线 `app/lint-baseline.xml`：存量 65 处 media3 `@UnstableApi` 锁进基线，**新增** lint Error 仍会拦截构建
- 基线随代码进版本库；修掉一处后基线里对应条目失效即可（lint 自动忽略已修复条目）
- 已修复：PipController NewApi（API 31 分支）、下载服务通知 MissingPermission（checkSelfPermission）、Manifest touchscreen optional
- 注意：`@file:OptIn(UnstableApi)` 对 AGP lint 无效（反而每文件多报 1 个 error），基线才是正解

## 发布检查清单
- [x] debug + release 双构建通过
- [ ] 真机全功能冒烟（连播/滤镜/下载/投屏/直播/EQ/截图；混淆开启后的首轮冒烟重点：ijk 内核播放、Cast 投屏）
- [x] 混淆开启回归（R37 代码侧：R8 全量跑通 + keep 规则就位；真机行为回归并入上行冒烟项）
- [ ] versionCode 递增 + tag
