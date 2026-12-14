# VoxelRenderer · 0.4.0

VoxelRenderer 是一款面向 Minecraft Java Edition 26.3 的 Fabric 客户端渲染模组，目前使用开发代号。它沿用游戏和 Sodium 的地形光栅化，在同一 Vulkan 设备上用计算着色器完成光照、反射和大气渲染。无需硬件光追、Tensor Core 或 DLSS。

[0.4.0 三维远景实机对照](evidence/lod-detail/index.html)

[0.3.0 望远镜与 LabPBR 对照](evidence/surfaces/index.html) · [转镜录像](evidence/surfaces/scope-compare.mp4) · [远景计时](evidence/surfaces/samples.csv) · [材质开关计时](evidence/surfaces/lab/samples.csv)

[0.2.1 银河对照](evidence/0.2.1/index.html) · [4K 原图](evidence/0.2.1/images/milky-4k.png) · [新旧转镜对照](evidence/0.2.1/film/starpan-ab.mp4) · [星空运动补偿对照](evidence/0.2.1/film/clock-ab.mp4)

[0.2.0 画面、测试条件与性能记录](RESULTS.md) · [本机离线画册](evidence/0.2.0/index.html) · [50 秒实机短片](evidence/0.2.0/film/showreel.mp4) · [逐帧性能](evidence/0.2.0/profile.html)

在 RTX 5060 Laptop 上，0.2.1 的海面夜景（`milky`，1080p，视距 10）两轮各采样 120 帧，整帧 GPU 时间中位数均约 8.97 ms，银河绘制约 0.12 ms。两个常驻星图资源增加约 22.02 MiB。固定场景的测试不含呈现和初次加载。详见[本轮测量与限制](evidence/0.2.1/profiles/results.txt)。

`main` 保留可启动的最小框架。渲染实验和下列构建命令对应 `codex/visual-experiments`。本机画册随本次交付保存，不进入源码压缩包。

## 安装与确认

1. 建议新建独立的 26.3 实例，使用 Java 25、Fabric Loader 0.20.1 和默认资源包。在实例的 `mods/` 中放入 Fabric API `0.165.0+26.3`、Sodium `0.9.2+mc26.3` 和 `voxel-renderer-0.4.0+26.3.jar`。只保留一个 VoxelRenderer 版本。服务器无需安装。
2. 在视频设置中选择「优先使用Vulkan」，关闭 **改进透明显示** （Improved Transparency），重启客户端。也可用游戏参数 `--graphicsBackend vulkan` 选择后端，仍需关闭改进透明显示。
3. 进入世界，在 `logs/latest.log` 查看 `RenderPearl Vulkan` 后的显卡和 Sodium 版本。`Hybrid Vulkan lighting initialized` 表示计算管线已建立。若画面仍是原版，先检查透明设置，再用下方的法线视图确认混合渲染是否生效。

开发机配有 GeForce RTX 5060 Laptop GPU 和 Intel Arc 140T。最低配置尚未确定。完整地形材质路径依赖上述 Sodium 版本的内部顶点格式。其他版本、资源包和渲染模组组合未经充分验证。排查冲突时可以先使用原版材质并关闭其他渲染替换模组。

## LabPBR 1.3

在游戏的资源包菜单中启用带有同名 `_n.png` 或 `_s.png` 的资源包即可。重载后，日志中的 `LabPBR` 行记录了图集大小、材质数量及启用的独立纹理。缺少某张配套图时，其余通道仍然生效。普通方块继续使用按材质分类的默认光照。

