# Traffic Vision Pre-Audit (`traffic-vision-preaudit`)

[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Java](https://img.shields.io/badge/Java-25_LTS-orange.svg)](#技术栈总览)
[![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.x-6DB33F.svg)](#技术栈总览)
[![Python](https://img.shields.io/badge/Python-3.13-3776AB.svg)](#技术栈总览)
[![Vue](https://img.shields.io/badge/Vue-3.5_+_TypeScript-4FC08D.svg)](#技术栈总览)
[![Tests](https://img.shields.io/badge/Full--Stack_Tests-148_Passing-brightgreen.svg)](#核心工程与算法亮点)

> [!IMPORTANT]
> **免责声明**：本项目仅用于计算机视觉与软件工程技术研究及演示，**非官方交通执法系统**。系统仅提供多媒体证据形式合规性与视觉质量预审辅助，不作任何法律定性或行政处置，所有预审输出仅供人工辅助参考。

---

## 项目简介

`traffic-vision-preaudit` 是一套面向复杂街景图像与短视频证据的**智能视觉预审与人工复核编排系统**。系统采用前后端分离与独立 AI 视觉推理微服务架构，贯通「移动端 / Web 采集上报 → 媒体防篡改接入与规则预检 → YOLOX / ONNX 视觉检测与车牌矫正识别 → 异步状态机评分路由与三级优先队列 → 人工工作台乐观锁领单签发」完整工程闭环。

---

## 核心工程与算法亮点

### 1. 自研轻量车牌四角点透视矫正模型（端到端 ONNX CPU 串联）

针对真实街景中大角度倾斜、旋转车牌直接裁剪导致识别率骤降的问题，在 [`experiments/stage6-method-f/`](experiments/stage6-method-f/README.md) 中设计并实现了轻量级四角点回归与透视矫正链路：

* **模型结构与训练**：采用 **CoordConv + 深度可分离卷积 + Wing Loss** 回归归一化四角点坐标，基于 **109,288** 条 CCPD 严格防泄漏训练集（与验证/测试集零重叠校验）完成训练与端到端选优，并内置凸四边形与面积比几何门安全回退机制。
* **独立测试集实测表现（1,080 张）**：整牌精确匹配率由无矫正基线的 **60.09%** 提升至 **86.20%**，字符准确率达到 **97.33%**。
* **轻量化与 CPU 推理性能**：串联 ONNX 模型（`plate_rectify.onnx` + `plate_rec.onnx`）总体积仅 **3.27 MB**，本地 CPU 单线程推理均值 **2.63 ms/张**，零 PyTorch / AGPL 运行时依赖。

### 2. 高并发异步编排、优先级队列与优雅降级

* **异步状态机 + 三级优先队列**：基于 Java 25 虚拟线程驱动异步预审流水线，结合四维复核评分模型与 **Valkey ZSet 三级优先级队列**（`HIGH_PRIORITY` / `MINOR_DEFECT_CHECK` / `PROPOSED_REJECT`，支持 MySQL 自动兜底）。
* **乐观锁并发控制**：终审领单（`claim`）与签发（`signoff`）结合 MyBatis-Plus `@Version` 乐观锁与不可篡改审计日志（`review_signoff_log`）。在 **20 并发同步抢单压测**下严格实现 **1 成功 / 19 冲突（0 超领，P50 41.83 ms / P95 57.22 ms）**。
* **离线降级与双层合规守卫**：AI 服务离线或超时自动切换至 `BACKEND_FALLBACK` 降级路径；同时通过双层输出合规守卫（`ComplianceOutputGuard.java` + `compliance_guard.py`）与构建期静态红线扫描脚本（`scripts/check_redline.py`）确保所有系统输出严守「仅辅助预审」边界。

### 3. 全栈自动化测试覆盖

全栈构建了单元、集成、端到端与并发探针多层级测试体系，**共 148 项全栈自动化测试全部通过**：

| 测试维度 | 技术框架 | 通过用例数 | 覆盖重点 |
| :--- | :--- | ---: | :--- |
| 后端单元与集成测试 | JUnit + Testcontainers (MySQL 8.4 / Valkey) + WireMock | **73** | RBAC/JWT、规则引擎、乐观锁抢单、状态机与降级链路 |
| AI 视觉与合规单测 | pytest + ruff | **31** | YOLOX/OCR 封装、OpenCV 五因子质检、合规输出守卫 |
| 前端组件与状态单测 | Vitest 3 + TypeScript strict | **39** | 表单预检、SVG 标注坐标映射、工作台交互与权限守卫 |
| 跨服务端到端测试 | Playwright E2E | **5** | 市民上报、AI 预审、民警抢单签发与管理端看板完整链路 |

---

## 系统微服务架构

```mermaid
flowchart LR
    subgraph Clients["多端接入层"]
        Web["Vue 3.5 Web 三端工作台<br/>市民端 / 复核工作台 / 管理看板<br/>(:5173)"]
        Android["Android 采集端<br/>Kotlin + Jetpack Compose + CameraX"]
    end

    subgraph Backend["业务控制面 (:8080)"]
        API["Spring Boot 4 + Java 25 虚拟线程<br/>JWT / RBAC / OpenAPI"]
        Engine["媒体接入 (SHA-256 / EXIF / FFprobe)<br/>规则引擎 + 异步状态机编排"]
        Queue["四维评分 + 乐观锁 (@Version)<br/>双层合规守卫 & BACKEND_FALLBACK"]
    end

    subgraph AI["AI 视觉与摘要服务 (:8001)"]
        FastAPI["Python 3.13 + FastAPI"]
        Vision["ONNX Runtime (CPU)<br/>YOLOX + RapidOCR 3 + OpenCV 五因子质检"]
        Guard["规则条文摘要 + 合规输出守卫"]
    end

    subgraph Infra["存储与队列基础设施"]
        MySQL[("MySQL 8.4 LTS<br/>业务数据 & 审计日志")]
        Valkey[("Valkey 9<br/>ZSet 三级优先级队列")]
        Storage[("本地只读存储 / RustFS (S3)<br/>原始媒体 + HTTP 206 流")]
    end

    Web --> API
    Android --> API
    API --> Engine --> Queue
    Engine -- "HTTP / 内部令牌" --> FastAPI
    FastAPI --> Vision --> Guard
    Queue --> MySQL
    Queue --> Valkey
    Engine --> Storage
```

### 技术栈总览

| 模块 | 端口 / 目录 | 核心技术选型 |
| :--- | :--- | :--- |
| **AI 视觉微服务** | `:8001` · `ai-service/` | Python 3.13、`uv`、FastAPI、Pydantic v2、ONNX Runtime (CPU)、Megvii YOLOX ONNX、RapidOCR 3、OpenCV-headless |
| **后端控制面** | `:8080` · `backend/` | Java 25 LTS（虚拟线程）、Spring Boot 4、MyBatis-Plus 3.5、Flyway、Spring Security 7、JJWT、MySQL 8.4、Valkey 9、FFmpeg/FFprobe、可选 RustFS (AWS SDK v2) |
| **Web 三端工作台** | `:5173` · `frontend/` | Node.js 24 LTS、pnpm 10、Vue 3.5、Vite 7、TypeScript 5.8 (strict)、Element Plus、Tailwind CSS v4、Pinia 3、ECharts 6、`marked` + `DOMPurify` |
| **Android 采集端** | `android/` | Kotlin 2.2、Jetpack Compose (Material 3)、CameraX 1.6、Room、WorkManager、Retrofit + OkHttp、Coil 3、Media3 ExoPlayer |
| **契约与质量保障** | `contracts/` · `tests/` · `scripts/` | OpenAPI 3 冻结契约、20 并发抢单压测与降级探针、静态合规红线门禁脚本 |

### 核心能力拆解

* **市民端 & Android 采集端**：支持多图/短视频拖拽上传与本地 CameraX 采集、真实 EXIF 拍摄时间与 GPS 预检、无状态车牌预识别与强制二次确认弹窗、高德地图 JS API 2.0 / 离线画布双模式选点、全国 GB/T 2260 三级行政区划级联选择及重复上报温和提醒。
* **人工复核工作台**：三级优先级队列、防超领抢单、ZIP 批量导入、三栏同屏对比工作台（单/双图切换、视频关键帧跳帧、双层独立归一化 `[0, 1]` SVG 标注层、点击瑕疵联动高亮、消毒后 Markdown 预审摘要、`Alt+1/2/3` 快捷键焦点守卫与二次确认签发）。
* **系统管理后台**：ECharts 6 效能与瑕疵分布统计看板、动态合规规则阈值与四维评分权重实时校验、规范条文知识库维护、角色权限管理及队列只读巡检。
* **原始媒体安全**：原图与原视频只读落盘并计算 `SHA-256`，受保护访问支持真实 HTTP `206 Partial Content` 分段流与 HMAC-SHA256 短期票据；所有检测与瑕疵框以独立 JSON 坐标存储，绝不覆盖原始媒体。

---

## 仓库目录结构

```text
traffic-vision-preaudit/
├── ai-service/                     # Python 3.13 + FastAPI + ONNX Runtime 视觉预审服务 (:8001)
├── backend/                        # Java 25 + Spring Boot 4 + MyBatis-Plus 后端控制面 (:8080)
├── frontend/                       # Vue 3.5 + TypeScript + ECharts 6 三端工作台 (:5173)
├── android/                        # Kotlin + Jetpack Compose + CameraX 移动端采集应用
├── contracts/                      # OpenAPI 接口契约（openapi-backend.yaml / openapi-ai-service.yaml）
├── experiments/stage6-method-f/    # 轻量车牌四角点矫正模型训练、防泄漏审计与 ONNX 串联评估代码
├── scripts/
│   ├── check_redline.py            # 跨平台合规红线静态扫描脚本（零第三方依赖）
│   ├── warmup-ai-models.py         # YOLOX ONNX + RapidOCR 3 模型预热与校验脚本
│   ├── start-local.ps1             # Windows 本地三端服务一键启停脚本
│   ├── configure-amap.ps1          # 高德地图本地环境变量配置辅助脚本
│   └── demo/                       # 合成数据集生成、演示灌数与一键全栈 E2E 编排脚本
├── tests/perf/                     # 20 并发抢单压测与 AI 离线降级/合规探针
├── docker-compose.yml              # MySQL 8.4 + Valkey 9 (+ 可选 RustFS Profile)
├── .env.example                    # 环境变量示例模板
└── LICENSE                         # Apache License 2.0
```

---

## 快速启动

### 环境依赖

* **容器设施**：Docker & Docker Compose（MySQL 8.4、Valkey 9）
* **后端**：JDK 25 LTS（含内置 Maven Wrapper）
* **AI 服务**：Python 3.13 + `uv`
* **前端**：Node.js 24 LTS + `pnpm 10`
* **可选**：FFmpeg/FFprobe（短视频关键帧解析）、Android Studio / JDK 17+（构建 `android/`）

### 1. 初始化环境变量与基础容器

```bash
cp .env.example .env
docker compose up -d mysql valkey
```

> **提示**：手动启动 `uvicorn` 与 `spring-boot:run` 时不会自动加载 `.env`，请先将其导入当前终端环境：
> * **Linux / macOS (bash)**：`set -a; source .env; set +a`
> * **Windows (PowerShell)**：
>   ```powershell
>   Get-Content .env | ForEach-Object { if ($_ -match '^\s*([A-Za-z_][A-Za-z0-9_]*)=(.*)$') { [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2].Trim('"', "'"), 'Process') } }
>   ```

### 2. 安装依赖与预热 ONNX 模型

```bash
# 安装 AI 服务与前端依赖
uv sync --project ai-service
pnpm --dir frontend install

# 预热 YOLOX ONNX 与 RapidOCR 3 模型到本地缓存目录（可选，需要外网）
uv run --project ai-service python scripts/warmup-ai-models.py
```

> **纯离线 Mock 模式**：无外网、无 GPU 或无高德地图 Key 时，在 `.env` 中设置 `DETECTOR_ENGINE=mock`、`OCR_ENGINE=mock`、`GEOCODER_MODE=mock`、`STORAGE_TYPE=local` 即可跳过模型下载，完整跑通全链路功能。

### 3. 启动三端服务

```bash
# 终端 1：AI 视觉服务 (:8001)
uv run --project ai-service uvicorn app.main:app --app-dir ai-service --host 127.0.0.1 --port 8001

# 终端 2：Spring Boot 后端 (:8080)（Windows 使用 .\backend\mvnw.cmd）
./backend/mvnw -f backend/pom.xml spring-boot:run

# 终端 3：Vue 前端工作台 (:5173)
pnpm --dir frontend dev --host 127.0.0.1 --port 5173
```

Windows 环境也可在配置好 `.env` 后直接使用 `pwsh scripts/start-local.ps1` 管理本地三端启停。

本地开发演示账号（仅在开发 / Mock 模式下提供快捷登录，生产构建自动剔除）：
* 市民账号：`citizen01` / `Citizen@2026`（`ROLE_CITIZEN`）
* 复核账号：`officer01` / `Officer@2026`（`ROLE_OFFICER`，工号 `JC10001`）
* 管理账号：`admin01` / `Admin@2026`（`ROLE_ADMIN`，队列只读巡检）

### 4. 运行自动化测试与合规红线门禁

```bash
# 后端单元与集成测试（需 Docker 运行 Testcontainers）
./backend/mvnw -f backend/pom.xml -B test

# AI 服务静态检查与单元测试
uv run --project ai-service ruff check ai-service
uv run --project ai-service pytest ai-service -v

# 前端类型检查、Vitest 单测与生产构建
pnpm --dir frontend type-check
pnpm --dir frontend test:run
pnpm --dir frontend build

# 全仓合规红线静态扫描（须 0 违规命中）
python scripts/check_redline.py --scope all

# 一键全栈 E2E 与并发压测栈（Linux/macOS 或 Windows PowerShell）
bash scripts/demo/run-e2e-stack.sh
# pwsh scripts/demo/run-e2e-stack.ps1
```

---

## 数据安全、合规与开源协议

1. **零敏感资产入库**：本仓库**不包含**任何 CCPD 原始数据集图像、预训练模型权重文件（`*.onnx` / `*.pt` / `*.pth`）、真实高德地图密钥（`AMAP_API_KEY` / `VITE_AMAP_JS_KEY` / `AMAP_ANDROID_API_KEY`）或生产凭证。如需高德地图实时逆地理与选点，请在本地 `.env` 或 `android/local.properties` 中自行填入申请的密钥；否则默认以离线 `mock` 模式运行。
2. **协议友好型视觉栈**：运行时推理完全基于 `onnxruntime` + Megvii YOLOX ONNX + RapidOCR 3，不引入 `torch` 或 AGPL-3.0 协议组件。
3. **开源许可**：本项目遵循 **[Apache License 2.0](LICENSE)** 协议开源（`Copyright 2026 Jing Xinxiang (daohuaxiang150)`），与 Spring Boot、YOLOX、RapidOCR、RustFS 等核心上游组件保持协议一致，并满足 MySQL Connector/J 的 FOSS 许可例外条款。
