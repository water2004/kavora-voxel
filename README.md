# VoxelRenderer

`main` 是 Minecraft Java Edition 26.3 的最小 Fabric 客户端。启动后在日志记录 RenderPearl 后端、显卡与 Sodium 版本，保留游戏原有绘制。视觉实验在 `codex/visual-experiments` 分支。

使用 JDK 25 并设置 JAVA_HOME。在 PowerShell 中执行 `./dev.ps1 build` 生成 `build/libs` 下的模组，执行 `./dev.ps1 runClient` 启动独立的 `run` 目录。脚本将 Gradle 和临时目录放在项目的 `.dev` 下。其他系统可使用 `./gradlew`。

安装时使用 Fabric Loader 0.20.1、Fabric API 0.165.0+26.3。开发环境加载 Sodium 0.9.2，发布包不内置这些依赖。可在游戏视频设置中选择 Vulkan 后重启并检查日志。
