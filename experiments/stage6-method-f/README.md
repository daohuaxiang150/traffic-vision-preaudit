# 方法 F：轻量车牌四角点矫正模型与端到端串联

> 阶段 6 追加实验（v1.0.0 之后），2026-12-04 完成并定案。
> 本目录只含代码与结论摘要；ONNX 模型文件不入 git，单独备份。

## 动机

方法 D 的对照实验证明：完整管线 D1（76.85%）与「我方检测框 + 独立 CRNN、无矫正」D2（39.72%）之间的差距不在检测、不在识别器家族，而在中间缺失的**四角点定位 + 透视矫正**环节。方法 E 的自训识别器在真值角点矫正下可达 93.00%（rect_test 口径），但系统本身没有矫正模块。方法 F 即补齐这一环：训练一个轻量角点定位模型，串联成可部署的端到端链路。

## 链路

```
YOLOX 检测框（外扩 0.10 轴向裁剪）
  → plate_rectify.onnx 预测四角点 [TL, TR, BR, BL]
  → warpPerspective 到 256×80
  → plate_rec.onnx（方法 E 识别器，冻结复用）
```

几何门 gate（凸四边形 + 面积比 0.10~1.20）不过时回退为直接识别裁剪图，永不抛错（见 `plate_chain_infer.py`）。

## 模型

- 结构：CoordConv（坐标通道拼接）+ 深度可分离卷积主干，保留 4×4 空间网格（不做全局池化）→ 全连接回归 8 个归一化坐标；末层零初始化 + 典型牌面四边形偏置。
- 参数量 135,352（FP32 约 0.54MB）；导出 ONNX 676,457 字节（0.68MB）。
- 损失：Wing loss（像素单位，w=10, eps=2）。
- 训练：45 epoch，AdamW lr 1e-3（cosine + 2 epoch warmup），batch 256，AMP；每 5 epoch 以 manifest val 集真实检测框做端到端识别率选优，最佳为第 15 epoch（val exact 88.89%）。ONNX 导出后 torch/ORT 一致性 max err 1.49e-07。

## 数据与防泄漏

- 训练缓存 110,173 张方形裁剪（边长 = 1.6 × 车牌包围盒最大边，114 灰边补齐），来源为 CCPD2019 各子集 + CCPD2020 绿牌池，扫描优先级使 tilt（28,173）、rotate（5,022）、challenge（31,763）等难例充足；与方法 E 的宽高比 sanity 门不同，本方法**不做宽高比过滤**，大角度斜牌完整保留。
- 排除：manifest val+test（basename ∪ 三元组键）命中 2,273；rect_test 以车牌文本通道复核剔除 885 行；最终训练 109,288 行，与 val+test+rect_test 零重叠（构建期断言）。
- 角点顺序在原始样本上由 `order_points` 一次性固定；**增强后绝不二次 order_points**（大角度旋转后几何重排会发生 90° 跳变，实测 60° 时偏差 84px），角点只随同一变换矩阵搬运；随机旋转 ±35°，几何变换补边灰 114。

## Phase 0 审计

真值角点 warp → 识别器：tilt 5/5、rotate 5/5 全对，矫正图肉眼核对方向正确；green 抽样 5 张全错，经诊断为远景小牌（原图牌宽 59~75px）的识别器分辨率极限，与 warp 几何无关（同批样本不矫正直裁同样读错；真实 test 集 green 为 91.0%）。

## Phase 3 结果（test 1080，三口径同场）

| 口径 | 精确匹配 | 字符准确率 |
|---|---|---|
| E（无矫正） | 60.09% | 84.81% |
| **F（角点模型矫正）** | **86.20%（931/1080）** | **97.33%** |
| E*（真值角点矫正，上限参照） | 85.74% | 96.67% |

F 分子集精确匹配：base 99.2%、weather 98.75%、rotate 94.29%、green 91.0%、fn 87.5%、tilt 86.25%、db 68.0%、challenge 66.25%、blur 61.0%。矫正触发率 100%（gate 无回退）。

对照：D1 76.85%、D2 39.72%、A（整图 OCR）36.11%、B（级联无矫正）32.96%。**学习到的角点与真值角点持平（F 与 E* 仅差 5 张）**，说明角点定位已不再是瓶颈；剩余错误集中在 blur / challenge 等矫正无法挽救的子集。

## 体积与延迟

- plate_rectify.onnx 0.68 MB（676,457 字节）+ plate_rec.onnx 2.59 MB（2,593,635 字节）= 串联总计 3.27 MB（3.12 MiB，3,270,092 字节）。
- 链路延迟（不含检测）：原云端实验均值 3.34ms/张（实验期角点模型会话限 1 线程、识别器会话未显式限线程；当前入库版 `plate_rec_infer.py` 已默认 `threads=1`，本地 Windows CPU 10 次热态串联实测均值 2.63ms/张）。

## 外部依赖说明

- 离线训练依赖声明见 `requirements-train.txt`（仅用于独立训练环境，严禁混入 `ai-service/` 运行时依赖）。
- 默认数据与产物根目录可通过环境变量 `CCPD_WORKSPACE_ROOT` 覆盖（默认 `/mnt/workspace`）。
- 本目录脚本依赖外部方法 E 脚本 `plate_rec_infer.py`（提供 `PlateRecognizer`）与 `ablation_ocr.py`（提供 `decode_ccpd_plate`、`YoloxOnnxDetector`、`DetectionBox`、`crop_expanded_box`、`PLATE_CLASS_ID`），二者原属前置实验包，现已一并纳入本目录。

## 文件

| 文件 | 作用 |
|---|---|
| `rect_common.py` | 角点排序、warp、几何有效性与 gate、文件名解析 |
| `prepare_rectify.py` | 方形缓存构建与防泄漏排除 |
| `phase0_audit.py` | Phase 0 前提审计（真值 warp → 识别） |
| `train_rectify.py` | 角点模型训练、端到端选优、ONNX 导出与一致性校验 |
| `eval_chain.py` | Phase 3 三口径（E / F / E*）同跑评估 |
| `plate_chain_infer.py` | 可部署串联推理（含几何回退） |
| `plate_rec_infer.py` | 方法 E 车牌识别 ONNX 推理封装（零 PyTorch 依赖，默认单线程 `threads=1`） |
| `ablation_ocr.py` | 前置消融与通用辅助（`decode_ccpd_plate`、`YoloxOnnxDetector`、`DetectionBox`、`crop_expanded_box`、`PLATE_CLASS_ID`） |
| `requirements-train.txt` | 独立离线训练环境依赖声明 |
