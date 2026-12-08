# 小星 · Hermes Android

原生 Kotlin / Jetpack Compose 应用骨架，使用 COUI 2.1.0 组件与浅色、深色、跟随系统主题。

## 构建

需要 JDK 17、Android SDK 37.0 和可访问的 Maven 仓库。

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:connectedDebugAndroidTest
```

APK：`app/build/outputs/apk/debug/app-debug.apk`。

## 已有页面与交互

- 聊天：引导入口、文字记录；未连接 AI 时仅保存在本机，不生成模拟回复。
- Today：新增安排、编辑、完成状态、早报接入状态。
- 记忆：新增、编辑、删除、详情、纯文本和 Markdown 导入（最多 1 MB / 10 万字符）。
- 灵感：新增、编辑、删除、详情。
- 搜索：跨聊天记录、安排、记忆、灵感搜索标题与正文。
- 设置：个人称呼、外观、通知系统设置、后台优化系统设置、订阅、模型、用量、连接应用、设备、技能、聊天工具、分享、关于与支持。

数据默认从空白状态开始，不把原型中的个人资料、订阅权益或新闻当作真实数据。笔记通过 `NotebookRepository` 隔离存储实现，当前保存于应用私有目录，不自动上传；卸载会删除本机数据。关闭系统备份，避免未经明确选择上传私人记录。

## 远程边界

当前没有 Hermes 服务端协议或认证配置，因此 AI 回复、语音识别、定时执行、账号订阅、消息推送、应用与设备授权、模型发现及公开分享均未启用。各入口明确显示未接入状态，不伪造成功。`Hermes 服务` 页面列出接入前提。持久化设置不代表已获得系统权限或已运行后台服务。

## 结构

- `MainActivity.kt`：COUI 主题、主导航、主页面、设置子页和编辑详情流程。
- `AppViewModel.kt`：界面状态与串行持久化操作。
- `data/Notebook.kt`：数据模型、存储接口、本地实现与检索。
- `src/androidTest`：设备上的内容新增、详情和删除回归检查。

COUI：<https://github.com/suqi8/coui>，Apache-2.0。
