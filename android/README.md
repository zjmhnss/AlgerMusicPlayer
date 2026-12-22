# AlgerMusicPlayer Android（原生版）

基于 **Kotlin + Jetpack Compose + Media3 (ExoPlayer)** 原生重构的 [AlgerMusicPlayer](https://github.com/algerkong/AlgerMusicPlayer) 安卓客户端。

## 功能特性

- **发现与推荐**：轮播 Banner、每日推荐、排行榜、推荐歌单、热门榜单、新歌速递
- **搜索与详情**：热搜标签、单曲 / 歌单 / 专辑三分类搜索、歌单与专辑详情页
- **完整音源与双模式 API**：
  - 支持 **混合模式（默认）/ 纯客户端直连 / 仅远程服务**（兼容 `NeteaseCloudMusicApi` 与桌面端局域网服务）
  - 内置网易云 **WEAPI / EAPI** 加解密，直连优先走 EAPI 并准确识别 `freeTrialInfo` 试听片段
  - 移植桌面端同款多源完整版解锁链：**咪咕（Migu）→ 酷我（Kuwo）→ 酷狗（Kugou）→ GDStudio（pyncmd）**，并带录音室原版优先打分策略（过滤现场/DJ/伴奏/翻唱）与失败熔断
  - 支持自定义音源解析接口回退与远程服务连通性测试
- **播放与歌词**：
  - Media3 后台播放服务，支持系统通知栏、锁屏媒体控制与耳机断开自动暂停
  - 快速起播缓冲（0.5s 起播，后台预缓冲 60s）、URL 内存缓存与下一首静默预解析
  - 沉浸式全屏播放页，支持封面 / 双语同步滚动歌词切换（点击歌词可跳转进度）
  - 播放队列管理，支持列表循环 / 随机播放 / 单曲循环
- **账号、下载与本地音乐**：
  - 支持 **二维码扫码登录**（本地 ZXing 生成）与 **Cookie / MUSIC_U 登录**
  - 我喜欢的音乐、我的歌单、最近播放（最近 100 首）
  - 流式音乐下载至应用专属外部音乐目录（离线优先播放、支持删除管理）
  - `MediaStore` 扫描手机本地音频（自动过滤 `<15s` 短音频提示音）
- **外观与交互**：
  - 沿用桌面端品牌主色 `#22C55E`，支持深色模式 / 浅色模式 / 跟随系统
  - 完整系统返回键逐级回退（弹窗 → 全屏播放器 → 详情页 → 非首页 Tab）

## 本地构建与安装

环境要求：
- JDK 17
- Android SDK（`compileSdk 35`，`minSdk 26`，设置环境变量 `ANDROID_HOME`）

```bash
cd android

# 运行单元测试并构建 Debug APK
./gradlew testDebugUnitTest assembleDebug

# Windows PowerShell
.\gradlew.bat testDebugUnitTest assembleDebug

# 安装到已连接的安卓设备
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## 致谢与免责声明

- 致敬并参考原项目 [algerkong/AlgerMusicPlayer](https://github.com/algerkong/AlgerMusicPlayer) 的界面风格与音源解锁思路。
- 本项目仅供个人学习与技术交流使用，所有音乐资源与版权均归各原平台及版权方所有，请勿用于任何商业用途。
