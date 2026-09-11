# AndroidPlayer

通用 Android 视频播放器（本地视频 + 网络 URL 全能播放）。

- **技术栈**：Kotlin + Android View 体系
- **双内核**：Media3 / ExoPlayer（主）+ ijkplayer（第二内核，编译期开关切换）
- **当前阶段**：V0.1~V0.4 全部完成，V0.5 完成 7/9（学习阶段 R1~R10 已完结）

## 功能现状

- **播放**：本地视频 + 网络 URL（MP4/HLS/DASH，自定义地址输入 + MIME 自动识别）
- **控制器**：播放/暂停、进度、手势（快进/亮度/音量）、全屏、比例切换、倍速（0.5x~3x）
- **进阶**：断点续播、后台播放（MediaSessionService + 通知栏）、画中画、外挂字幕（SRT/WebVTT）、音轨/清晰度切换
- **媒体库**：本地视频文件夹分组浏览、名称/大小/时长排序、播放历史（点选续播）
- **缓存**：SimpleCache 边播边缓存（LRU 256MB）+ 缓存大小展示/清空

## 工程结构

- `app/`：Kotlin + Media3 1.4.1 + ijkplayer 0.8.8，内核抽象层（`kernel/`）双内核可切换
- `gradle/libs.versions.toml`：依赖版本目录
- `.devcontainer/` 与 `.github/workflows/build.yml`：云端开发配置（已建，未启用）
- 详见 [docs/ROADMAP.md](docs/ROADMAP.md)

## 目录结构

```
docs/
├── ROADMAP.md          # 开发路线图（V0.1 ~ V0.5 迭代规划）
└── learning/           # 学习文档体系（学习阶段主线，已完结）
    ├── README.md               # 学习总览：方法论 + 循环工作模式 + 索引
    ├── 01-音视频基础概念.md      # 流水线/封装编码/硬软解/流媒体协议/渲染/缓存
    ├── 02-Media3核心API精讲.md   # Player/MediaItem/PlayerView、状态机、生命周期
    ├── 03-开源播放器源码阅读指南.md # 三层架构 + dkplayer/GSY/iPlayer/ijkplayer 读法
    ├── 04-10轮学习迭代计划.md    # R1~R10 目标/产出/验收 + 进度追踪
    ├── 05-在线测试与实验方案.md   # 免本地环境的实验：测试流/Appetize/云编译
    ├── 06-内核抽象层设计草案.md   # KernelPlayer 核心接口 + 可选扩展接口设计
    ├── 07-功能专题笔记.md        # 后台播放/断点续播/PiP/字幕原理与坑清单
    └── 99-问题清单.md           # 疑问闭环记录
```

## 参考项目

- [androidx/media](https://github.com/androidx/media)（Media3 官方）
- [GSYVideoPlayer](https://github.com/CarGuo/GSYVideoPlayer)（gitee 同名）
- [DKVideoPlayer（dkplayer）](https://github.com/Doikki/DKVideoPlayer)
- [ijkplayer](https://github.com/bilibili/ijkplayer)
