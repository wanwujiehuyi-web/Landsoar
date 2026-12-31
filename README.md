<div align="center">

# Landsoar · 凌翱

### 端侧语音优先 · 100% 纯人手零弹窗 Android AI 控屏助手
**Voice-First, 100% Pure Human-Hand, Zero-Popup Android AI Agent**

[![Android](https://img.shields.io/badge/Android-11%20~%2016%20(API%2030--36)-3DDC84?style=flat-square&logo=android&logoColor=white)](https://developer.android.com/)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0%20%2B%20Jetpack%20Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Offline ASR](https://img.shields.io/badge/Offline%20ASR-SenseVoice--Small%20int8%20%2B%20Silero%20VAD-0EA5E9?style=flat-square)](https://github.com/FunAudioLLM/SenseVoice)
[![LLM Brains](https://img.shields.io/badge/LLM%20Brains-10%20Hot--Swappable%20Providers-A78BFA?style=flat-square)](#-10-大热切换模型大脑--10-hot-swappable-llm-brains)
[![License: MIT](https://img.shields.io/badge/License-MIT-34D399?style=flat-square)](LICENSE)
[![Release](https://img.shields.io/badge/Release-v1.0.0%20APK-60A5FA?style=flat-square&logo=github)](https://github.com/wanwujiehuyi-web/Landsoar/releases/latest)

**下载单个 APK → 粘贴任意 1 个大模型 Key → 随时说「你好 Landsoar」唤醒并全自动控屏**  
无需 Root · 无需 ADB / 电脑连线 · 无需 Google 语音服务 · 无需额外云端语音 Key · 零国产 ROM 跨应用拦截弹窗

[快速安装体验](#-快速开始--quick-start) · [核心技术突破](#-核心技术突破) · [系统架构](#-系统架构--architecture) · [真机实测数据](#-真机实测基准--live-device-benchmarks) · [English Overview](#-english-overview)

</div>

---

## 📱 真机实拍预览 · Real-Device Showcase

> 以下全部截图均采集自真机 **HONOR BSN-AN00（Android 16 / MagicOS 10）** 实测运行环境，零模拟器、零后期合成。

<div align="center">
<table>
  <tr>
    <td align="center" width="25%">
      <img src="docs/screenshots/01_home_fluid_orb.png" width="210" alt="Fluid Voice Orb Home" /><br/>
      <sub><b>旗舰液态玻璃语音球</b><br/>GPU AGSL 着色器 + 「你好 Landsoar」常驻唤醒</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/02_human_hand_active_aura.png" width="210" alt="Human-Hand Launch & Screen-Edge Glow" /><br/>
      <sub><b>纯人手桌面寻标 + 屏幕流光边框</b><br/>物理翻页点击图标，零跨应用安全弹窗</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/03_taobao_live_results.png" width="210" alt="DeepSeek Live Taobao Shopping" /><br/>
      <sub><b>DeepSeek 自主淘宝选购红笔</b><br/>纯节点推理自主关弹窗、搜索、语音播报结果</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/04_brain_hub.png" width="210" alt="10 Hot-Swappable LLM Brains" /><br/>
      <sub><b>10 大模型大脑零重启热切换</b><br/>自动识别 Key 前缀 + 错填检测</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="25%">
      <img src="docs/screenshots/05_ecosystem_apps.png" width="210" alt="86-App Ecosystem Registry" /><br/>
      <sub><b>86 款中英互联网生态知识库</b><br/>支持“小破站/绿泡泡”黑话别名 + 金融风险盾牌</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/06_mini_orb_over_app.png" width="210" alt="50dp Frosted Floating Mini-Orb" /><br/>
      <sub><b>50dp 磨砂玻璃悬浮微球</b><br/>跨任意应用边缘贴合待命，零遮挡干扰</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/07_home_desktop_mini_orb.png" width="210" alt="Global Desktop Standby" /><br/>
      <sub><b>全局桌面语音待命</b><br/>Android 14–16 前台麦克风保活，随时唤醒</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/08_safety_gate_guard.png" width="210" alt="Safety Gate High-Risk Confirmation" /><br/>
      <sub><b>1ms 高风险安全确认门控</b><br/>自动拦截支付/转账/删帖/卸载，防误操作</sub>
    </td>
  </tr>
</table>
</div>

---

## ✨ 核心技术突破

### 1. 100% 纯人手控屏（`HumanHandLauncher`）— 彻底告别国产 ROM 跨应用弹窗
传统 Android Agent 通过 `startActivity()` / `taobao://` DeepLink 后台拉起应用，在华为、荣耀、小米、OPPO、vivo 等国产系统上几乎必然触发 **「XX 想要打开淘宝，是否允许？」** 的安全拦截弹窗，导致自动化链路中断。

Landsoar 彻底删除了语音控屏链路中的所有后台 `startActivity()` 与第三方 DeepLink 跳转，采用 **100% 纯人手仿真策略**：
- **物理回桌面寻标**：按下 Home 键 → 自动扫描桌面分页、**桌面文件夹**（识别 `购物`/`社交`/`工具` 等文件夹并逐一展开查找）→ 支持桌面下拉全局搜索与上滑抽屉兜底；
- **拟人触控轨迹**：`GestureExecutor` 注入 `±2px` 落点微抖动、自然 `55–85ms` 按压时长与二次贝塞尔拇指滑动弧线，冷启动验证窗口长达 `2.4s`；
- **失败无缝交接大脑**：若极少数应用隐藏在非常规文件夹中（`HUMAN_HAND_ICON_NOT_FOUND`），自动携带当前桌面节点树移交给 LLM 大脑直接视觉/语义寻标点击，全程 **0 次后台拉起、0 次系统弹窗**。

### 2. 全离线端侧中英语音识别 + 「你好 Landsoar」常驻语音唤醒
国产安卓机大多缺失 Google 语音识别服务，而 DeepSeek / Claude 等纯文本或不支持音频的 LLM 也无法直接处理语音。Landsoar 将完整端侧语音栈直接内置进单一 APK：
- **阿里通义实验室 `SenseVoice-Small int8`**（via `sherpa-onnx`）：内置多语言自动检测（中文 / 英文 / 粤语 / 中英混说）+ 逆文本正则化（ITN）与标点，手机端 CPU 单句解码仅 **~70–120ms**；
- **`Silero Neural VAD v5`（2.21 MB 轻量神经端点检测）**：精准过滤敲桌子、风扇、环境底噪，杜绝误触发；
- **`<1ms` 领域双语后处理器（`SpeechPostProcessor`）**：自动剥离情感/语种标签、消除口吃重复（保留「拼多多」「看看」等合法叠词），精准纠偏生态 App 与大模型同音词（如 `地普西克 → DeepSeek`、`一支红笔记 → 一支红笔`）；
- **两段式超低功耗常驻唤醒（`WakeWordEngine`）**：支持纯唤醒（`「你好 Landsoar」` / `「Hey Landsoar」`）及**一句话连说直达**（`「你好 Landsoar 打开淘宝帮我选支红笔」`），复用已加载模型零额外内存开销。

### 3. 毫秒级 L1 极速引擎 + 10 大热切换 LLM 大脑
- **双轨混合路由**：返回、滑动、翻页、开桌面应用、点当前屏元素等高频原子指令直接命中 **L1 本地极速引擎（`<15ms`）**，零网络开销；跨应用、多步骤复杂目标（如「打开淘宝帮我选购一支红笔」）自动升级至云端 / 本地 LLM 自主规划执行（最多 18 步闭环）；
- **10 大模型大脑零重启热切换**：支持语音说「切换到 DeepSeek / 通义千问 / 智谱 / 本地引擎」或界面一键切换，**粘贴 Key 自动识别厂商前缀**（`AIza` / `sk-ant-` / `sk-or-` / `sk-proj-` / 智谱格式）并即时拦截错填提醒。

### 4. 点开即用单 APK + 7 大安卓厂商深度适配 + 86 款生态应用
- **开箱即用**：无需配置 Termux、Shizuku、PC ADB 或云端 STT，安装 APK、授予无障碍与悬浮窗权限、填 1 个 API Key 即可开口控屏；
- **7 大 ROM 动态包名适配**：自动识别并绑定 **HONOR MagicOS、Xiaomi HyperOS/MIUI、Huawei HarmonyOS/EMUI、OPPO/OnePlus ColorOS、vivo/iQOO OriginOS、Samsung One UI、Pixel/AOSP** 的原生系统应用包名（浏览器、相机、相册、时钟、设置等）；
- **86 款中英互联网生态知识库**：覆盖微信、淘宝、B站、小红书、高德、美团、抖音、支付宝、飞书、YouTube、X 等高频 App，内置 UI 导航提示、开屏广告自动跳过词表与金融敏感盾牌。

### 5. 旗舰级语音优先 UI 与苹果智能风格流光悬浮层
- **Adreno 安全 GPU AGSL 液态玻璃语音球（`VoiceOrbCanvas`）**：Android 13+ 使用纯 $C^\infty$ 解析三角域扭曲流体着色器（彻底消除高通 Adreno GPU 上的晶格接缝），实时随麦克风 RMS 与思考态律动；Android 11–12 自动降级至多层柔光 Canvas；
- **`50dp` 磨砂悬浮微球 ↔ 纤薄执行胶囊（`FloatingCapsuleView`）**：待机时仅占屏幕边缘 `50dp` 圆球（带翡翠绿语音唤醒指示点），执行/聆听时平滑展开为纤薄半透明状态胶囊，带一键停止按钮；
- **屏幕边缘流光氛围灯（`AnnotationCanvasView`）**：执行与聆听期间全屏边缘亮起 Apple Intelligence 风格三层旋转极光（100% `FLAG_NOT_TOUCHABLE` 点击穿透，待机 0fps 零耗电），叠加点击涟漪与滑动彗星轨迹；
- **高风险安全门控（`SafetyGate`）**：在真正执行「支付 / 转账 / 提交订单 / 删除 / 卸载 / 退出登录」前弹出悬浮确认卡片（同时智能放行「付款码 / 扫一扫」等无害动作）。

---

## 🧠 10 大热切换模型大脑 · 10 Hot-Swappable LLM Brains

| 大脑 / Provider | 默认模型 (`modelId`) | 视觉 / 节点模式 | 特点 |
| :--- | :--- | :---: | :--- |
| **本地毫秒级引擎 (`LOCAL_FAST`)** | `l1-instant-local` | 纯本地无障碍节点 | 零 Key、完全离线、`<15ms` 响应 |
| **深度求索 DeepSeek (`DEEPSEEK`)** | `deepseek-chat` | 纯节点高精度推理 | 中文任务极强、性价比高、零截图上传 |
| **Google Gemini (`GEMINI`)** | `gemini-2.5-flash` | 视觉 + 节点多模态 | 自动识别 `AIza...` Key |
| **OpenAI GPT (`OPENAI`)** | `gpt-4o-mini` | 视觉 + 节点多模态 | 自动识别 `sk-proj-...` Key |
| **Anthropic Claude (`ANTHROPIC`)** | `claude-sonnet-4-20250514` | 视觉 + 节点多模态 | 原生 Messages API，自动识别 `sk-ant-...` |
| **通义千问 Qwen (`QWEN`)** | `qwen-vl-max` | 视觉 + 节点多模态 | 阿里云 DashScope 兼容协议 |
| **智谱 GLM / AutoGLM (`ZHIPU_GLM`)** | `glm-4v-flash` | 视觉 + 节点多模态 | 自动识别 `32hex.secret` Key |
| **豆包 / UI-TARS (`DOUBAO_UITARS`)** | `doubao-1-5-ui-tars-250428` | 视觉 + 节点多模态 | 火山方舟 Ark GUI 专精模型 |
| **OpenRouter (`OPENROUTER`)** | `google/gemini-2.5-flash` | 多模型路由 | 自动识别 `sk-or-...` Key |
| **自定义 / 局域网 Ollama (`CUSTOM_OPENAI`)** | `qwen2.5:7b` | 自定义 OpenAI 兼容 | 支持局域网私有部署 Ollama / vLLM |

---

## 🏗 系统架构 · Architecture

```mermaid
flowchart TD
    Mic["麦克风 16kHz PCM"] --> Vad["Silero Neural VAD v5 (2.21MB 端点检测)"]
    Vad --> Asr["SenseVoice-Small int8 (离线解码 ~70-120ms)"]
    Asr --> Post["SpeechPostProcessor (<1ms 去口吃/同音纠偏)"]
    Post --> Wake{"WakeWordMatcher\n你好 Landsoar?"}
    Wake -- "纯唤醒" --> Active["进入主动聆听 + 边缘绿光"]
    Wake -- "一句话连说 / 主动指令" --> Gate["SafetyGate 安全风险门控"]

    Gate -- "支付/转账/删除等高风险" --> Confirm["悬浮安全确认卡片 (用户授权)"]
    Confirm -- "确认继续" --> Router
    Gate -- "安全放行" --> Router{"双轨意图路由\nAgentOrchestrator"}

    Router -- "原子指令 (<15ms)" --> L1["L1 FastPathEngine\n中英双语语法 + 86款应用别名索引"]
    Router -- "多步复杂任务" --> Brain["10 大热切换 LLM 大脑\nDeepSeek / Gemini / Claude / Qwen / Ollama"]

    L1 --> Hand["HumanHandLauncher & GestureExecutor\n100% 纯人手桌面/文件夹/搜索点击 (0 startActivity)"]
    L1 -- "图标未在首页找到" --> Brain
    Brain --> Hand

    Hand --> Device["Android AccessibilityService\n节点树提取 + 拟人触控 + 原生输入"]
    Device -- "新界面状态与节点树" --> Brain
    Device --> Overlay["悬浮视觉反馈层\n50dp 磨砂微球 + 边缘流光 + 点击涟漪 + TTS 播报"]
```

---

## 📊 真机实测基准 · Live Device Benchmarks

实测设备：**HONOR BSN-AN00（Snapdragon 平台，Android 16 / MagicOS 10）**

| 测试指标 / Benchmark | 实测结果 | 说明 |
| :--- | :---: | :--- |
| **JVM 自动化单元测试** | **33 / 33 PASS (100%)** | 覆盖 Brain 解析、L1 语法、多厂商包名、安全门控、语音后处理、唤醒词匹配 |
| **端侧离线 ASR 引擎** | **SenseVoice-Small int8 + Silero VAD** | 手机本地 CPU 解码 **~70–120ms**，免 Google 服务、免云端 STT Key |
| **语音同音词后处理耗时** | **< 1 ms** | 86 款应用 & 大模型领域纠偏 + 叠词保护 + SenseVoice 标签清洗 |
| **L1 本地极速指令延迟** | **1 ~ 15 ms** | 返回、滑动、安全门控拦截、切换大脑等本地直出 |
| **纯人手打开淘宝（`打开淘宝`）** | **2.8 s · 0 弹窗** | `HumanHandLauncher` 物理回桌面翻页点击淘宝图标，荣耀安全弹窗命中 **0 次** |
| **复杂多步电商任务（DeepSeek）** | **24.3 s · 10 步 · 0 弹窗** | 「打开淘宝帮我选购一支红笔」全自动打开淘宝、关闭促销弹窗、搜索「红笔」、呈现得力/晨光结果并语音播报 |
| **生态知识库 & 厂商适配** | **86 款内置 · 7 大 OEM** | HONOR / Xiaomi / Huawei / OPPO / vivo / Samsung / Pixel 自动动态绑定 |

---

## 🚀 快速开始 · Quick Start

### 方式 A：直接安装开箱即用 APK（推荐 · 零配置）

1. 前往 **[GitHub Releases v1.0.0](https://github.com/wanwujiehuyi-web/Landsoar/releases/latest)** 下载 **`Landsoar-v1.0.0-android.apk`**（已内置 `SenseVoice-Small int8` + `Silero VAD` 离线语音模型）。
2. 在 Android 11–16 手机上安装并打开 **Landsoar**。
3. 授予 **无障碍服务（Landsoar 语音控屏服务）**、**悬浮窗权限** 与 **麦克风权限**。
   > 💡 荣耀 / 小米 / 华为等 Android 13+ 机型如遇无障碍开关置灰，进入系统「应用信息 → 右上角 ⋮ → 允许受限设置」即可一键开启。
4. 点击顶部大脑胶囊，粘贴任意 1 个 API Key（如 DeepSeek / Gemini / OpenAI / Claude / 智谱 / 通义千问；也可零 Key 直接使用本地 L1 引擎）。
5. 随时说出 **「你好 Landsoar，打开淘宝帮我选支红笔」** 或轻点屏幕边缘 `50dp` 悬浮球开始体验！

### 方式 B：从源码构建 · Build from Source

> 仓库体积精简，不包含 `228 MB` 的 `.onnx` 模型权重与 `.aar` 二进制文件。首次构建前运行一键下载脚本即可自动拉取官方模型。

**环境要求**：JDK 17、Android SDK（Compile SDK 36 / Min SDK 30）。

**Windows (PowerShell)：**
```powershell
git clone https://github.com/wanwujiehuyi-web/Landsoar.git
cd Landsoar

# 1. 一键下载 sherpa-onnx AAR + SenseVoice-Small int8 + Silero VAD
#    (国内网络可追加 -UseChinaMirror 加速)
.\scripts\download_models.ps1

# 2. 运行全部单元测试并编译 Debug APK
.\gradlew.bat testDebugUnitTest assembleDebug
```

**macOS / Linux：**
```bash
git clone https://github.com/wanwujiehuyi-web/Landsoar.git
cd Landsoar

# 1. 下载离线模型与 native AAR（国内网络可加 --china-mirror）
chmod +x scripts/download_models.sh
./scripts/download_models.sh

# 2. 运行单元测试并打包 APK
./gradlew testDebugUnitTest assembleDebug
```

构建完成后，APK 位于：`app/build/outputs/apk/debug/app-debug.apk`。

---

## 📁 项目结构 · Project Structure

```text
Landsoar/
├── app/src/main/java/com/skydive/mobile/
│   ├── accessibility/   # HumanHandLauncher（纯人手寻标/文件夹/搜索）、GestureExecutor、NodeTreeExtractor
│   ├── agent/           # AgentOrchestrator（L1/LLM 双轨编排）、TaskMemory
│   ├── brain/           # 10 大 LLM 大脑注册表、Key 前缀识别、PromptBuilder、JSON 解析
│   ├── core/            # Models、SkydiveRuntime 全局状态流
│   ├── ecosystem/       # 86 款中英生态知识库、7 大国产/国际 OEM 动态包名适配
│   ├── fastpath/        # L1 毫秒级中英语法引擎、应用别名索引、UI 元素匹配
│   ├── overlay/         # 50dp 悬浮微球/胶囊、Apple-Intelligence 风格边缘流光与点击涟漪
│   ├── safety/          # 1ms 高风险操作安全确认门控
│   ├── ui/              # Jetpack Compose 旗舰 OLED 深色界面、Adreno 安全 AGSL 液态语音球
│   └── voice/           # SenseVoice-Small int8、Silero VAD、WakeWordEngine、SpeechPostProcessor
├── app/src/test/        # 33 项 JVM 单元测试（Brain / FastPath / Safety / PostProcessor / WakeWord）
├── scripts/             # download_models.ps1 & download_models.sh 一键离线模型拉取脚本
└── docs/screenshots/    # 真机实测截图画廊
```

---

## 🌍 English Overview

**Landsoar** is an open-source, voice-first Android AI Agent (Android 11–16) engineered for real-world daily phone control — especially on Chinese & global Android OEM devices where traditional background-intent automation triggers constant security popups and Google ASR is unavailable.

- **100% Pure Human-Hand Control (`HumanHandLauncher`)**: Physically presses Home, scans home screens, desktop folders, and global search, and taps icons with natural micro-jittered touch curves — **zero `startActivity()` calls, zero OEM cross-app permission popups**.
- **On-Device Offline Bilingual ASR + Always-On Wake Word**: Bundles **Alibaba FunAudioLLM `SenseVoice-Small int8`** (~70–120ms CPU decoding) + **`Silero Neural VAD`** + a `<1ms` domain post-processor inside a single APK. Works completely offline with no Google Speech services and no cloud STT key; wakes globally via **"你好 Landsoar"** / **"Hey Landsoar"** with one-shot command chaining.
- **Hybrid `<15ms` L1 Engine + 10 Hot-Swappable LLM Brains**: Instant local execution for atomic actions plus zero-restart switching across **DeepSeek, Gemini, OpenAI, Claude, Qwen, Zhipu GLM/AutoGLM, Doubao/UI-TARS, OpenRouter, Custom/Ollama, and Local L1**.
- **Cross-OEM & 86-App Ecosystem Adaptation**: Auto-binds system packages across **HONOR MagicOS, Xiaomi HyperOS/MIUI, Huawei HarmonyOS, OPPO/OnePlus ColorOS, vivo/iQOO OriginOS, Samsung One UI, and Pixel/AOSP**, paired with `SafetyGate` protection for financial/destructive actions.
- **Flagship Voice-First Compose UI & Overlay**: Adreno-safe GPU AGSL fluid liquid-glass voice orb, `50dp` edge-docked frosted mini-orb with wake standby indicator, and click-through luminous screen-edge glow aura.

Download the ready-to-run APK from **[GitHub Releases](https://github.com/wanwujiehuyi-web/Landsoar/releases/latest)**, or clone and run `./scripts/download_models.sh && ./gradlew assembleDebug`.

---

## 🙏 开源致谢 · Open-Source Acknowledgments

Landsoar 的诞生离不开以下优秀开源项目的技术启发与底层支撑：

- **[k2-fsa/sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)** — 跨平台端侧离线语音推理框架（Android AAR 与 ONNX Runtime 封装）
- **[FunAudioLLM/SenseVoice](https://github.com/FunAudioLLM/SenseVoice)** — 阿里通义实验室高精度多语种低延迟语音识别模型（`SenseVoice-Small int8`）
- **[snakers4/silero-vad](https://github.com/snakers4/silero-vad)** — 轻量级端侧神经语音活动检测（Silero VAD）
- **[PycKamil/skyfall](https://github.com/PycKamil/skyfall)** — 纯人手移动端 Agent 交互与控屏理念参考
- **[rikkahub/rikkahub](https://github.com/rikkahub/rikkahub)** — 极简 OLED 深色视觉层级与悬浮顶部胶囊/输入栏设计参考
- **[PallavAg/mobile-dive](https://github.com/PallavAg/mobile-dive)** — 语音球优先的克制单色视觉哲学参考
- **[LarryWg/freedive](https://github.com/LarryWg/freedive)** — 高对比度透明控屏操作墨迹标注参考
- **[jacobamobin/AppleIntelligenceGlowEffect](https://github.com/jacobamobin/AppleIntelligenceGlowEffect)** — 多层同心旋转极光屏幕边缘流光参考
- **[c5inco/motion-showreel](https://github.com/c5inco/motion-showreel)** — Android AGSL `RuntimeShader` 流体球视觉参考
- **[JunkFood02/Seal](https://github.com/JunkFood02/Seal)** & **[android/androidify](https://github.com/android/androidify)** — Material 3 Expressive 深色表面层级与胶囊控件参考

---

## 📄 开源协议 · License

本项目采用 **[MIT License](LICENSE)** 开源协议，欢迎自由学习、二次开发、提交 PR 与 Star 支持！
