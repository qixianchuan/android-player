# AndroidPlayer

通用 Android 视频播放器（本地视频 + 网络 URL 全能播放）。

- **技术栈**：Kotlin + Android View 体系
- **主内核**：Media3 / ExoPlayer（进阶引入 ijkplayer 作为第二内核）
- **当前阶段**：🚧 V0.1 编码期（学习阶段 R1~R10 已完结）

## 工程现状（V0.1 最小可播）

- `app/`：Kotlin + Media3（ExoPlayer 1.4.1），主界面三按钮播放 MP4/HLS/DASH 公开测试流
- `gradle/libs.versions.toml`：依赖版本目录
- `.devcontainer/`：GitHub Codespaces 配置（打开即自动装 Android SDK，免本地环境）
- `.github/workflows/build.yml`：push 自动云编译，APK 在 Actions artifact 下载（可再传 Appetize 浏览器实测）

### 云端开发用法

1. 把仓库推到 GitHub（Gitee 保留同步）→ 仓库页点 **Code → Codespaces → Create**
2. 容器就绪后终端直接 `./gradlew assembleDebug`
3. 或什么都不做：每次 push 触发 Actions 云编译，Artifacts 里下载 `debug-apk`

## 目录结构

```
docs/
├── ROADMAP.md          # 开发路线图（V0.1 ~ V0.5 迭代规划）
└── learning/           # 学习文档体系（当前主线）
    ├── README.md               # 学习总览：方法论 + 循环工作模式 + 索引
    ├── 01-音视频基础概念.md      # 流水线/封装编码/硬软解/流媒体协议/渲染
    ├── 02-Media3核心API精讲.md   # Player/MediaItem/PlayerView、状态机、生命周期
    ├── 03-开源播放器源码阅读指南.md # 三层架构 + dkplayer/GSY/iPlayer/ijkplayer 读法
    ├── 04-10轮学习迭代计划.md    # R1~R10 目标/产出/验收 + 进度追踪
    ├── 05-在线测试与实验方案.md   # 免本地环境的实验：测试流/Appetize/云编译
    └── 99-问题清单.md           # 疑问闭环记录
```

## 学习进度

| 轮次 | 主题 | 状态 |
|---|---|---|
| R1 | 播放流水线与基础概念 | ✅ |
| R2 | Media3 三大件 | ✅ |
| R3 | 状态机/事件/生命周期 | ✅ |
| R4 | 媒体源与流媒体协议 | ✅ |
| R5~R10 | 开源源码精读 → 架构设计 → 专题储备 → 复盘 | ✅（学习阶段完结） |

详见 [docs/learning/04-10轮学习迭代计划.md](docs/learning/04-10轮学习迭代计划.md)。

## 工作模式

**边学习 · 边规划 · 边迭代**：每轮按"学习输入 → 免环境实验 → 文档沉淀 → 规划反哺"循环推进，
所有产出沉淀在 `docs/learning/`，攒批提交（约每 2~3 轮一次）。

## 参考项目

- [androidx/media](https://github.com/androidx/media)（Media3 官方）
- [GSYVideoPlayer](https://github.com/CarGuo/GSYVideoPlayer)（gitee 同名）
- [dkplayer](https://github.com/doukoo/dkplayer)
- [ijkplayer](https://github.com/bilibili/ijkplayer)
