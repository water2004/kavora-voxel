# 首版实机记录

2026-12-14，Windows，Minecraft 26.3，Java 25，Fabric Loader 0.20.1，Fabric API 0.165.0+26.3，Sodium 0.9.2。把构建产物放到独立测试客户端的 mods 中启动，开发场景模组单独加载。重新 clean build 后字节一致。

JAR SHA-256 为 `C6F83E7D0337FAEDE73C9584A20070EE057653DD3FE19A87D2456FEA772E6792`。

## 实测

同机、同种子、1920×1080、视距 10、模拟距离 5、关闭垂直同步和改进的透明度。每场景每设备取 100 帧。下表单位为毫秒，帧时间为中位数和第 95 百分位，其他列为各自中位数。

| GPU | 场景 | GPU 帧 P50 / P95 | 辐照度 | 云雾 | 表面与水 | 时域与输出 | CPU 帧间隔 P50 |
|---|---|---:|---:|---:|---:|---:|---:|
| RTX 5060 Laptop | 日间山谷 | 3.57 / 3.82 | 0.12 | 0.54 | 2.05 | 0.18 | 3.65 |
| | 河面 | 3.54 / 3.89 | 0.14 | 0.52 | 2.12 | 0.19 | 3.62 |
| | 双火把 | 2.12 / 2.27 | 0.08 | 0.12 | 1.02 | 0.15 | 2.12 |
| | 日落湖岸 | 3.50 / 3.79 | 0.12 | 0.55 | 2.05 | 0.14 | 3.53 |
| | 海上日出 | 3.78 / 4.01 | 0.12 | 0.63 | 2.15 | 0.14 | 3.79 |
| Intel Arc 140T | 日间山谷 | 10.24 / 11.91 | 0.24 | 1.28 | 5.37 | 0.76 | 10.95 |
| | 河面 | 10.94 / 16.37 | 0.26 | 1.26 | 5.29 | 0.83 | 11.76 |
| | 双火把 | 6.19 / 8.01 | 0.16 | 0.27 | 2.30 | 0.74 | 6.76 |
| | 日落湖岸 | 10.13 / 12.48 | 0.23 | 1.38 | 4.77 | 0.65 | 10.79 |
| | 海上日出 | 12.60 / 15.99 | 0.27 | 1.99 | 6.42 | 0.70 | 13.21 |

驱动为 NVIDIA 621.01 和 Intel 101.7026。Intel 测试仅在该子进程选择 Intel Vulkan 驱动。帧时间来自同一图形队列的 Vulkan timestamp query，按设备 timestampPeriod 换算，提交退休后读取。起点在 RenderSystem.executePendingTasks 之前，终点在交换链 blit 后、submit 前。覆盖常规世界、界面阶段和计算管线，不含 present、之前的游戏逻辑及 RenderPearl 在提交时前插的暂存命令。采集使用隐藏 HUD 的旁观视角。CPU 帧间隔包括游戏 tick、同步与等待。CSV 另列原有绘制、体素上传、输出拷贝、后续工作及 CPU 录制时间。分项中位数不能相加还原整帧。未以帧时间倒算或承诺游戏帧率。

**内存。** 10 区块对照中，设备本地堆 VMA 分配量为 NVIDIA 368.06–368.07 MiB，Intel 373.79–405.79 MiB，预留量约 530 和 736 MiB。混合计算自身分配分别为 74.25 和 70.97 MiB，另有游戏分配器管理的不透明颜色与深度副本，逻辑大小约 15.82 MiB，已计入 VMA 总量。集显使用共享内存。VMA 口径无法覆盖驱动、其他分配器或系统实际驻留量。CPU 侧体素镜像、队列和上传暂存区合计约 21 MiB，另有 Java 对象开销。

**移动与变化。** RTX 视距 16、模拟距离 12 的 19 个场景共有 3420 个采样帧。雨天 GPU P50/P95 为 4.16/4.31 ms。飞行机位在 180 帧内移动约 63 格，跨页更新 5 帧，单帧最大 1056 KiB，GPU P50/P95 为 2.70/3.22 ms，CPU 帧间隔 P95 为 4.37 ms。该轮 VMA 分配峰值 754.84 MiB，受连续截图、场景切换及暂存分配影响。另一次 10 区块测试在采样期放置和破坏两支火把，分别上传 288 KiB。水下、下界、末地成功走原有画面，回到主世界后恢复混合渲染。未测 AMD、GTX 1660、RTX 3060 或长时间游玩，没有同场景 Kavora 性能数据。

**原始材料。** 本地 `evidence/` 未进入 Git。`rtx-16` 有 17 张静帧和两组各 60 帧的原始 PNG，`baseline` 为最小框架加 Sodium 的同机位参照。不同运行的区块加载、实体和水波相位可能不同。`comparison` 下的 MP4 按 24 帧每秒回放，无插帧，播放速度与实际帧时间无关。`motion`、`shorepan` 在计时后录图，CSV 对应静止阶段。运动负载应读 `flight`。`rtx-10`、`intel-10` 和 `transitions` 各有原始 CSV、设备日志节选与汇总。云雾、材质、相机抖动的交互仍会在树叶和掠射倒影处产生闪烁。