- 按 [shaderLABS 1.3 规范](https://shaderlabs.org/wiki/LabPBR_Material_Standard) 读取 DirectX 切线法线、材质遮蔽、高度、感知平滑度、线性 F0、八种预设金属和自定义金属、孔隙率、次表面散射与自发光。图集单独过滤数据通道，避免把金属编号或无发光标记当颜色混合。
- 近景、已缓存的主世界外表面模型、现有实体通道支持的不透明和镂空模型都可使用贴图。高度影响视差采样，几何轮廓和阴影仍来自原模型。透射、粗糙反射和次表面散射使用实时近似。透明层读取最近表面的材质，多层折射仍受原有光学路径限制。
- 资源包分辨率由游戏的图集、设备能力和显存决定。各配套图可以有不同分辨率。方块动画仍由游戏驱动。实体独立纹理在首次绘制后解析，动态皮肤、自定义渲染管线和所有模组组合未逐项验证。普通方块纹理的自发光会影响局部照明和雾。
- **火把与灯具**　贴图控制表面哪些像素发光。渲染器在相同纹理坐标上采样发光蒙版与底色，按主要面和动画帧估算光色及强度。方块本身的发光等级为照明下限，因此细小的火焰贴图仍能照亮房间。材质也可以增强光照或让普通方块发光。

## 画面与限制

- **地形与光照**　保留原有纹理、群系色和顶点遮蔽，另取几何法线与材质类别。区块加载和方块变化会更新相机附近 128×64×128 的体素网格。日月阴影、彩色局部光、反射和雾共享这份数据。64×40×64 的辐照度缓存分批更新，每个探针采样 24 个方向，按六个朝向保存间接光。
- **远处的局部光**　离开精细体素范围后，已加载地形上的独立灯具仍按同一位置、功率和入射角计算直射光。遮挡由游戏的顶点光照估计。多盏灯挤在同一个 4×4×4 格单元中时只能保留代表光源，密集灯群、薄墙和视距外地形仍可能有明暗差异。
- **天空与天气**　主世界使用大气查找表、带自阴影的积云和高空卷云。薄雾在河谷低处和林间聚集。体积雾结合场景遮挡、太阳、天空和局部光照计算散射。降雨在露天平面形成水洼、湿痕和冲击波纹。停雨后水膜在约 40 秒游戏时间内消退。局部积水受屋顶高度、地面落差和材质影响，剩余湿度在当前世界内共享，切换世界或维度后重置。
- **银河与星点**　使用 [NASA SVS 的 Deep Star Maps 2020](https://svs.gsfc.nasa.gov/4851/) 星表可视化数据。银道带保留 8192×4096 原图的中间 1024 行，存为亮度和冷暖色差，另从 Hipparcos 与 Tycho 前景图提取亮点。相机在全分辨率下透过两层云采样夜空，时域重建考虑星空自转。水面读取过滤后的银河，未逐颗反射亮星。方位和颜色经过艺术调整，密集区每格只保留最亮的前景星。数据和[署名](src/main/resources/sky/NOTICE.txt)随模组分发。
- **水与反射**　FFT 风浪结合折射、水体吸收、散射和焦散。水下光束沿折射方向查询遮挡，细化海草、海带的透光，悬浮颗粒遵循游戏粒子数量设置。反射先查屏幕内的分层深度，再用附近体素、已有远景和天空补足离屏部分。多层玻璃、交叠水面和离屏动态实体仍可能缺失或错位。
- **其他维度**　下界的熔岩和菌光体照亮局部烟雾。末地使用引力透镜、吸积盘、带环行星和悬浮尘埃，天空与地面的间接光会跟随星空运动。
- **画面重建**　时域抗锯齿结合相机、部分实体和水面运动。HDR 光照经自动曝光、泛光和色调映射输出为 SDR。快速转身、薄墙、细小植被和新加载区块仍可能出现残影、漏光或短暂明暗变化。

OpenGL、开启改进透明显示、相机浸入岩浆或细雪、全景截图和地形线框模式会沿用基础渲染。水下支持混合渲染。

## 本地数据与启动参数

远景默认开启。主世界和末地把客户端收到的方块状态和群系保存在 16×16×16 的三维区段中。均匀区域合并成一个节点，方块修改后重采受影响的区段。光线遍历和高精度模型都读取同一份快照。下界暂不绘制超远景。模组不会要求服务器发送额外区块。未探索的区域可能留空，服务器上的远处修改要等客户端再次收到相应区块才会更新。

视场角、画面高度、区段距离和可用显存决定 GPU 保留的细节。三维遍历使用 1、2、4、8 格的体素，并保留代表材质。放大时可以读回更细的子节点。主世界额外为画面内足够大的区段调度当前资源包的模型、UV、群系着色和 LabPBR。每个区段完成绘制时才接管相应的非流体表面。水面反射离开屏幕后可查询同一棵树，但镂空贴图、很细的几何和动态实体仍可能与直接画面不同。大范围日影和浅水光学保留了二维投影近似。很远的薄板、小开口和密集灯具仍可能在粗化时合并。

单人和多人远景缓存在实例目录的 `voxelrenderer/sections-v1/`，按世界和维度分开。0.4.0 不读取或转换以前的高度列与表面缓存，旧文件留在原处。升级后，先前探索的地形需要再次加载。资源包重载会重新解析缓存中的方块状态。磁盘占用随探索增长，退出游戏后可删除该缓存目录重新采集。

以下开关填入启动器的 **JVM 参数**，重启生效。

| 参数 | 作用 |
| --- | --- |
| `-Dvoxel.disabled=true` | 关闭混合渲染，便于对照 |
| `-Dvoxel.horizon=false` | 关闭远景及缓存读写，保留已有文件 |
| `-Dvoxel.terrainMiB=N` | 三维远景页和目录的显存预算。默认 128 MiB，实际分配受 Vulkan 存储缓冲范围和设备分配上限约束 |
| `-Dvoxel.surfaces=false` | 关闭主世界远景的精细模型光栅化，保留三维体素几何和材质 |
| `-Dvoxel.surfaceMiB=N` | 外表面模型与实例共用的显存预算，默认按现有体素和远景缓冲大小计算。0 关闭这部分存储 |
| `-Dvoxel.surfacePixels=1` | 按每格投影像素数选择细节。0 允许视锥内所有已知模型竞争缓存 |
| `-Dvoxel.streamMicros=600` | 调整每阶段的 CPU 流送时间预算，单位为微秒，使用正数 |
| `-Dvoxel.labPbr=false` | 保持原资源包底色，关闭附加材质通道 |
| `-Dvoxel.view=8` | 远景覆盖图。红色为实际模型，绿色为一格体素，橙色和紫色为更粗层级 |
| `-Dvoxel.view=12` | 12 查看材质法线，13 查看高光图 RGB，14 查看遮蔽、散射、发光，15 查看法线图、高光图和金属覆盖 |
| `-Dvoxel.shadowTexels=8` | 调整方向光阴影分辨率，默认每方块 8 个纹素，范围 2–16 |
| `-Dvoxel.view=1` | 1 查看法线，2 查看材质分类，3 查看水面反射来源（绿为屏幕、橙为体素、紫为远景、蓝为天空），0 恢复正常 |
| `-Dvoxel.profile=true` | 在支持时间戳的设备上将计时写入进程工作目录的 `voxel-gpu.csv`，覆盖同名文件 |

## 构建与实机场景

在项目根目录用 PowerShell 运行。脚本优先使用可选的 `.dev/jdk-25`，也可将 `JAVA_HOME` 指向 JDK 25。脚本将 Gradle 用户缓存和临时文件放在 `.dev/`。首次构建需联网下载依赖，构建会通过游戏自带的 shaderc 编译并打包 SPIR-V，无需另装 Vulkan SDK。

```powershell
./dev.ps1 build
./dev.ps1 runClient
```

安装包位于 `build/libs/voxel-renderer-0.4.0+26.3.jar`。`runClient` 启动交互客户端。以下自动测试可以分别运行，第一组依次拍摄白天、水面和火把。用 Python 3 汇总最近一次运行的计时。

```powershell
./dev.ps1 runScenes -Pscenes=smoke
./dev.ps1 runScenes '-Pscenes=cabin,scopehouse,scopepan' -Pwidth=1920 -Pheight=1080 '-Dvoxel.distance=6' '-Dvoxel.waitHorizon=true'
./dev.ps1 runScenes '-Pscenes=shore,glide,shafts,torch,edit,flight' -Pwidth=1920 -Pheight=1080 '-Dvoxel.distance=10' '-Dvoxel.samples=120'
./dev.ps1 runScenes '-Pscenes=milky,bulge,starcrest,starsound,starpan,starclock' -Pwidth=1920 -Pheight=1080 '-Dvoxel.distance=10' '-Dvoxel.fixedTime=17.75' '-Dvoxel.waitHorizon=true'
python tools/profile.py run/voxel-gpu.csv
```

用 Java 25 运行 `java tools/LabProbe.java` 可在开发实例的 `run/resourcepacks/` 生成可选的数值测试包。启用该包后，用 `pasture,boards,glaze,scopehouse,water` 机位和 12–15 号视图检查通道。包内高对比度色带用于验证材质编码，正常游玩时应停用。

`runScenes` 单独加载 `src/testmod` 并启用计时。两个任务共用 `run/`，只有 `runScenes` 会转发命令行的 `-Dvoxel.*` 参数，并在缺少 `options.txt` 时写入测试默认值。若已有配置，请先在开发实例中关闭改进透明显示。

测试会创建或复用带专属标记的 `run/saves/VoxelScenes`（种子 57），在其中传送玩家、修改天气、时间和方块。要复现远景，可用 `-Pscenes=chart` 自动巡访 35 个位置，再观察山景。截图在 `run/screenshots/`，计时在 `run/voxel-gpu.csv`。同名结果可能被覆盖，连续帧会占用较多磁盘空间。

星图数据已入库。需要重制时，将署名文件中列出的两张 EXR 放在 `.dev/galaxy`，用 Java 25 执行 `java -Xmx1g tools/PackSky.java .dev/galaxy`。工具会先校验每个输入的 SHA-256。`starpan` 在固定天时转动相机，`starclock` 固定相机，每帧让天球转动 0.03°，便于排查星点拖影。

[场景列表](src/testmod/java/dev/voxel/test/Scene.java)和[计算着色器执行顺序](src/main/java/dev/voxel/vk/Pass.java)可供复现和排查。
