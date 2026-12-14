# VoxelRenderer 0.2.0 · 游戏实测

[安装和构建](README.md)　[离线画册](evidence/0.2.0/index.html)　[50 秒实机短片](evidence/0.2.0/film/showreel.mp4)　[交互计时与 CSV](evidence/0.2.0/profile.html)

## 本轮判断

保留 Sodium 光栅化，在 Vulkan 计算管线上共享世界数据，已经能同时驱动方块阴影、间接光、离屏反射和体积介质。在两类 GPU 的实际 Minecraft 场景中，体素辐照度更新的耗时低于大面积水面。下一步最值得投入的是反射射线的有效工作量、近距离光照遮挡和穿越水面时的连续性。没有在同一机位测试 Kavora，无法判断相对加速比或两者的整体画质高下。

**画面建议**　先看 [海上日出](evidence/0.2.0/images/ocean.png)、[穿过水面](evidence/0.2.0/film/blue.mp4)、[雨滴与灯影](evidence/0.2.0/film/rainfall.mp4)和 [末地飞行](evidence/0.2.0/film/islands.mp4)。离线画册有 25 组可拖动对照，其中 20 组在同一存档、时间、天气与机位下切换混合渲染，另有开灯、隔墙、雨前、雨后和卷云实验。原始静帧直接来自游戏，主组分辨率 2560×1440。两次运行的实体、加载进度和粒子可能不同。干地对照使用清空地面湿度的晴天，刚停雨的一侧保留自然干燥。卷云和 [水下光束对照](evidence/0.2.0/film/shafts-ab.mp4)来自开发过程中的分项实验。

**动态验证**　交付 JAR 在独立测试存档内沿 24 条路径输出 4,440 张 1920×1080 连续帧。[逐段校验](evidence/0.2.0/profiles/capture.csv)没有发现相邻两帧 PNG 完全相同。视频为 H.264，按 60 帧每秒播放，无插帧、无外部调色。相机按帧移动，风浪和云层用固定时间步进，日出和日落镜头加速了太阳角度。录图和编码开销不用于推断游戏帧率。水下逆光、栈桥和林间光柱是本轮重点。过水线时临界角附近仍会有明显反射变化。

## 实测条件

- Windows，Core Ultra 9 285H，GeForce RTX 5060 Laptop GPU 621.01、Intel Arc 140T 101.7026。Intel 测试仅给开发子进程选择 Intel 的 Vulkan 驱动。
- Minecraft Java 26.3，Java 25，Fabric Loader 0.20.1，Fabric API 0.165.0+26.3，Sodium 0.9.2+mc26.3。原版材质、Vulkan、关闭改进透明显示和垂直同步。种子 57，模拟距离 12，旁观视角隐藏界面。原始记录采用实际游戏时钟，天气和光源仍会变化。关卡预热后取样，截图在采样之后。
- 调用 [Vulkan 时间戳查询](src/main/java/dev/voxel/vk/GpuProfile.java)，从 Minecraft.renderFrame 中 executePendingTasks 之前到交换链复制之后、submit 之前。覆盖世界绘制、混合管线和后续绘制，按 timestampPeriod 换算，等提交退休后读取。未含 present、提交时额外插入的暂存命令和之前的游戏逻辑。CPU 相邻帧间隔包含逻辑、同步与等待。启动、资源加载、首次编译和传送预热保留在原始记录中或发生在首次时间戳之前，表中不包含这些时段。
- 单独通过测试启动脚本移除开发版主类和资源路径，由 Fabric 从开发实例的 mods 加载 JAR。常规测试和逐项隔离测试分开运行。首轮包比交付包多一个从未执行的 firmament.spv，随后修复增量构建的残留文件。逐条解压比对确认，交付包内的所有文件和首轮完全相同。最终 [44 个计算着色器清单](evidence/0.2.0/profiles/kernels.csv)列出二进制大小、资源数量和散列。各轮实际使用的包散列见对应目录内的 installation.txt。

## 1080p 整帧时间

下表为首轮，视距 10 区块，每个场景每台设备各 120 帧，合计 4,320 帧。单位为毫秒，每格为 P50 / P95。CPU 列为帧间隔，两列 GPU 为上述命令范围。

