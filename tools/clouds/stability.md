# 原始游戏帧的时域检查

`stability.py` 读取 Minecraft Vulkan 客户端保存的连续 PNG，标出值得回看的帧和区域。它对画面中的运动、亮度变化、可追踪面积和空间细节分别计量，不给版本打总分。结果仅用于选取复核位置，最终请在原图对照页逐帧查看。

## 运行

使用 Python 3.10 以上版本及 NumPy、SciPy、Pillow。程序只使用一个 CPU 工作线程，Windows 下进程为 Idle 优先级。它不会启动游戏、调用 GPU、修改 PNG 或生成对照图。

在工作树根目录运行，以便读取与采集一致的 `Scene.java` 和 `Capture.java`。令 `$runs` 指向实验数据目录，`$out` 指向分析结果目录。各运行目录保留 `png/`、`run.json` 和 `console.log`。将下面命令中的运行名换成实测目录名。

```powershell
# 转镜，先检查天空，再以原生采样复核疑点
python tools/clouds/stability.py "$runs\pan" --scene cloud_pan --roi 0,.03,1,.81 --out "$out\quick"
python tools/clouds/stability.py "$runs\pan" --scene cloud_pan --roi 0,.03,1,.81 --scale 1 --out "$out\native"

# 固定视角、天气变化、穿云飞行分别运行
python tools/clouds/stability.py "$runs\fixed" --scene cloud_tower --out "$out\fixed"
python tools/clouds/stability.py "$runs\weather" --scene cloud_front --out "$out\weather"
python tools/clouds/stability.py "$runs\flight" --scene cloud_pierce --out "$out\flight"

# 与同档同轨迹的额外收敛序列做配准参考
python tools/clouds/stability.py "$runs\pan" --scene cloud_pan --reference "$runs\pan-settled" --out "$out\lag"

# 单元测试只验证数值算法及采集接口，不产生对照画面
python tools/clouds/test_stability.py -v
```

- 输入按 `png/场景名-000.png` 连续编号。最少三张。建议使用 60 至 300 帧。可在 `--scene` 前列出多个运行目录独立统计。
- 默认自动识别相机。固定镜头下云通常仍随风运动。
  `cloud_lock` 让风钟暂停，专门检验静止时的采样闪烁。`cloud_steady` 保持视角并推进风钟，与 `cloud_front` 组成天气变化对照。纯转镜使用实录垂直 FOV 和 Sweep 转角做透视校正。平移和飞行增加大范围局部跟踪，以适应近景视差。`cloud_front` 单列为气象变化场景。
- 对自定义轨迹可传 `--mode fixed`、`pan`、`translate`、`flight` 或 `weather`。独立运行时可用 `--source <Scene.java>` 指定实际机位源码。没有源码的转镜可指定 `--mode pan --turn 8 0 --pitch -28 --fov 77`，分别表示总偏航增量、总俯仰增量、初始俯仰和垂直视场角，单位为度。旋转模型假定视场角不变且 Sweep 在每个保存的姿势间线性推进。
- 默认分析整个画面。`--roi x0,y0,x1,y1` 以左上角为原点，范围均为 0 至 1。工具对窗口中心取整块，最终原图坐标在 `roi_pixels` 中。选择窗口后，同一镜头的所有版本都要使用相同参数。画面没有深度或云蒙版，树叶、水面、降雨、闪电和地形也可能产生信号，需结合原图判别。
- `--scale 2` 默认按 2 × 2 取平均。原生采样用 `--scale 1`。分析尺度不同会改变高频读数，不能跨尺度比较。默认 `--tile 80` 指 80 原像素边长的分析块。位移太大、视差边界或失去纹理时，优先检查有效覆盖和失配率。
- `--reference` 适用于同一版本、质量档、世界、时间、天气、曝光、轨迹、输出分辨率和帧数的补充采集。参考运行可以设 `-Dvoxel.settle=8`，每个姿势重复渲染后再保存一帧。正常运动序列保持 `settle=1`。它是相对收敛参考，仍可能带有偏差。不要用不同机位、不同天气进程或不同渲染版本代替。特别注意 `cloud_front` 的天气滤波会随重复渲染次数推进，通常不适合这种参考。

## 输出和复核

每个运行在 `--out/运行名/` 写出三份数据，重复使用同一输出路径会更新同名分析文件。

| 文件 | 内容 |
|---|---|
| `场景名.json` | 窗口、机位、采集配置、分项中位数、P95、最大值、有效帧数与候选记录 |
| `场景名.csv` | 逐帧指标。帧号与 PNG 三位后缀一致。相邻变化共 N−1 项，三帧量共 N−2 项 |
| `场景名-review.csv` | 每类最高优先级的候选。默认最多三处，可用 `--top` 调整。看候选帧及其前后两到三帧 |

