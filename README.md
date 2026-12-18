# Kavora Voxel · 0.1.0

面向 Minecraft Java Edition 26.3 的 Fabric 客户端渲染模组。保留游戏和 Sodium 的地形光栅化，在同一 Vulkan 设备上用计算着色器完成体素光照、反射、水体和大气渲染。无需硬件光追、Tensor Core 或 DLSS。

## Write a shader pack

Open the [API 8 manual](docs/shaderpacks/README.md) or open [index.html](docs/shaderpacks/index.html) locally for offline search and source examples.

- [Make your first pack](docs/shaderpacks/tutorial/01-first-pixels.md) and [follow the 23 lessons](docs/shaderpacks/tutorial/getting-started.md).
- [Trace a binding from JSON to GLSL](docs/shaderpacks/architecture/bindings.md) or [look up an API](docs/shaderpacks/reference/catalog.md).
- [Port an Iris effect](docs/shaderpacks/porting/iris-example.md). The [migration skill](.agents/skills/kavora-iris-port/SKILL.md) is for coding agents.

## 安装

1. 使用 Java 25、Fabric Loader 0.20.1、Fabric API `0.165.0+26.3` 和 Sodium `0.9.2+mc26.3`。将 `kavora-voxel-0.1.0.jar` 放入实例的 `mods/`，将 `kavora-voxel-0.1.0.kavora` 放入 `shaderpacks/`。请先移出开发代号版本，服务器无需安装。
2. 视频设置中选择「优先使用 Vulkan」，关闭 **改进透明显示**（Improved Transparency）并重启客户端。也可用游戏参数 `--graphicsBackend vulkan` 选择后端。
3. 首次进入世界时，模组会在后台创建 Vulkan 管线。界面显示已完成数量和当前阶段。可取消本次进入，编译结果在同一次游戏进程内复用。若编译失败，可继续使用基础渲染，详细错误在 `logs/latest.log`。

## 设置

**选项 → 视频设置 → Kavora Voxel → 渲染与性能** 由 Sodium 管理，包含混合渲染总开关、LabPBR 材质加载、超远景地形、远景模型及细节距离、区块更新预算、体素显存预算和模型显存预算。默认 **I** 打开光影包列表，**K** 切换光影，**R** 重新加载。可在按键绑定中更改。

**选项 → Kavora Voxel** 打开光影包列表。Sodium 侧栏的「光影包…」是同一面板的快捷入口。Kavora Voxel 光影包的预设只改阴影分辨率和反射天空刷新频率。

| 画质页面 | 控制内容 |
| --- | --- |
| 采样与细节 | 全分辨率体积云、天空刷新、阴影分辨率和天气粒子 |
| 光照与材质 | 日月、天空、方块光源、间接光、阴影、接触遮蔽、自发光和玻璃 |
| 天空与大气 | 双层体积云、体积云渲染、低云覆盖、云影、银河、星点、雾和空气光束 |
| 水体与降雨 | 风浪、光衰减、焦散、水下光束、雨天地表和涟漪 |
| 曝光与调色 | 自动曝光、曝光补偿、泛光、暗角、饱和度、对比度和冷暖偏移 |

把光标移到数值上展开滑杆，拖动或用左右键微调。右键或 Ctrl + 点击可按显示单位精确输入，Shift + 点击恢复该项默认值。世界内可用「预览画面」隐藏面板。按 Esc 逐级返回，取消会放弃自上次应用以来的修改。按住 Shift 点击「重置」可将当前光影包的全部选项恢复为默认值，视频设置会保留。

「全分辨率体积云」独立于「体积云渲染」。默认每 2×2 像素共享一条云层射线。开启后，每个屏幕像素单独追踪。细致档为每条射线生成一份预测，反射环境贴图始终使用自己的 512×160 网格。

当前包和视频设置保存在 `config/kavora-voxel.json`。光影包设置单独保存在包旁边的 `<包名>.kavora.settings.json` 或 `<包名>.zip.kavora.json`。阴影分辨率在应用时更新。LabPBR、远景开关、远景模型开关以及两项显存预算需要重启客户端。显存预算受设备存储缓冲区范围和分配上限约束，贴图分辨率由资源包和设备决定。

## LabPBR 1.3