| 实机场景 | RTX GPU | Intel GPU | RTX CPU | Intel CPU |
| --- | ---: | ---: | ---: | ---: |
| 白昼山坡 | 6.82 / 7.59 | 23.36 / 26.04 | 6.80 / 8.28 | 25.99 / 29.45 |
| 林地 | 5.26 / 5.65 | 20.22 / 22.20 | 5.31 / 6.17 | 22.27 / 25.25 |
| 日落湖岸 | 8.79 / 9.18 | 27.67 / 30.50 | 8.85 / 10.06 | 29.70 / 33.89 |
| 山间湖泊 | 7.57 / 7.96 | 24.73 / 28.61 | 7.61 / 8.64 | 27.13 / 31.57 |
| 海上日出 | 9.67 / 10.12 | 30.26 / 33.23 | 9.72 / 10.91 | 32.52 / 35.49 |
| 云层内部 | 6.36 / 6.82 | 15.26 / 18.52 | 6.42 / 7.22 | 17.73 / 21.56 |
| 熔岩洞穴 | 5.81 / 6.13 | 18.01 / 19.84 | 5.87 / 6.65 | 20.65 / 23.01 |
| 室内日光 | 5.34 / 5.64 | 16.68 / 18.52 | 5.35 / 6.31 | 18.95 / 21.59 |
| 双火把 | 6.15 / 6.57 | 18.87 / 20.53 | 6.18 / 7.07 | 21.08 / 23.85 |
| 方块增删 | 5.55 / 6.51 | 17.81 / 20.02 | 5.64 / 6.92 | 20.06 / 23.11 |
| 飞行 | 6.73 / 9.67 | 19.95 / 22.53 | 7.00 / 9.55 | 22.05 / 26.23 |
| 水下光束 | 7.05 / 8.49 | 18.96 / 20.40 | 7.11 / 8.67 | 20.99 / 22.83 |
| 珊瑚礁 | 7.71 / 8.71 | 20.32 / 21.39 | 7.72 / 8.93 | 22.46 / 24.25 |
| 下界 | 4.06 / 4.27 | 13.39 / 14.98 | 4.13 / 4.80 | 15.85 / 17.91 |
| 末地城 | 5.60 / 5.98 | 12.61 / 14.00 | 5.64 / 6.45 | 14.84 / 16.37 |
| 雨中木屋 | 10.26 / 10.57 | 24.22 / 25.85 | 10.33 / 11.18 | 26.45 / 28.64 |
| 积水地面 | 6.68 / 8.61 | 19.77 / 21.42 | 6.78 / 8.68 | 22.23 / 25.09 |
| 雨天山谷 | 8.29 / 8.67 | 21.63 / 23.35 | 8.34 / 9.42 | 24.36 / 26.58 |

**显存口径**　首轮各场景的驱动进程设备本地堆用量中位数范围为 RTX 620.09–844.09 MiB，Intel 792.98–1,048.98 MiB。VK_EXT_memory_budget 约每 32 帧读取一次，Intel 使用共享内存。VMA 分配观测峰值为 506.08 / 516.85 MiB，预留峰值为 728.84 / 992.00 MiB。混合计算直接维护的世界缓冲与图像为 192.26 / 185.85 MiB，计入 VMA，未包括游戏管理的不透明副本及其他渲染目标。各项不可相加，也不能据此确定最低显存。

**流式更新**　flight 在 120 帧内移动约 63 格并转向 47°，两台设备分别有 45 帧发生上传，单帧最高 1,287.19 / 1,268.00 KiB。edit 在第 30 和 90 帧向服务端提交放置和移除两支火把的操作。两次主要上传各约 504.23 KiB，客户端收到更新的帧随 tick 调度而变化。未测玩家输入到屏幕的完整延迟。

**更大视距**　交付包在 RTX 上另测 18 区块、10 个场景各 100 帧。飞行时 GPU P50 / P95 为 7.73 / 10.07 ms，CPU 帧间隔为 7.63 / 11.04 ms，52 帧有上传，峰值约 1,414.38 KiB。暴雨木屋为 10.90 / 13.17 ms。远景基于此前探索过的区块，飞入从未加载的世界还会额外受到生成和磁盘限制。

## 交付包复测

重复以上 18 个场景，分别再采 2,160 帧。各场景整帧 GPU 中位数为 RTX 3.95–10.67 ms，Intel 12.76–28.43 ms。驱动进程设备本地堆中位数范围分别为 716.09–844.09 MiB 和 793.04–1049.04 MiB。时钟、云影、动态实体、缓存和设备功耗状态没有锁定。复测期间还执行过本机文件核对与少量媒体检查，不能把两轮差异归因于打包方式。完整数据见 [RTX 复测](evidence/0.2.0/profiles/nvFinal/summary.csv)与 [Intel 复测](evidence/0.2.0/profiles/igFinal/summary.csv)。下表沿用 P50 / P95 口径，单位为毫秒。

