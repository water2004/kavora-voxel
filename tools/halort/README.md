# HaloRT 低云散射实验

这是给固定机位做光照对照的工具。正式模组没有 Python、CUDA 或 HaloRT 依赖。每次运行 `stage.py` 都会把当前源码复制到 `.dev/halo/project`，只在这个临时项目中挂接额外的 Vulkan 调度和读回。不要在临时项目里编辑源码，也不要同时启动多个采集实例。

[论文 §4.3–4.4](https://arxiv.org/html/2611.12103v1) 和 [作者的 MIT 实现](https://github.com/rendervous/HaloRT/tree/d95833b6dac4a63879953488ff398a84b14c4869) 是方法和模型的来源。原仓库只提供推理。这里自行实现体积路径追踪、采集、微调和评估，只研究一个单位方向光。保持现有高云、天空和地面边界照明以及环境反射不变。

## 复现

从仓库根目录运行。需要项目现有的 Java 25 和 Fabric 开发环境。以下为本次 Windows 测试的依赖版本。其他 PyTorch 后端需要自行验证。先构建常规模组以准备 Gradle 依赖。

```powershell
./dev.ps1 build
$dir = Join-Path $PWD '.dev/halo'
New-Item -ItemType Directory -Force $dir | Out-Null
$env:TEMP = $env:TMP = $dir
$env:PIP_CACHE_DIR = Join-Path $dir 'pip'
$env:PYTHONPYCACHEPREFIX = Join-Path $dir 'pyc'
$env:CUDA_CACHE_PATH = Join-Path $dir 'cuda'
git clone https://github.com/rendervous/HaloRT.git "$dir/HaloRT"
git -C "$dir/HaloRT" checkout --detach d95833b6dac4a63879953488ff398a84b14c4869
py -3.12 -m venv "$dir/env312"
$py = "$dir/env312/Scripts/python.exe"
& $py -m pip install torch==2.11.0 --index-url https://download.pytorch.org/whl/cu128
& $py -m pip install numpy==2.5.4 einops==0.8.2 packaging==26.3
```

固定 1280×720 视口、6 区块视距、时间偏移 125 秒，云图 640×360。已有全部游戏资源时可以给 `stage.py` 加 `--offline`。不加 `--run` 只生成隔离源码。截图和时间戳写入 `evidence/halort/<模式>`，训练数据和权重保留在 `.dev/halo`。

```powershell
& $py tools/halort/stage.py capture --run
& $py tools/halort/infer.py
& $py tools/halort/stage.py replay --run
& $py tools/halort/stage.py pt --run
& $py tools/halort/adapt.py fitted
& $py tools/halort/adapt.py multi
& $py tools/halort/stage.py fitted --run
& $py tools/halort/stage.py multi --run
& $py tools/halort/stage.py renderer --run
& $py tools/halort/score.py
& $py tools/halort/stage.py pt --run --verify
& $py tools/halort/score.py --verify
& $py tools/halort/stage.py pt --run --deeper
& $py tools/halort/score.py --deeper
& $py tools/halort/stage.py reference --run
& $py tools/halort/bench.py
& $py tools/halort/padding.py
```

## 多天气 4096 spp 训练

使用上面建好的环境和两个旧模型。单独进行新训练只需要作者的初始权重，最后的同机位比较还会读取上一轮的 `multi`、`fitted`、`pairs` 和 `verification`。请按顺序运行，采集和回放共用同一份隔离客户端。

```powershell
& $py tools/halort/survey.py --offline
& $py tools/halort/train_survey.py
& $py tools/halort/score_survey.py --renderer --replay --offline
```

数据和模型位于 `.dev/halo/survey`。第一步生成固定清单 `views.json`，分开选择训练、验证和盲测的天气图区域。在同一批游戏区块上改变低云天气图原点、垂直平流时刻、降雨强度、游戏时钟、观察高度和朝向。保留游戏的液态云形态函数与相函数。每个视角采集 256×256 的方向光特征和路径标签。每个命中云层的像素追踪 32 批，每批 128 条条件路径。工作组共享主光线上的消光区间，后续散射各自采样。默认把每批拆成八次交错行调度，避免很长的单次 GPU 提交。若中断，重复相同命令可跳过已经原子写入的完整视角。

三个实验分别从同一份 `halo_dir.pt` 开始。训练数据只用新采集的路径标签。每轮打乱所有含云训练视角，随机水平翻转，以两张图为一批更新 AdamW。每轮用指数平均权重在完整训练集和独立验证集测量混合损失，保留验证损失最低的 `weights.pt`。从 0.0002 开始，连续五轮未取得至少 0.2% 的相对改善就把学习率乘以 0.2，到 0.000002 后再次达到同一条件即停训。再次运行时校验训练与验证文件的摘要，从 `resume.pt` 恢复。每轮指标见各自的 `curve.csv`。

| 模式 | 输入 | 监督信号 |
|---|---|---|
| fitted | 原有八项特征 | 低云方向光的所有散射阶数 |
| angular | 增加散射角余弦、视线和光源的垂直分量、对数相函数 | 低云方向光的所有散射阶数 |
| multi | 和 angular 相同 | 二次及以上散射，合成时加回游戏单次散射 |

`blind.csv` 为新机位，`original.csv` 为之前四个 640×360 云图机位。两组参考均为 4096 spp。比较同一物理量时请使用总方向光的 `*_nL1` 列。带 `_higher` 的列只和高阶参考比，`first` 只对应单次散射。`*_bias` 是相对总能量偏差。回放图片写入 `replay`。实验中 `angular` 在查看首轮盲测后追加，使用原有训练和验证划分。三组都没有在盲测集上更新权重。

## 12 输入完整方向光的逐帧计时

完成多天气训练后，在 Windows、CUDA 和 Vulkan 环境下运行 `& $py tools/halort/live.py --offline`。这项实验只修改隔离客户端的临时源码。它在六个固定视角用同一张 GPU 交替测量当前渲染和三个推理配置。测试期间暂时解除帧率限制，保留原有选项文件。数据写入 `.dev/halo/survey/live/<高度>`，可用 `--report` 重新汇总。

每帧先在 Vulkan 生成 12 个半精度特征，提交并等待，映射回主机。独立的 PyTorch 进程用 CUDA Graph 推理，通过共享内存返回该帧结果，再由 Vulkan 合成。原型以同步方式执行，包含额外提交、读回、进程通信、上传和排队，尚未实现显存直接共享。正式模组不加载这个进程。

- `current` 为原渲染，`full` 为训练评估采用的整图补齐，`local` 将额外的窗口补齐限制在注意力层，`half` 在 local 基础上将两个输入轴再各缩半。后两种配置会改变网络输出。
- 每次切换后舍去前 12 帧和末尾 4 帧。默认每段 64 帧，每个机位依次运行 current、full、local、half、current、full。以 `interval_ms` 衡量客户端连续帧间隔。Vulkan 首尾时间戳 `gpu_frame_ms` 包括队列空闲和主机等待。
- `halo_profile_ms`、`halo_infer_ms`、`halo_compose_ms` 分别是提取特征、跨接口推理和合成的 Vulkan 时间区间。`cuda_ms` 用 CUDA Events 记录网络及补齐、缩放和输出整理。`handoff_ms` 为逐帧用推理区间减去 CUDA 计算的差，包含传输和同步。各项百分位独立计算。

## Vulkan NV 协作矩阵推理

沿用上面的 `angular/weights.pt` 和六机位测试。先运行校验，再单独计时。加 `--fma` 可以用相同的数据布局和调度改跑常规 FP32 乘加。两条路径都只在 `.dev/halo/project` 中启用。正式模组没有新增设备要求。

```powershell
& $py tools/halort/nv_live.py --offline --scenes cloud_noon,cloud_rim --span 24 --dump
& $py tools/halort/nv_live.py --offline
& $py tools/halort/nv_live.py --offline --height 1080 --fma
```

导出器将模型打包成半精度权重和按输入尺寸生成的调度表。每帧的特征、卷积、归一化、注意力、输出和合成共用游戏的 Vulkan 命令缓冲。网络中通道数为 16 的倍数的卷积使用 [VK_NV_cooperative_matrix](https://docs.vulkan.org/refpages/latest/refpages/source/VK_NV_cooperative_matrix.html)，每个 32 线程子组处理 16 个相邻像素，16×16×16 半精度乘法，单精度累加。最后投影到单个输出的操作和注意力使用普通计算着色器。对照版只更换卷积乘加，保留相同的半精度存储、激活函数和中间数据格式。

输出在 `.dev/halo/survey/nv/<高度>` 或 `fma/<高度>`。使用 `--report` 和原测试参数重新汇总。每个分辨率的 `graph.bin` 只适用该次视口。三个推理档位共用能容纳最大档位的暂存空间，日志中的分档内存是单独执行该档位所需的权重与中间张量大小。

- `--dump` 单独写入对应后端的 `validation/<高度>`。额外读回每个机位三个档位的输入和输出，用相同输入运行 PyTorch，写入 `agreement.csv`。这里的 nL1 衡量实现之间的数值误差。路径追踪参考的误差单独计算。读回轮次不用于计时。
- `summary.csv` 里的 `network_ms` 从输入补齐到最终投影、插值和掩码。首层卷积单列于 `nv_conv16_ms`，其他网络层合并计入 `halo_network_ms`。`cloud_ms` 是对应帧的特征生成、推理与合成之和，原渲染取 `volume_ms`。其余共用的天气、云影和后处理只计入整帧。

## 数据与测量边界

- `capture` 的画面保留现有渲染，另一个计算通道输出原版网络所需的四个交互深度、光学厚度、各向异性、太阳可见性和反照率。用 2,000 米对应模型空间一个单位。低云反照率为 1，三个颜色通道共享一次推理。
- `pt` 的 `.ptdata` 是唯一训练数据。前 12 个浮点数为八项特征和四项角度信息，最后四项是多次散射和、单次散射和、交互概率和多次散射平方和。采样数和种子在 `trace.json`。首次交互按游戏主光线的分段光学厚度条件采样。之后在 1024×1024×96 的半精度液态云密度场中用 delta tracking，按 OPAC 逆分布采样方向。下一次碰撞与太阳的连接混合光路方向和太阳方向的两个提议，仅光路方向继续。48 次碰撞截断、有限空间和体素插值都有偏差。独立随机种子只能帮助估计采样误差。
- 路径采集时，屏幕仍显示普通游戏画面。`pt` 生成 512 spp 的训练和评估图。`--verify` 在逆光、正午、雨天和日出四个机位另用独立种子跑 4,096 spp。`--deeper` 在五个机位用 512 spp 检查 128 次散射的结果。用 `score.py --verify` 导出每单位入射光的条件散射值，再运行 `reference` 才能看到路径追踪参考合成。
- `replay` 用原版权重。`fitted` 从同一原版权重开始，微调八输入的完整方向散射。`multi` 独立地从原版权重开始，额外输入散射角余弦、视线和光源方向的垂直分量及对数相函数，预测二次及以上散射，保留现有单次散射。两个模型均用 60 个训练视角和 16 个未参加梯度更新的评估视角。采用 AdamW、水平翻转、随机裁剪、论文的线性及对数 L1 组合，每步两个 256×256 裁剪，1,600 步。没有重做论文的环境光分支、随机材质或全规模训练。
- `renderer` 的 `.pairs` 只供评估，提供现有渲染器的基准和混合方案中的单次散射。误差在大气、亮部压缩和色调映射前计算。归一化 L1 为所有绝对误差之和除以参考亮度总和。结果不代表最终截图的感知差异。
- Vulkan 时间戳、PyTorch CUDA Events 和截图属于分开的实验。离线回放只在换机位时上传散射结果，未包含实时推理和跨接口同步。宽度对照用随机权重，只比较执行成本。局部补齐会改变边界上下文，需同时考虑误差。
