# Landsoar

Landsoar 是一款开源 Android 语音操控助手。说「你好 Landsoar」或点击语音球，即可用中英文指令操作手机。离线语音识别和常用指令在手机上处理，可按需配置 DeepSeek 等模型处理复杂任务。悬浮球显示聆听和执行状态，执行日志用于回看操作，敏感操作会要求确认。

## 构建和安装

需要 JDK 17、Android SDK 36 和 Android 11 或更高版本的测试设备。

```powershell
.\scripts\download_models.ps1
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
```

Linux / macOS：

```bash
bash scripts/download_models.sh
bash gradlew :app:assembleDebug :app:testDebugUnitTest
```

构建产物在 `app/build/outputs/apk/debug/app-debug.apk`。安装后，在应用内开启麦克风和唤醒。跨应用操作需要手动启用「Landsoar 语音控屏服务」。跨应用悬浮球需要悬浮窗权限。云端模型是可选项，请在应用内填写自己的凭据。使用云端模型时，任务指令和执行所需的界面信息会发送给所选服务商。

## 技术与许可

- Kotlin 和 Jetpack Compose 提供应用界面，Android Accessibility API 支持跨应用操作。
- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 在设备端运行 [SenseVoice](https://github.com/FunAudioLLM/SenseVoice) 语音识别和 [Silero VAD v5](https://github.com/snakers4/silero-vad) 语音活动检测。
- Landsoar 源码按 [MIT License](LICENSE) 发布。模型及依赖按各自上游的许可提供，由下载脚本获取。

## English

Landsoar is an open-source Android voice assistant for on-device speech recognition, wake-word activation, and cross-app control. Common commands run locally. Optional cloud model providers can handle more complex tasks. Build with JDK 17 and Android SDK 36 using the commands above. Enable microphone access for voice, accessibility for cross-app actions, and overlay access for the floating control.