`box` 使用原图坐标 `[x, y, 宽, 高]`，指示该帧此项信号最强的一块。对 P95 指标，位置用于找局部峰值。跨帧偏离程度以相邻前后最多各 15 帧的中位数为基线，按 1.4826 倍中位绝对偏差与固定噪声下限中较大者缩放。至少有 8 个邻居且偏离达到 3.5 倍才标记 `outlier`。这些门限只用于安排回看优先级。持续规律闪烁可能没有突出的单帧峰值。

## 如何理解读数

亮度为 PNG 的 8 位显示亮度码值，按 Pillow 的 L 转换。配准前使用分析像素尺度 σ = 0.72 的轻度高斯滤波，以减少像素相位和量化噪声。纯旋转先用相机投影矩阵补偿。再在小块内估计局部位移，比较正反跟踪的往返误差，排除越界和低频形态不一致的块。运动估计剔除局部平均亮度和对比度变化的影响。全画面亮度的仿射变化由已对齐块的均值稳健估计，单独记录。

| 指标 | 含义 |
|---|---|
| `raw_rms`、`rotation_rms`、`aligned_rms` | 在相同通过跟踪的小块和采样点上，分别测量原始、仅补偿旋转、再校正局部位移与整体亮度的相邻差 RMS，取块间 P90。用它们检查运动解释是否成立 |
| `motion_px`、`roundtrip_p90_px` | 相邻帧块中心运动中位数和正反配准误差 P90，单位为原图像素 |
| `visible_pct`、`tracked_pct`、`triple_pct` | 全部块中，分别能映射到前一帧、通过前一帧一致性检查、同时通过前后两帧检查的百分比 |
| `tracking_loss_pct` | 能映射到前一帧的块内，低频形态或双向跟踪失配的比例。大量失配需要查看遮挡或跳变，不能用此时剩余少量块证明整体稳定 |
| `brightness_step`、`gain` | 配准后各块平均亮度变化的中位数，以及对前帧拟合的全局亮度增益。快速天气、闪电和曝光异常应在这里单独复核 |
| `jump_p95`、`jump_peak` | 去除整体亮度变化和运动后的相邻差块 RMS，分别取 P95 和最大值。单向突变会出现在这里，需排除云体的真实发展 |
| `reversal_rms`、`reversal_p95`、`reversal_peak` | 当前帧偏出已对齐前后帧亮度区间的幅度，先减掉块内平均变化。分别取全体有效采样 RMS、块 RMS 的 P95 和最大值。单调的亮度演变不会贡献反向变化 |
| `reversal_pct_gt2`、`local_flash_p95` | 偏出区间超过 2 级的采样百分比，以及各块平均亮度局部脉冲的 P95。后者补充检查大面积亮暗交替 |
| `trail_bias`、`trail_pct` | 无参考的瞬态旧位置偏向及可用块占比。运动边缘出现偏向过去的残差时优先回看。恒定速度下持续拖尾有可能被运动补偿抵消 |
| `lag_reference`、`lag_pct` | 有参考时，相对收敛帧朝前一姿势残留的有符号系数及可用块比例。用前后帧的反对称变化方向拟合残差，并去除对称模糊的影响。正值提示偏向过去，不能直接换算为延迟或历史权重 |
| `textured_pct`、`detail_p90`、`detail_ratio` | 块内标准差达到 3 级的比例、两尺度亮度差的块 RMS 第 90 百分位、纹理块中细节 RMS 与亮度标准差之比的中位数 |
| `reference_rmse`、`reference_detail_ratio` | 与补充收敛帧的 RMSE，以及有足够参考纹理区域的细节强度中位比 |

先看有效面积、镜头运动和纹理量，再看时域波动。若反向变化减小的同时边缘细节、对比度或有纹理覆盖也下降，应优先排查模糊、稀云或遮挡差异。噪声同样会推高高频能量。不同云形间的时域读数只能作线索，不能单凭某一数值判定视觉优劣。有效区域不足时相应指标留空。

## 小云团的周期性颤抖

`cloud_hover_lock` 和 `cloud_hover` 使用穿云路径 `cloud_rise` 的首个姿势，风钟起点均为 340 秒。前者在第一张图起停止时钟，后者按 60 Hz 推进。每段各采 96 帧，跳过最初 24 帧让分批更新收敛。在 1920×1080 的原图上检查雪峰附近的白云，边界为左闭右开、上闭下开。

```powershell
python tools/clouds/check_patch.py "$runs\hoverBefore" "$runs\hoverHistory" "$runs\hoverFinal" --box 1344 176 1520 304
```

脚本在原始像素上计算 Pillow 的 8 位亮度、相邻帧差的均方根、二阶差分的均方根和间隔 64 帧的差。最后一个数仅含 8 对样本，需与相邻帧结果和着色器周期一起解读。正常风场下，平移也会产生亮度差。二阶差分能消去线性变化，仍会包含真实的云边移动。