| 实机场景 | RTX GPU | Intel GPU | RTX CPU | Intel CPU |
| --- | ---: | ---: | ---: | ---: |
| 林地 | 5.58 / 6.64 | 19.98 / 22.13 | 5.60 / 7.37 | 22.08 / 25.50 |
| 海上日出 | 10.14 / 10.63 | 24.44 / 26.99 | 10.19 / 11.21 | 26.94 / 30.25 |
| 飞行 | 7.15 / 11.35 | 19.64 / 21.50 | 7.18 / 11.76 | 21.82 / 24.91 |
| 水下光束 | 8.15 / 8.72 | 19.03 / 20.91 | 7.99 / 9.06 | 21.71 / 23.72 |
| 暴雨木屋 | 10.67 / 11.19 | 25.07 / 26.78 | 10.67 / 11.72 | 27.60 / 30.15 |
| 积水路面 | 7.68 / 8.18 | 19.83 / 21.30 | 7.51 / 8.56 | 22.36 / 24.91 |
| 末地城 | 5.45 / 6.43 | 12.76 / 14.81 | 5.50 / 6.60 | 15.11 / 17.90 |

## 主要阶段耗时

两台设备分别另跑 14 个场景，各 90 帧。下表为独立计时的中位数，单位为毫秒。每个区间加入全局屏障，包含额外同步成本。区间会因调度变化而改变，不能相加还原常规整帧。

| 场景与计算阶段 | RTX | Intel |
| --- | ---: | ---: |
| 森林 · 方向光阴影 | 0.28 | 0.66 |
| 森林 · 辐照度采样 | 0.59 | 0.86 |
| 森林 · 体积雾散射 | 0.21 | 0.50 |
| 森林 · 表面光照 | 1.04 | 2.18 |
| 云层内部 · 云层计算 | 1.06 | 3.51 |
| 洞穴 · 表面光照 | 2.90 | 6.02 |
| 日落湖岸 · 水体与合成 | 4.63 | 6.52 |
| 水下逆光 · 水体与合成 | 2.08 | 3.71 |
| 暴雨木屋 · 水体与合成 | 5.22 | 6.04 |
| 暴雨木屋 · 降水 | 0.16 | 0.29 |
| 暴雨木屋 · 时域重建 | 0.25 | 1.01 |
| 积水地面 · 光泽反射 | 0.49 | 1.35 |
| 末地城 · 浮岛 | 0.98 | 2.16 |

**复现**　在开发项目根目录依照 README 安装构建依赖，在开发实例把模拟距离调至 12，运行下列命令。开发任务默认加载源码编译结果。设置 `-Dvoxel.profile.isolate=true` 可加入隔离屏障，拍摄对照图可加 `-Dvoxel.fixedTime=17.75`，需要保留干燥过程时加 `-Dvoxel.drying=true`。采样后再录运动画面，原始 CSV 仅在标记为场景名的行上计算统计。

```powershell
./dev.ps1 runScenes '-Pscenes=daylight,forest,shore,water,ocean,cloud_deck,cave,window,torch,edit,flight,sunveil,shoal,crimson,citadel,storm,puddles,rain' -Pwidth=1920 -Pheight=1080 '-Dvoxel.distance=10' '-Dvoxel.samples=120' '-Dvoxel.waitHorizon=true' '-Dvoxel.clock=true'
python tools/profile.py run/voxel-gpu.csv --latest
```

## 源码分析与技术选择