在游戏的资源包菜单中启用带有同名 `_n.png` 或 `_s.png` 的资源包即可。重载后，日志中的 `LabPBR` 行记录了图集大小、材质数量及启用的独立纹理。缺少某张配套图时，其余通道仍然生效。普通方块继续使用按材质分类的默认光照。

- 按 [shaderLABS 1.3 规范](https://shaderlabs.org/wiki/LabPBR_Material_Standard) 读取 DirectX 切线法线、材质遮蔽、高度、感知平滑度、线性 F0、八种预设金属和自定义金属、孔隙率、次表面散射与自发光。图集单独过滤数据通道，避免把金属编号或无发光标记当颜色混合。
- 近景、已缓存的主世界外表面模型、现有实体通道支持的不透明和镂空模型都可使用贴图。高度影响视差采样，几何轮廓和阴影仍来自原模型。透射、粗糙反射和次表面散射使用实时近似。透明层读取最近表面的材质，多层折射仍受原有光学路径限制。
- 资源包分辨率由游戏的图集、设备能力和显存决定。各配套图可以有不同分辨率。方块动画仍由游戏驱动。实体独立纹理在首次绘制后解析，动态皮肤、自定义渲染管线和所有模组组合未逐项验证。普通方块纹理的自发光会影响局部照明和雾。
- **火把与灯具**　贴图控制表面哪些像素发光。渲染器在相同纹理坐标上采样发光蒙版与底色，按主要面和动画帧估算光色及强度。方块本身的发光等级为照明下限，因此细小的火焰贴图仍能照亮房间。材质也可以增强光照或让普通方块发光。

## 手持光源

玩家主手和副手可以同时照亮场景。方块物品沿用方块状态的发光等级和材质光色。资源包可在 `assets/kavora-voxel/held_lights.json` 中按物品 ID 覆盖或补充光源。多个包按加载顺序逐项覆盖。

```json
{
  "example:lamp": { "color": "#ffa455", "level": 13, "radius": 0.12 },
  "minecraft:blaze_rod": { "level": 0 }
}
```

`level` 沿用游戏的 0–15 级，0 关闭该物品的手持光。`color` 为 RGB 光色。`radius` 是影响软阴影的发光体半径，单位为格，省略时为 0.08。按 F3 + T 重载资源后生效。

## 画面与限制

- **地形与光照**　保留原有纹理、群系色和顶点遮蔽，另取几何法线与材质类别。区块加载和方块变化会更新相机附近 128×64×128 的体素网格。日月阴影、彩色局部光、反射和雾共享这份数据。64×40×64 的辐照度缓存分批更新，每个探针采样 24 个方向，按六个朝向保存间接光。
- **远处的局部光**　离开精细体素范围后，已加载地形上的独立灯具仍按同一位置、功率和入射角计算直射光。遮挡由游戏的顶点光照估计。多盏灯挤在同一个 4×4×4 格单元中时只能保留代表光源，密集灯群、薄墙和视距外地形仍可能有明暗差异。
- **体积云渲染**　「标准」使用双流近似。「细致」借助 Vulkan KHR 协作矩阵，在主视图和反射环境贴图中用同一份模型计算低层水云与高层冰云。模型预测方向光的单次与多次散射总和，以及天空和地面边界光的贡献比例。密度、透明度、阴影和大气仍由着色器计算。设备不支持所需的矩阵运算或分配不到足够显存时，自动使用标准档。详见[训练与验证](tools/halort/README.md)。
- **天空与天气**　主世界使用大气查找表、带自阴影的积云和高空卷云。薄雾在河谷低处和林间聚集。体积雾结合场景遮挡、太阳、天空和局部光照计算散射。降雨在露天平面形成水洼、湿痕和冲击波纹。停雨后水膜在约 40 秒游戏时间内消退。局部积水受屋顶高度、地面落差和材质影响，剩余湿度在当前世界内共享，切换世界或维度后重置。
- **银河与星点**　使用 [NASA SVS 的 Deep Star Maps 2020](https://svs.gsfc.nasa.gov/4851/) 星表可视化数据。银道带保留 8192×4096 原图的中间 1024 行，存为亮度和冷暖色差，另从 Hipparcos 与 Tycho 前景图提取亮点。相机在全分辨率下透过两层云采样夜空，时域重建考虑星空自转。水面读取过滤后的银河，未逐颗反射亮星。方位和颜色经过艺术调整，密集区每格只保留最亮的前景星。数据和[署名](src/main/resources/sky/NOTICE.txt)随模组分发。
- **水与反射**　FFT 风浪结合折射、水体吸收、散射和焦散。水下光束沿折射方向查询遮挡，细化海草、海带的透光，悬浮颗粒遵循游戏粒子数量设置。反射先查屏幕内的分层深度，再用附近体素、已有远景和天空补足离屏部分。多层玻璃、交叠水面和离屏动态实体仍可能缺失或错位。
- **其他维度**　下界的熔岩和菌光体照亮局部烟雾。末地使用引力透镜、吸积盘、带环行星和悬浮尘埃，天空与地面的间接光会跟随星空运动。
- **画面重建**　时域抗锯齿结合相机、部分实体和水面运动。HDR 光照经自动曝光、泛光和色调映射输出为 SDR。快速转身、薄墙、细小植被和新加载区块仍可能出现残影、漏光或短暂明暗变化。

OpenGL、开启改进透明显示、相机浸入岩浆或细雪、全景截图和地形线框模式会沿用基础渲染。水下支持混合渲染。

## 本地数据与启动参数

远景默认开启。主世界和末地把客户端收到的方块状态和群系保存在 16×16×16 的三维区段中。均匀区域合并成一个节点，方块修改后重采受影响的区段。光线遍历和高精度模型都读取同一份快照。下界暂不绘制超远景。模组不会要求服务器发送额外区块。未探索的区域可能留空，服务器上的远处修改要等客户端再次收到相应区块才会更新。

视场角、画面高度、区段距离和可用显存决定 GPU 保留的细节。三维遍历使用 1、2、4、8 格的体素，并保留代表材质。放大时可以读回更细的子节点。主世界额外为画面内足够大的区段调度当前资源包的模型、UV、群系着色和 LabPBR。每个区段完成绘制时才接管相应的非流体表面。水面反射离开屏幕后可查询同一棵树，但镂空贴图、很细的几何和动态实体仍可能与直接画面不同。大范围日影和浅水光学保留了二维投影近似。很远的薄板、小开口和密集灯具仍可能在粗化时合并。

单人和多人远景缓存在实例目录的 `kavora-voxel/sections-v1/`，按世界和维度分开。资源包重载会重新解析缓存中的方块状态。磁盘占用随探索增长，退出游戏后可删除该缓存目录重新采集。

以下开发诊断选项使用启动器的 **JVM 参数**，重启生效。

| 参数 | 作用 |
| --- | --- |
| `-Dvoxel.view=8` | 远景覆盖图。红色为实际模型，绿色为一格体素，橙色和紫色为更粗层级 |
| `-Dvoxel.view=12` | 12 查看材质法线，13 查看高光图 RGB，14 查看遮蔽、散射、发光，15 查看法线图、高光图和金属覆盖 |
| `-Dvoxel.view=1` | 1 查看法线，2 查看材质分类，3 查看水面反射来源（绿为屏幕、橙为体素、紫为远景、蓝为天空），0 恢复正常 |
| `-Dvoxel.profile=true` | 在支持时间戳的设备上将计时写入进程工作目录的 `voxel-gpu.csv`，覆盖同名文件 |

## 渲染架构与可选 SDK 包

游戏和 Sodium 仍负责原有的栅格化流程。RenderPearl 拥有 Vulkan 设备、提交队列、命令缓冲和交换链。每个逻辑设备各有一份 [DeviceProfile](src/main/java/dev/voxel/vk/DeviceProfile.java)，记录实际启用的特性、矩阵规格、缓冲区限制和扩展包查询结果。光追阴影和云推理分别判断可用性，分别回退到分页阴影和双流光照。

- [ShaderSources](src/shaderShared/java/dev/voxel/vk/ShaderSources.java) 供离线编译和开发时重载共用。包含路径从 `voxel/` 算起。[运动重投影](src/main/resources/voxel/reconstruction/motion.glsl) 将几何、角色、水面和天空转换为去除抖动的当前帧到前一帧位移，单位是渲染像素。TAA 负责历史拒绝和滤波。
- [AddonSupport](src/main/java/dev/voxel/addon/AddonSupport.java) 在创建实例前收集 API 版本和实例扩展，选定物理设备后逐项合并可用的功能组，最后用逻辑设备实际启用的集合复核。SDK 不参与显卡选择。
- [NativeProbe](src/main/java/dev/voxel/addon/NativeProbe.java) 用 Java 25 FFM 调用[版本化 C 接口](native/probe.hpp)。每次查询结束就释放库和临时内存。SDK 特有的头文件、结构体和错误码留在各自的 C++ 适配库中。

### 超分辨率与帧生成

三个附加包只包含原生库、许可和校验清单，没有入口点、Mixin 或宿主依赖。Kavora Shaders 与 Kavora Voxel 读取同一个 `kavora:provider` 协议。单独安装附加包不会加载原生库。

按需将下列附加包与主模组一起放入 `mods/`，重启客户端，在 **选项 → 视频设置 → Kavora Voxel → 超分辨率与帧生成** 中切换。默认关闭。此页也控制内置时域抗锯齿。选用超分时由重建器接管抗锯齿。重建和插帧可单独启用，也能跨包组合。实际可选项取决于已安装的包、Vulkan 设备和驱动。

| 附加包 | 超分辨率及原生抗锯齿 | 每两张真实帧之间插入一帧 |
| --- | --- | --- |
| `kavora-dlss` | DLSS SR / DLAA | DLSS Frame Generation |
| `kavora-fsr` | FSR | FSR Frame Generation |
| `kavora-xess` | XeSS SR / Native AA | 此版 XeSS SDK 没有 Vulkan 插帧入口，可搭配 FSR 包 |

- [FrameEffects](src/main/java/dev/voxel/frame/FrameEffects.java) 在进入世界前准备所选方案。运行中切换或改变尺寸时会临时使用原生渲染，待新管线就绪后重置历史。[NativeEffect](src/main/java/dev/voxel/addon/NativeEffect.java) 持有每个上下文的 FFM 作用域，通过[帧接口](native/effect.hpp)传入 Vulkan 纹理、相机和时间。旧上下文随最后一次提交完成后释放。
- [FramePipeline](src/main/java/dev/voxel/frame/FramePipeline.java) 采用 SDK 返回的渲染尺寸，世界阶段输出线性 HDR、反向深度、去抖动运动矢量和响应遮罩。各厂商重建替换内置 TAA，随后进行曝光、泛光和全分辨率色调映射。质量档由各 SDK 定义，内部尺寸可能不同。
- 插帧使用无手部和 HUD 的世界画面，将已准备好的手部、屏幕特效和 HUD 绘制命令分别执行到真实帧与插帧上。上一张真实帧在下一帧场景计算过程中呈现，生成帧在游戏正常的呈现点输出。切镜、暂停、进入菜单、启用额外游戏后处理链和历史失效时跳过插帧。原版暗角和半透明界面分别与各自的背景混合。
- 插帧不提高游戏逻辑更新率，可能增加操作延迟。当前没有接入 Reflex、Anti-Lag 或多帧生成。日志中的 `FOUND` 只代表 SDK 查询成功，`Active SR` 记录实际启用的方案与尺寸。找不到可用 SDK 或初始化失败时可继续使用内置渲染。

### 单独构建附加包


主包构建不需要任何厂商 SDK。可选包目前只打包 Windows x86-64，匹配 JVM 的平台和指令集架构。其他平台缺少匹配二进制时跳过该包。客户端只读取已安装的 Fabric 模组，校验后解包到实例内的 `.kavora/native/`。包内哈希用于发现损坏，请仅安装来源可信的包。

在 Windows 上用 Python 3.11+、CMake 3.24+ 和对应版本的 Visual Studio C++ x64 工具链单独构建。先查阅 [NVIDIA](https://github.com/NVIDIA/DLSS/blob/v310.9.16/LICENSE.txt)、[AMD](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/blob/v2.4.0/Kits/FidelityFX/docs/license.md) 和 [Intel](https://github.com/intel/xess/blob/v3.0.2/LICENSE.txt) 的 SDK 条款。下例按[版本和 SHA-256 清单](native/sdk.lock.json)下载构建输入至 `.dev/sdk/`，可只指定其中一家。后续离线构建省略 `--fetch`，也可以用 `--sdk` 指定已有目录。输出位于 `build/addons/`。

```powershell
python tools/addons.py --fetch dlss fsr xess
```

## 构建与实机场景

在项目根目录用 PowerShell 运行。脚本优先使用可选的 `.dev/jdk-25`，也可将 `JAVA_HOME` 指向 JDK 25。脚本将 Gradle 用户缓存和临时文件放在 `.dev/`。首次构建需联网下载依赖，构建会通过游戏自带的 shaderc 编译并打包 SPIR-V，无需另装 Vulkan SDK。

```powershell
./dev.ps1 build
./dev.ps1 runClient
```

加载器位于 `build/libs/kavora-voxel-0.1.0.jar`，光影包位于 `build/shaderpacks/kavora-voxel-0.1.0.kavora`。`kavora-voxel-0.1.0-sources.jar` 是配套源码，无需放进 `mods/`。`runClient` 启动交互客户端。以下自动测试可以分别运行，第一组依次拍摄白天、水面和火把。用 Python 3 汇总最近一次运行的计时。

```powershell
./dev.ps1 runScenes -Pscenes=smoke
./dev.ps1 runScenes '-Pscenes=cabin,scopehouse,scopepan' -Pwidth=1920 -Pheight=1080 '-Dvoxel.distance=6' '-Dvoxel.waitHorizon=true'
./dev.ps1 runScenes '-Pscenes=shore,glide,shafts,torch,edit,flight' -Pwidth=1920 -Pheight=1080 '-Dvoxel.distance=10' '-Dvoxel.samples=120'
./dev.ps1 runScenes '-Pscenes=milky,bulge,starcrest,starsound,starpan,starclock' -Pwidth=1920 -Pheight=1080 '-Dvoxel.distance=10' '-Dvoxel.fixedTime=17.75' '-Dvoxel.waitHorizon=true'
./dev.ps1 runScenes -Pscenes=shorepan -Pwidth=1280 -Pheight=720 '-Dvoxel.distance=6' '-Dvoxel.waitHorizon=true' '-Dvoxel.interpolation=true'
python tools/profile.py run/voxel-gpu.csv
```

插帧对照需要先在开发实例安装附加包并启用帧生成。加上 `-Dvoxel.interpolation=true`（叠加原版界面测试可同时加 `-Dvoxel.captureHud=true`）会在正常截图旁写入 `middle_` 前缀的图像，表示前一张与当前真实帧之间的插帧。计时时请关闭连续截图。`inputs_ms` 记录输入转换，`temporal_ms` 是内置 TAA 或 SDK 超分，`frame_generation_ms`、`hud_ms` 和 `defer_present_ms` 分别记录插帧、界面绘制和真实帧暂存。`gpu_frame_ms` 用两次游戏帧边界的 Vulkan 时间戳度量每个游戏帧的 GPU 时间，不能直接换算为屏幕实际显示的帧率。

用 Java 25 运行 `java tools/LabProbe.java` 可在开发实例的 `run/resourcepacks/` 生成可选的数值测试包。启用该包后，用 `pasture,boards,glaze,scopehouse,water` 机位和 12–15 号视图检查通道。包内高对比度色带用于验证材质编码，正常游玩时应停用。

`runScenes` 单独加载 `src/testmod` 并启用计时。两个任务共用 `run/`，只有 `runScenes` 会转发命令行的 `-Dvoxel.*` 参数，并在缺少 `options.txt` 时写入测试默认值。若已有配置，请先在开发实例中关闭改进透明显示。

测试会创建或复用带专属标记的 `run/saves/VoxelScenes`（种子 57），在其中传送玩家、修改天气、时间和方块。要复现远景，可用 `-Pscenes=chart` 自动巡访 35 个位置，再观察山景。截图在 `run/screenshots/`，计时在 `run/voxel-gpu.csv`。同名结果可能被覆盖，连续帧会占用较多磁盘空间。

星图数据已入库。需要重制时，将署名文件中列出的两张 EXR 放在 `.dev/galaxy`，用 Java 25 执行 `java -Xmx1g tools/PackSky.java .dev/galaxy`。工具会先校验每个输入的 SHA-256。`starpan` 在固定天时转动相机，`starclock` 固定相机，每帧让天球转动 0.03°，便于排查星点拖影。

画质面板沿用 Kavora 中适配 Minecraft 26.3 的 Iris 控件和纹理。相关文件遵循 LGPL-3.0-only，见[来源、变更和许可说明](src/main/resources/META-INF/licenses/iris/NOTICE.txt)。构建和运行均无需安装 Iris。

[场景列表](src/testmod/java/dev/voxel/test/Scene.java)和[计算着色器执行顺序](src/shaderShared/java/dev/voxel/vk/Pass.java)可供复现和排查。
