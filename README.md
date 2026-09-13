# AndroidPlayer

通用 Android 视频播放器（本地视频 + 网络 URL 全能播放）。

- **技术栈**：Kotlin + Android View 体系
- **多内核**：Media3 / ExoPlayer（主）+ ijkplayer（第二内核，编译期开关）+ Cast（投屏第三内核）
- **当前阶段**：**v1.2（R1~R45 迭代全部完成）**——V1.6 工程质量冲刺收尾后经一轮代码走查（R45）修掉
  清晰度切换/通知权限等 4 类真问题，测试 37 → 50 用例、lint 基线门禁全绿
## 功能现状

- **播放**：本地视频 + 网络 URL（MP4/HLS/DASH，自定义地址输入 + MIME 自动识别）
- **控制器**：播放/暂停、进度、手势（快进/亮度/音量）、全屏、比例切换、倍速（0.5x~3x）、触控锁屏（防误触，双击解锁）
- **进阶**：断点续播、后台播放（MediaSessionService + 通知栏）、画中画、外挂字幕（SRT/WebVTT）、音轨/清晰度切换
- **媒体库**：本地视频文件夹分组浏览、名称/大小/时长排序、播放历史（点选续播）
- **缓存**：SimpleCache 边播边缓存（LRU 256MB）+ 缓存大小展示/清空
- **滤镜**：镜像 + 亮度/对比度/饱和度/色温（GL 渲染管线，双指缩放平移，播放中实时切换，双内核通吃）
- **小窗**：悬浮窗播放（渲染转移、拖动移窗、单击返回应用）
- **连播**：播放队列（本地文件夹整组连播、队列对话框、上下集、播完自动续播）
- **离线**：视频下载（暂停/恢复/删除）+ 离线优先播放（已下载内容断网可播）
- **投屏**：Chromecast（CastKernel 第三内核，断点续投/切回本地自动续播）
- **直播**：直播流语义识别（无时长禁 seek + 直播徽标）+ 落后窗口自愈
- **TV**：Leanback 桌面入口、遥控器媒体键/OK 键控制、列表焦点高亮

## 工程结构

- `app/`：Kotlin + Media3 1.11.0 + ijkplayer 0.8.8，内核抽象层（`kernel/`）三内核可切换，滤镜渲染（`render/`）
- `gradle/libs.versions.toml`：依赖版本目录
- `.devcontainer/` 与 `.github/workflows/build.yml`、`.workflow/`（Gitee Go）：云端开发与 CI 配置
- 详见 [docs/ROADMAP.md](docs/ROADMAP.md) 与 [CHANGELOG.md](CHANGELOG.md)

## 目录结构

```
docs/
├── ROADMAP.md          # 开发路线图（V0.1 ~ V1.6 / R1~R45 迭代记录与规划）
├── notes/              # 每期收尾的踩坑笔记（滤镜/小窗/Media3 升级/发布/架构拆解…）
└── learning/           # 学习文档体系（学习阶段主线，已完结）
    ├── README.md               # 学习总览：方法论 + 循环工作模式 + 索引
    ├── 01-音视频基础概念.md      # 流水线/封装编码/硬软解/流媒体协议/渲染/缓存
    ├── 02-Media3核心API精讲.md   # Player/MediaItem/PlayerView、状态机、生命周期
    ├── 03-开源播放器源码阅读指南.md # 三层架构 + dkplayer/GSY/iPlayer/ijkplayer 读法
    ├── 04-10轮学习迭代计划.md    # R1~R10 目标/产出/验收 + 进度追踪
    ├── 05-在线测试与实验方案.md   # 免本地环境的实验：测试流/Appetize/云编译
    ├── 06-内核抽象层设计草案.md   # KernelPlayer 核心接口 + 可选扩展接口设计
    ├── 07-功能专题笔记.md        # 后台播放/断点续播/PiP/字幕原理与坑清单
    ├── 08-接手盘点与多轮迭代规划.md # V1.1~V2.0 逐轮目标与验收
    └── 99-问题清单.md           # 疑问闭环记录
```

## 参考项目

- [androidx/media](https://github.com/androidx/media)（Media3 官方）
- [GSYVideoPlayer](https://github.com/CarGuo/GSYVideoPlayer)（gitee 同名）
- [DKVideoPlayer（dkplayer）](https://github.com/Doikki/DKVideoPlayer)
- [ijkplayer](https://github.com/bilibili/ijkplayer)
