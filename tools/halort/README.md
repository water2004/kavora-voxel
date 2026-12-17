# 体积云光传输训练与验证

正式模组已打包模型、权重和 Vulkan 计算着色器，无需安装 Python、CUDA 或 HaloRT。每次运行 `stage.py` 都会把当前源码复制到 `.dev/halo/project`，只在这个临时项目中挂接额外的 Vulkan 调度和读回。不要在临时项目里编辑源码，也不要同时启动多个采集实例。

[论文 §4.3–4.4](https://arxiv.org/html/2611.12103v1) 和 [作者的 MIT 实现](https://github.com/rendervous/HaloRT/tree/d95833b6dac4a63879953488ff398a84b14c4869) 是方法和模型的来源。原仓库只提供推理。这里自行实现体积路径追踪、采集、微调和评估，先比较方向光的不同预测目标，再将高云、上下边界照明和环境反射纳入同一个模型。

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

## 游戏内的两层体积云

正式模组只打包一份 12 输入、双输出权重。对每层云的每条视线，第一项预测给定首次碰撞时，单位方向光经过单次和所有高阶散射后的辐亮度。第二项预测光路从上半球逸出的比例。使用保守散射近似，下半球比例取补数。游戏计算云密度、视线透射率、真实入射光谱、地面回照和大气合成。两层之间仍按可见性合成，没有跨层路径追踪。

低层水云和高层冰云各执行一次相同的网络，共用中间张量。主视图与离屏环境贴图各自按投影生成特征。输入和输出逐点对应。为配合网络内部的六次下采样，边界补齐至 64 的倍数，注意力窗口单独补边。视图边缘复制，环境贴图经度按周期延拓。GPU 按可见性跳过整层无贡献的推理。正式实现仅使用 Vulkan。设备需支持 KHR 协作矩阵、计算子组洗牌、半精度输入和单精度累加，以及着色器使用的矩阵尺寸。选择标准档或设备无法满足要求时走解析双流近似。

先按上面的流程准备多天气数据及 angular 权重，再运行

~~~powershell
& $py tools/halort/transport.py liquid --offline
& $py tools/halort/transport.py ice --offline
foreach ($layer in "liquid","ice") {
    & $py tools/halort/transport.py $layer --environment --train 8 --valid 2 --blind 2 --offline
}
& $py tools/halort/transport.py ice --dense --train 16 --valid 4 --blind 4 --offline
& $py tools/halort/transport.py liquid --forward --train 16 --valid 3 --blind 3 --offline
& $py tools/halort/train_survey.py --mode joint --folder "$dir/transport" --lr 0.00012
& $py tools/halort/package_cloud.py "$dir/transport/joint/weights.pt"
./dev.ps1 build
~~~

补充数据包括 136 个常规视角和 22 个逆光窄视场，每个命中像素 4096 条条件路径，最大散射次数 128。末四个分量依次是多次散射、单次散射、上半球和下半球贡献总和。它们已乘以首次碰撞概率。训练时加入原多天气方向光数据中每八个视角取一个的子集，保留训练与验证划分。旧数据只监督方向光。联合训练选择验证损失最低的权重。盲测结果在 .dev/halo/transport/joint/blind.csv，按游戏网格的补边规则对完整视角评估，报告方向光归一化绝对误差与按逸出概率加权的上半球绝对误差。有限体素域、半精度密度和截断仍会引入偏差。

逆光采集在各自的数据划分内按光源附近的光学厚度分层抽样，沿光源方向重新追踪 160 × 128 条主视线，覆盖 1080p 下两档云分辨率的角采样间距。第 12 项特征用两次散射的一阶矩 g² 计算 Henyey–Greenstein 宽瓣参考。超出宽瓣的相函数峰值按直射分量在直射与各向同性漫射估计之和中的占比加权。路径标签仍使用完整 OPAC 相函数。训练端的 `joint.features` 与运行时的 `transportPhase` 需保持一致。

上面的联合训练可以从 angular 独立开始。本轮从 a9ec8fb 的联合检查点开始微调。把原有 `joint` 输出目录另存为 `joint_nearest`，在联合训练命令中使用 `--init "$dir/transport/joint_nearest/weights.pt" --lr 0.000016`。训练时将一份输入随机平移，在重叠区域对齐直射光与上下边界的预测，惩罚相同视线上的差异。验证集继续按原始路径追踪标签评分。每条视线在游戏中只推理一次。

编码器每次减半前按两个轴分别使用 [1, 2, 1] / 4 滤波。打包时与四个相位的权重合并成步长为 2 的 4 × 4 卷积。解码器按像素中心双线性插值。注意力按查询位置取 7 × 7 邻域，越界时复制边缘，工作组之间共享相同的邻域定义。修改这些运算后需同时更新 `joint.py`、`graph.py` 和对应着色器，并重新打包 `transport.bin`。

固定天气转镜测试可使用以下参数。将 `voxel.fullClouds` 改为 `false` 测半分辨率，或将 `voxel.cloudCompare` 改为 `standard` 测标准档。不同运行共用截图文件名，比较前先保存各次输出。

~~~powershell
./dev.ps1 runScenes -Pscenes=cloud_pan -Pwidth=1280 -Pheight=720 "-Dvoxel.distance=6" "-Dvoxel.fixedTime=125" "-Dvoxel.samples=64" "-Dvoxel.burst=48" "-Dvoxel.waitHorizon=false" "-Dvoxel.cloudCompare=detailed" "-Dvoxel.fullClouds=true"
~~~

用下列命令交替测量标准与细致，按次序各运行两段。每段 64 帧，跳过开头 12 帧和结尾 4 帧。主视图包括特征、推理及合成，环境贴图单列。整帧含其余渲染通道。CPU 帧间隔取下一帧开始时的记录。在 runScenes 加入 `-Dvoxel.fullClouds=true` 可按屏幕分辨率逐像素测试。上一个实验阶段的 CUDA 桥接和 NV 专用基准留在 Git 提交 f685e95 中。

~~~powershell
./gradlew.bat runScenes "-Pscenes=cloud_rim,cloud_noon,cloud_rain,clouddawn,forest,shore,cloud_ice,cloud_moon" -Pwidth=1920 -Pheight=1080 "-Dvoxel.distance=6" "-Dvoxel.cloudCompare=moving" "-Dvoxel.fixedTime=125" "-Dvoxel.samples=256"
& $py tools/halort/compare_clouds.py run/voxel-gpu.csv
~~~

## 早期单层实验的数据与测量边界

- `capture` 的画面使用标准渲染，另一个计算通道输出原版网络所需的四个交互深度、光学厚度、各向异性、太阳可见性和反照率。用 2,000 米对应模型空间一个单位。低云反照率为 1，三个颜色通道共享一次推理。
- `pt` 的 `.ptdata` 是唯一训练数据。前 12 个浮点数为八项特征和四项角度信息，最后四项是多次散射和、单次散射和、交互概率和多次散射平方和。采样数和种子在 `trace.json`。首次交互按游戏主光线的分段光学厚度条件采样。之后在 1024×1024×96 的半精度液态云密度场中用 delta tracking，按 OPAC 逆分布采样方向。下一次碰撞与太阳的连接混合光路方向和太阳方向的两个提议，仅光路方向继续。48 次碰撞截断、有限空间和体素插值都有偏差。独立随机种子只能帮助估计采样误差。
- 路径采集时，屏幕仍显示普通游戏画面。`pt` 生成 512 spp 的训练和评估图。`--verify` 在逆光、正午、雨天和日出四个机位另用独立种子跑 4,096 spp。`--deeper` 在五个机位用 512 spp 检查 128 次散射的结果。用 `score.py --verify` 导出每单位入射光的条件散射值，再运行 `reference` 才能看到路径追踪参考合成。
- `replay` 用原版权重。`fitted` 从同一原版权重开始，微调八输入的完整方向散射。`multi` 独立地从原版权重开始，额外输入散射角余弦、视线和光源方向的垂直分量及对数相函数，预测二次及以上散射，保留现有单次散射。两个模型均用 60 个训练视角和 16 个未参加梯度更新的评估视角。采用 AdamW、水平翻转、随机裁剪、论文的线性及对数 L1 组合，每步两个 256×256 裁剪，1,600 步。没有重做论文的环境光分支、随机材质或全规模训练。
- `renderer` 的 `.pairs` 只供评估，提供标准双流近似的基准和混合方案中的单次散射。误差在大气、亮部压缩和色调映射前计算。归一化 L1 为所有绝对误差之和除以参考亮度总和。结果不代表最终截图的感知差异。
- Vulkan 时间戳、PyTorch CUDA Events 和截图属于分开的实验。离线回放只在换机位时上传散射结果，未包含实时推理和跨接口同步。宽度对照用随机权重，只比较执行成本。局部补齐会改变边界上下文，需同时考虑误差。