- [Fabric 26.3 变更](https://www.fabricmc.net/2026/09/15/263.html)与本机 26.3 客户端、Sodium 0.9.2 的实际类核对后，选择保留区块调度器。Kavora 的 SodiumCapture 收集 CPU 四边形，KavoraMaterial 维持 Remix 资源引用。此版从光栅结果和客户端区块取数据，省去第二次上传完整场景几何。地形法线、材质分类和光照由 Sodium 顶点与额外渲染目标提供，复杂资源包依赖实际顶点布局。对照 [Kavora](https://github.com/water2004/kavora) 的材质路径，未引入 Remix 或光追加速结构。
- Horizon 的 VoxelMip 在 2³ 子格里按不透明度选代表材质并保留水高，VoxelMesher 对 32³ 区段做六面贪心合并。远景材质会丢失小孔与薄片，不能直接作为近场精确遮挡。近处使用环形区段页，未加载与空气分别编码。远处复用区块事件，把地表和水位降采样为 1、2、4 格宽的列。末地保留有限的悬空区间和缝隙。[Voxy 的降采样](https://github.com/MCRcortex/voxy/blob/1db539c05e86e9d655f4ba4af1a349ef239c938f/src/main/java/me/cortex/voxy/common/world/other/Mipper.java)也支持区分存储与绘制用途。
- [DDGI](https://jcgt.org/published/0008/02/01/) 的方向距离矩有助于薄墙可见性。[体素锥追踪](https://research.nvidia.com/sites/default/files/pubs/2011-09_Interactive-Indirect-Illumination/GIVoxels-pg2011-authors.pdf) 与 [VXGI](https://developer.download.nvidia.com/assets/events/GDC15/GEFORCE/VXGI_Dynamic_Global_Illumination_GDC15.pdf) 需要光学预滤波。粗占用可用于跳空，无法直接承担辐射预积分。本版采用 24 个固定方向的软件射线与六向辐照度，直接对上一次入射光做有限回馈，未实现完整 DDGI 距离矩。薄墙与强反差窗框是下一步检验可见性权重的重点。
- [Lumen](https://dev.epicgames.com/documentation/en-us/unreal-engine/lumen-technical-details-in-unreal-engine) 的屏幕优先查询和[单层水](https://dev.epicgames.com/documentation/en-us/unreal-engine/single-layer-water-shading-model-in-unreal-engine)的独立不透明输入适用于水面。[Hillaire 大气模型](https://sebh.github.io/publications/egsr2020.pdf)用于设计透射、多次散射和天空查找表。云层通过多尺度密度、自阴影和散射近似独立求解。参考 Kavora 的 OPAC 相函数和训练目录内的云网络，做过普通计算路径试验。低太阳高度时近似误差仍大，交付包没有加载网络权重。雾的入射光与表面出射光分开积分。
- 参考 [GPU Gems 水下焦散](https://developer.nvidia.com/gpugems/gpugems/part-i-natural-effects/chapter-2-rendering-water-caustics)、[体积雾散射](https://www.advances.realtimerendering.com/s2014/wronski/bwronski_volumetric_fog_siggraph2014.pdf)和 [Bruneton 的黑洞可视化](https://arxiv.org/abs/2010.08735)。视觉参考包括 Kavora 宣传片、52 张调色图与 52 张底片的缩略总览。末地天体、雨后水膜与水下光束按实时画面的需要单独设计。
- 另读了 [Photon](https://github.com/sixthsurge/photon/blob/e4b00e3c80c487dc6ee5aa9fb05ec0b216c6b3a6/shaders/include/lighting/lpv/blocklight.glsl)、[Rethinking Voxels](https://github.com/gri573/rethinking-voxels/blob/1fd788f2c897169b7fc3375f0cb77526a2e65dc9/shaders/lib/vx/lightPropagation.glsl)、[Complementary](https://github.com/ComplementaryDevelopment/ComplementaryReimagined/blob/81f5a909e26fbf9e34f89bbfd93fa336d5a29f50/shaders/lib/voxelization/reflectionVoxelization.glsl)、[Solas](https://github.com/Septonious/Solas-Shader/blob/2ebf0cfaf1302fef5475dc0b9ec52aad3ccea852/shaders/lib/pbr/waterReflection.glsl)及 [Revelation](https://github.com/HaringPro/Revelation/blob/4320e6047d4b5b83ae851f6e93666ca47c3e3ae2/shaders/program/clouds/Reconstruct.frag) 的边界混合、传播、离屏材质与云重建代码。项目没有引入这些实现或着色器资产。

## 限制和后续工作

1. 由 16³ 方块区段组成的 128×64×128 近场网格提供遮挡和材质，64×40×64 探针记录方向光照，另有 4 格粒度的发光体与气溶胶摘要和三档远景。楼梯等使用简化子格，植被可用薄片透光。细杆、重叠玻璃、薄墙与离屏实体仍会出现错误，远景不保留全部洞穴和悬挑。改进遮挡应优先覆盖这些区域。
2. 暴雨木屋耗时最长的阶段是水体计算。优先分离反射、折射和介质路径，记录每像素的遍历长度与屏幕查询命中率，再决定是否对低置信度像素降频。云层高空风场与低层运动近似仍可能产生重投影误差。地面湿度按世界维护，未逐块模拟长期积水。
3. 末地远景的早期试验曾在 NVIDIA 触发设备丢失。恢复主世界远景着色器并独立调度浮岛后，当前实机检查没有复现，底层驱动原因未确定。交付包在 RTX 2560×1440 和 Intel 1280×720 各完成八个机位的 Vulkan 核心与同步验证，均未记录验证层错误或警告。无 AMD、GTX 1660 或 RTX 3060 的实测，尚未覆盖长时间多人游戏、所有资源包或其他渲染替换模组。
4. 画册、影片与原始运行记录在本地 `evidence/0.2.0/`，未纳入 Git。源码归档不含游戏本体、缓存与本地媒体。
