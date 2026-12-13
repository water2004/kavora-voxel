# VoxelRenderer · 0.1.0

Minecraft Java Edition 26.3 的 Fabric 客户端渲染实验。项目名仍是代号。`main` 保留原有光栅画面和后端诊断，`codex/visual-experiments` 提供混合渲染。两者使用同一个模组 ID，安装时只放一个 JAR。

## 安装与启动

1. 准备独立的 26.3 实例，使用 Java 25。实测组合为 Fabric Loader 0.20.1、Fabric API 0.165.0+26.3、Sodium 0.9.2+mc26.3。把 Fabric API、Sodium 和 `build/libs/voxel-renderer-0.1.0+26.3.jar` 放入该实例的 `mods`。客户端模组无需部署到服务器。
2. 在视频设置中选择 Vulkan 并重启，关闭“改进的透明度”（Improved Transparency）。也可使用游戏参数 `--graphicsBackend vulkan`。选择主世界、相机在空气中的场景。当前只验证了默认资源和上述模组组合。
3. 进入世界后在 `logs/latest.log` 查找 `Hybrid Vulkan lighting initialized` 和设备名。该行表示计算管线已建立。OpenGL、改进的透明度、其他维度、水下、全景及线框模式沿用游戏原有路径。JVM 参数 `-Dvoxel.disabled=true` 可关闭实验渲染。

## 本地开发

PowerShell 使用 `./dev.ps1`，优先查找项目内可选的 `.dev/jdk-25`，也支持设置 JAVA_HOME 指向 JDK 25。脚本将缓存和临时目录放到项目的 `.dev`。其他系统可用 Gradle Wrapper，并自行指定 GRADLE_USER_HOME。首次构建需要获取公开依赖和游戏资源。

```powershell
./dev.ps1 build
./dev.ps1 runClient
./dev.ps1 runScenes -Pscenes=smoke
./dev.ps1 runScenes -Pscenes=full -Pwidth=1920 -Pheight=1080 '-Dvoxel.samples=180'
python tools/profile.py run/voxel-gpu.csv
```

`runScenes` 只在开发环境加载 `src/testmod`，使用带专属标记的 `run/saves/VoxelScenes`，种子 57。它会传送旁观者、修改时间天气、放置或移除方块、保存截图并退出。静态图和计时 CSV 按名称覆盖。可用 `'-Pscenes=shore,shorepan,window,edit,flight,ocean'` 指定子集。第一次运行默认视距 10、模拟距离 5。视距实验使用独立运行目录的 options.txt。已有设置不会由脚本覆盖。Python 只用于汇总 CSV。

## 帧内数据流

- `GameRendererMixin` 在 Sodium 复制矩阵前加入 8 相位抖动，保留原版的受伤、走动等投影变换。在世界绘制期间替换为白色光照贴图、推迟雾化，并抑制原版云。原有资源贴图、群系着色、顶点 AO 和部分面向明暗保留。实体、粒子与方块共享这个近似输入，尚无独立法线、材质 ID 和粗糙度缓冲。
- `LevelRendererMixin` 在不透明与经典透明绘制间截取 RGBA8 颜色和反向 D32 深度。透明绘制完成后、手持物和界面之前执行计算。Vulkan 使用游戏的图形队列、VMA 和延迟销毁队列，不创建第二台设备。
- `VoxelWorld` 只读客户端已收到的区块。128×64×128 范围有 256 个可滚动的 16³ 页，共 8 MiB。未知与空气分开。记录方块代表色、光学类型、天空光、发光等级和传播 RGB。普通楼梯、半砖有八分体占用，栅栏、薄片、树叶和玻璃用近似透射。动态实体不占体素。局部光使用有衰减的六邻域逐通道最大值传播，每帧最多更新 65,536 个节点，遮挡和拐角衰减不等于逐灯硬阴影。
- `irradiance.comp` 每帧在 64×40×64 空气格中心沿六个轴取首次相交表面的漫反射，保存 RGB 均值和三个带符号的方向矩，共 2.5 MiB。按接收面法线和有效邻格重建一次反弹，雾取零阶项并单独计算太阳相函数。轴向欠采样、薄墙斜角漏光和遮挡边缘仍是限制。
- `volume.comp` 以半宽半高计算解析天空、云层密度步进与自阴影，或对表面前方的雾做六点采样。`lighting.comp` 在全分辨率重建法线，做有步数上限的 DDA 日照、接触遮挡、局部光、间接光和透视合成。云影用同一密度场的两次低频取样。覆盖外逐步回到简化的天空与太阳模型。
- 水面使用七个带限色散波、菲涅耳、深度折射和分通道吸收。反射先沿不透明深度扩大步长并二分细化，命中后重新估光。屏幕边缘和失败时混合体素或天空云层。没有递归采样最终合成图。此版未建 Hi-Z，远水判定依赖深度和水位近似，细节与离屏代表色仍有落差。
- `resolve.comp` 在 RGBA16F 中做相机重投影、深度拒绝、邻域限幅与水面历史降权。按太阳高度调曝光，做小范围高光扩散和色调映射。当前输出为 SDR。移动实体、植被、水波和云没有独立运动矢量。没有直方图自动曝光、TAAU、FFT、神经云、远景持久化或硬件光追路径。

详见[实机记录与技术取舍](RESULTS.md)。