## 源码与参考研究

- [Fabric 26.3 变更](https://www.fabricmc.net/2026/09/15/263.html)与本机 26.3 客户端、Sodium 0.9.2 的实际类核对后，选择保留区块调度器。Kavora 的 SodiumCapture 收集 CPU 四边形，KavoraMaterial 维持 Remix 资源引用。此版从光栅结果和客户端区块取数据，省去第二套几何上交。代价是从深度恢复的法线在轮廓处不够可靠。
- Horizon 的 VoxelMip 在 2³ 子格里按不透明度选代表材质并保留水高，VoxelMesher 对 32³ 区段做六面贪心合并。远景材质会丢失小孔与薄片，不能直接作为近场精确遮挡。沿用未知与空白分离的语义，先用环形页做近场。[Voxy 的降采样](https://github.com/MCRcortex/voxy/blob/1db539c05e86e9d655f4ba4af1a349ef239c938f/src/main/java/me/cortex/voxy/common/world/other/Mipper.java)也支持区分存储与绘制用途。
- [DDGI](https://jcgt.org/published/0008/02/01/) 的方向距离矩有助于薄墙可见性。[体素锥追踪](https://research.nvidia.com/sites/default/files/pubs/2011-09_Interactive-Indirect-Illumination/GIVoxels-pg2011-authors.pdf) 与 [VXGI](https://developer.download.nvidia.com/assets/events/GDC15/GEFORCE/VXGI_Dynamic_Global_Illumination_GDC15.pdf) 需要光学预滤波。粗占用可用于跳空，无法直接承担辐射预积分。当前轴向近似缺乏 DDGI 的距离矩，也没有多级锥追踪。空间方向采样不足时，应先改善可见性和插值。
- [Lumen](https://dev.epicgames.com/documentation/en-us/unreal-engine/lumen-technical-details-in-unreal-engine) 的屏幕优先查询和[单层水](https://dev.epicgames.com/documentation/en-us/unreal-engine/single-layer-water-shading-model-in-unreal-engine)的独立不透明输入适用于水面。[Hillaire 大气模型](https://sebh.github.io/publications/egsr2020.pdf)适合下一步替换解析天空。Kavora 的水面光学足迹、雾的入射方向与表面出射量分离值得保留。当前按投影足迹限制波频，尚未重建射线微分。
- 实际查看了 52 张调色图和 52 张底片的缩略总览。初轮出现的地板三角光斑改用格点方向矩后明显减弱，水面方格通过将离屏射线起点移至水面上方空气格消除，海平线改用远水位和透明深度共同判别。日落颜色、薄云结构、林间光束与 Kavora 的目标仍有距离。
- 另读了 [Photon](https://github.com/sixthsurge/photon/blob/e4b00e3c80c487dc6ee5aa9fb05ec0b216c6b3a6/shaders/include/lighting/lpv/blocklight.glsl)、[Rethinking Voxels](https://github.com/gri573/rethinking-voxels/blob/1fd788f2c897169b7fc3375f0cb77526a2e65dc9/shaders/lib/vx/lightPropagation.glsl)、[Complementary](https://github.com/ComplementaryDevelopment/ComplementaryReimagined/blob/81f5a909e26fbf9e34f89bbfd93fa336d5a29f50/shaders/lib/voxelization/reflectionVoxelization.glsl)、[Solas](https://github.com/Septonious/Solas-Shader/blob/2ebf0cfaf1302fef5475dc0b9ec52aad3ccea852/shaders/lib/pbr/waterReflection.glsl)及 [Revelation](https://github.com/HaringPro/Revelation/blob/4320e6047d4b5b83ae851f6e93666ca47c3e3ae2/shaders/program/clouds/Reconstruct.frag) 的边界混合、传播、离屏材质与云重建代码。项目没有引入这些实现或着色器资产。

## 下一轮优先级

1. 将当前成本最高的表面与水拆开测量。先做保守空区跳过、反射命中置信度可视化和水面运动向量，再判断 Hi-Z 和降低查询分辨率的收益。
2. 为可见表面提供真实几何法线、材质和运动信息，给近场缓存加入方向可见性，验证薄墙、彩窗、楼梯和林冠。超出近场后接稀疏多级数据与远景阴影。
3. 改善云层结构和曝光。Kavora 的两个云散射网络均可用普通 FP32 运算表达。独立小测试只验证过权重推理，不包含特征生成、天空缓存或游戏帧成本。训练说明与本机权重摘要有差异，需先确认版本与归一化，再考虑分帧缓存或预制 LUT。
