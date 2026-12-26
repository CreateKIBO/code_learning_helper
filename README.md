<div align="center">
  <img src="src/main/resources/META-INF/pluginIcon.svg" width="72" height="72" alt="CodeMentor Logo" />
  <h1>CodeMentor</h1>
  <p><strong>无需配 AI、开箱即用的浮动跟课播放器，以及多语言代码导师</strong></p>
  <p>
    <img src="https://img.shields.io/badge/version-2.1.0-2ea44f" alt="Version 2.1.0" />
    <img src="https://img.shields.io/badge/IDEA%20%2F%20PyCharm%20%2F%20GoLand%20%2F%20CLion-2023.1%E2%80%932026.3-087cfa" alt="IntelliJ IDEA, PyCharm, GoLand, CLion 2023.1–2026.3" />
    <img src="https://img.shields.io/badge/Java-17%2B-orange" alt="Java 17+" />
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-blue" alt="Apache-2.0 License" /></a>
  </p>
  <p>
    <a href="README.en.md">English</a> ·
    <a href="#无需配-ai开箱即用的浮动跟课播放器">浮动跟课播放器</a> ·
    <a href="#多-ide-能力边界对照表">多 IDE 对照</a> ·
    <a href="#界面预览">界面预览</a> ·
    <a href="#核心功能">核心功能</a> ·
    <a href="#安装与配置">安装与配置</a> ·
    <a href="#隐私与安全">隐私与安全</a> ·
    <a href="#开发者指南">开发者指南</a> ·
    <a href="CHANGELOG.md">更新日志</a>
  </p>
</div>

---

## 简介

CodeMentor 2.1.0 把 **无需配置 AI 的浮动跟课播放器** 和 **多语言代码导师** 放在同一套本机学习工具里。打开 **CodeMentor** 后，可在「跟课助手」中导入课程、记笔记，并切换到「代码导师」。

- **跟课助手**：支持导入 B 站课程与本地视频文件夹，在独立浮动窗口中边看课边记时间点笔记。观看进度、笔记、字幕与问答在同一台机器的多个项目间共享。
- **代码导师**：在 IntelliJ IDEA、PyCharm、GoLand、CLion 中提供。围绕当前 Java、Python、Go、C 或 C++ 函数或选区做逐段讲解、代码评审、下一步思路与追问；改完代码可原地校验，不替你改写整个工程。Java 项目画像、绑定练习和检查练习仍只在 IntelliJ IDEA 中提供。

> 只看课、记笔记、导入本地视频或讲义时，**无需配置 AI 模型**。

从 `2.0.0` 升级到 `2.1.0` 可直接覆盖安装。从旧版 `1.x` 本地 ZIP（插件 ID `com.codementor`）升级到 `2.x`（`io.github.createkibo.codementor`）时，请先卸载旧插件再安装新包。本机课程、笔记、记忆、设置与 API Key 会自动保留。详见 [安装与数据清理指南](docs/INSTALL.md)。

---

## 无需配 AI、开箱即用的浮动跟课播放器

导入 B 站课程或本地视频文件夹后，点「继续学习」即可打开独立窗口。切换编辑器页签、隐藏侧栏或关闭发起播放的项目都不会中断播放。播放器支持纯净模式、置顶、可手动调节的失焦透明度，以及右侧时间点笔记栏。本地视频通过本机回环地址播放，不联网。

---

## 多 IDE 能力边界对照表

| 能力 | IntelliJ IDEA | PyCharm | GoLand | CLion |
|------|:-------------:|:-------:|:------:|:-----:|
| 浮动跟课播放器、课程进度与笔记 | 支持 | 支持 | 支持 | 支持 |
| 讲义导入、本集学习重点、可选 AI 讲义记忆 | 支持 | 支持 | 支持 | 支持 |
| 跟课提问附带当前语言选区或函数 | Java；也可附带 Python / Go / C / C++ | Python | Go | C / C++ |
| 跟课提问附带配置文件片段 | 支持 | 支持 | 支持 | 支持 |
| 代码导师 | Java；也可按文本分析 Python / Go / C / C++ | Python | Go | C / C++ |
| Java 项目画像、保存触发评审 | 支持 | 不提供 | 不提供 | 不提供 |
| 绑定练习、检查练习 | 支持 | 不提供 | 不提供 | 不提供 |
| 双层学习者记忆与 JSON / Markdown 导出 | 支持 | 支持 | 支持 | 支持 |

兼容范围为上述 IDE 的 2023.1–2026.3。

---

## 界面预览

### 独立浮动课程播放器（纯净模式 + 内置笔记栏）

<p align="center">
  <img src="docs/screenshots/floating-player.jpg" alt="CodeMentor 独立浮动课程播放器：纯净模式播放、置顶控制与右侧时间点笔记栏" width="100%" />
</p>

### IntelliJ IDEA 工具窗口

<table>
  <tr>
    <th width="50%">代码导师</th>
    <th width="50%">跟课助手</th>
  </tr>
  <tr>
    <td align="center" valign="top">
      <img src="docs/screenshots/code-mentor.png" alt="IDEA 中的代码导师侧栏，展示项目画像状态与三步学习入口" width="380" />
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/course-assistant.png" alt="IDEA 中的跟课助手侧栏，展示课程进度条、操作栏与问答/笔记/字幕/练习报告标签页" width="380" />
    </td>
  </tr>
</table>

---

## 核心功能

### 1. 代码导师（编辑器内学习）

将光标置于当前函数内，或选中一段代码，即可通过快捷键或右键菜单发起学习。IntelliJ IDEA 分析 Java，也可按文本分析 Python、Go、C 与 C++；PyCharm、GoLand、CLion 分别分析 Python、Go 与 C/C++。项目画像、保存触发评审、绑定练习和检查练习仍只在 IntelliJ IDEA 中提供。

| 功能 | 入口 / 快捷键 | 说明 |
|------|---------------|------|
| **评审代码** | `Alt+M` / 右键菜单 | 给出整体评价和最多 3 条可落地建议，附代码原文、思考提示与下一步动作 |
| **解释代码** | `Alt+Shift+M` / 右键菜单 | 按执行顺序逐段讲解逻辑与设计原因，支持一键定位到对应代码行 |
| **下一步怎么写** | 右键菜单 / 侧栏 | 可输入当前目标，只给当下这一步要写什么和验收标准，不直接贴完整答案 |
| **带着问题问导师** | 右键菜单 / 侧栏 | 针对选中代码或当前函数或方法直接提具体问题 |
| **修改验证与追问** | 建议卡片底部 | 改完完整函数或方法后可原地验证是否解决，也可继续追问换种讲法或要小例子 |
| **项目画像（可选）** | 首次使用时询问 / 侧栏管理 | 经授权后在本机扫描项目 Java 类与方法签名（不含方法体），让讲解贴合项目分层与写法 |
| **薄弱点复习与练习** | 侧栏「生成小练习」/「更多…」 | 汇总常错知识点，支持导出 Markdown 复习清单或生成分步提示小练习 |

- 可在项目根目录添加 `.codementor/rules.md` 声明个人编码约定（会随请求脱敏发送，请勿写入密钥）。
- 「保存 Java 文件时自动评审」默认关闭，可在设置页按需开启。

### 2. 跟课助手与浮动课程播放器

- **B 站 & 本地视频双来源**：支持粘贴 B 站单视频、多 P、合集链接，或直接导入本地视频文件/文件夹（递归识别章节、自然排序，并自动匹配同目录 `.srt` / `.vtt` 字幕），也支持手动导入目录。
- **聊天气泡与提问记忆**：按课节回看问答，在「记忆 → 提问记忆」查看跨课节重复提问的次数和来源。
- **讲义资料** 支持本地文件、文件夹、粘贴文字以及公开 HTTPS 链接。可导入静态网页、飞书公开单篇文档、Markdown、TXT、DOCX、PPTX 和文字版 PDF。按课节或全课绑定，双击查看原文章节和代码。
- **本集学习重点** 在「记忆 → 讲义资料」或课节「更多 ▾」中按需生成当前课节的 3~5 条学习重点。每次先预览将发送的讲义片段，引文必须能在原文中核对后才保存。
- **讲义记忆** 导入时可勾选 AI 整理，也可稍后选中讲义点「AI 整理…」。发送前核对脱敏的节选，生成后对照引文确认保存。跟课提问按需检索相关讲义与复习要点，AI 归纳与原文分开展示，不写入「我的卡点」，也不覆盖本集学习重点。
- **双层学习者记忆**：代码导师和跟课助手共用卡点摘要，代码位置只留在对应项目的本机缓存中。通过「记忆 → 我的卡点」或代码导师「更多… → 学习记忆… → 查看我的卡点…」回顾、标记掌握或删除。
- **跨项目共享进度**：课程目录、播放进度、已看标记、笔记、字幕与问答存放在本机共享课程库，切换项目无缝续学；练习方法绑定与练习检查报告按当前项目独立保存。
- **独立浮动播放器**：点击「继续学习」唤起独立顶层窗口，切标签页、隐藏侧栏或关闭项目均不中断播放。支持：
  - B 站纯净模式（隐藏页头、推荐与评论区）与 B 站原页登录；
  - 置顶策略（跟随 IDEA 前台 / 始终置顶 / 从不置顶）与常用视频尺寸预设；
  - **可手动调节的失焦透明度**（提供预设档位与 25%–95% 实时预览滑块）；
  - 右侧内置笔记与字幕栏，支持自动保存、`Ctrl+S` 立即保存、`+ 时间点`、`+ 选区代码`、`Ctrl+单击` 时间点回跳以及「记笔记时自动暂停」。
- **练习绑定与依据回看**：将光标放进练习方法并点击「绑定当前方法」，即可结合本集笔记/字幕生成检查报告，并一键跳回对应视频时间点。

#### 播放器默认快捷键（可在 `Keymap → Plug-ins → CodeMentor` 中自定义）

| 操作 | 默认快捷键 |
|------|------------|
| 播放 / 暂停 | `Ctrl+Alt+Shift+K` |
| 后退 5 秒 | `Ctrl+Alt+Shift+,` |
| 前进 5 秒 | `Ctrl+Alt+Shift+.` |
| 展开 / 收起笔记栏 | `Ctrl+Alt+Shift+M` |
| 显示 / 隐藏播放器 | `Ctrl+Alt+Shift+O` |

---

## 安装与配置

### 环境要求

| 项目 | 要求 |
|------|------|
| **适用的 IDE 版本** | IntelliJ IDEA、PyCharm、GoLand、CLion 2023.1–2026.3，包含各版本线的补丁版本（build `231`–`263.*`）。 |
| **推荐的 IntelliJ IDEA 版本** | **2024.1.1**。这是 CodeMentor 日常构建和测试所用的版本，Windows 上已验证浮动播放器。 |
| **浮动播放器** | Windows x64 默认使用内置 WebView2；macOS / Linux 或 WebView2 不可用时自动回退至 IDEA 内置 JCEF 或系统浏览器 |
| **AI 模型（可选）** | 任意 OpenAI 兼容的 Chat Completions 接口与 API Key（仅 AI 辅导与问答需要） |

各版本线的 Plugin Verifier 二进制兼容性检查由 GitHub Actions 矩阵跟踪，并抽样覆盖 PyCharm、GoLand 与 CLion。可在 IDEA 的 **Help → About** 查看自己的构建号。[JetBrains 构建号对照表](https://plugins.jetbrains.com/docs/intellij/build-number-ranges.html)

### 安装插件

1. 从 [Releases](https://github.com/CreateKIBO/code_learning_helper/releases) 下载最新离线包 `CodeMentor-2.1.0.zip`（或按下方[开发者指南](#开发者指南)自行构建）。
2. 在 IDE 中打开 `Settings / Preferences → Plugins`，点击右上角 `⚙` 选择 **Install Plugin from Disk...**。
3. 选中下载的 ZIP 文件，按提示重启 IDE。从 `2.0.0` 升级可直接覆盖安装。若本机已安装插件 ID 为 `com.codementor` 的 1.x 版本，请先卸载并重启，再安装 2.1.0。

### 配置模型（可选）

打开 `Settings / Preferences → Tools → CodeMentor`：

1. 在 **模型预设** 中选择常用服务（内置智谱 GLM、DeepSeek、通义千问、OpenAI、Gemini），或选择「自定义」手动填写接口地址与模型名（支持根地址、`/v1` 地址或完整 `/chat/completions` 地址）。
2. 填入 **API Key**（仅存入 IntelliJ PasswordSafe，不会写入项目文件或明文配置；留空表示沿用已有密钥）。
3. 选择适合当前阶段的 **教学级别**（初学 / 进阶 / JavaWeb）。
4. 若对接本机模型（如 Ollama / LM Studio），勾选 **允许本机 HTTP 接口**。
5. 点击 **测试连接**，确认接口与结构化输出正常即可开始使用。

### 快速上手

1. **辅导代码**：在支持的源文件中将光标放进当前函数或方法，或选中代码，按 `Alt+Shift+M` 解释代码，或按 `Alt+M` 评审代码。IntelliJ IDEA 分析 Java，也可按文本分析 Python、Go、C 与 C++；PyCharm、GoLand、CLion 分别分析 Python、Go 与 C/C++。
2. **跟着课程学习**：切到侧栏「跟课助手」，点「添加」导入 B 站链接或本地视频文件夹，再点「继续学习」打开浮动播放器。

---

## 隐私与安全

CodeMentor 不包含账号系统、遥测埋点或代码中转服务器，所有 AI 请求均由本机直接发往你配置的模型接口。

- **先预览再授权**：每个项目首次向某个接口地址发送请求时，会弹出脱敏后的发送预览，确认后才发送；更换接口地址自动重新确认。
- **自动过滤与脱敏**：默认排除 `.env`、`secrets.*`、`credentials.*`、常见私钥/证书、构建目录及项目外文件，发送前尽力遮盖常见密钥、Token 与连接串凭据（也支持在设置页追加自定义 glob 规则）。
- **本机数据存储（关闭 IDE 漫游）**：

| 数据项 | 本地位置 |
|--------|----------|
| 应用设置 | `<IDEA config>/options/codeMentor.xml`（不含 API Key） |
| API Key | IntelliJ PasswordSafe（服务名 `CodeMentor`） |
| 共享课程库 | `<IDEA config>/codementor/courses/` |
| 提问记忆、讲义原文切片与讲义记忆 | 各课程目录下的 `question-memory.json`、`handouts-index.json` 和 `handouts/` |
| 跨课程卡点摘要 | `<IDEA config>/codementor/learner-memory.json` |
| 各项目代码位置 | `<IDEA system>/codementor/project-memory/` |
| 项目画像 | `<IDEA system>/codementor/project-profiles/`（仅类与方法签名，不含方法体） |
| 学习统计日志 | `<IDEA system>/codementor/learning-events.jsonl`（带体积上限轮转，不含源码） |

「附带学习记忆」和「附带相关讲义」默认开启，发送前可在预览中核对摘要和片段。关闭附带不会删除本机数据。可在侧栏 `更多… → 隐私与数据…` 或 `项目画像…` 中随时撤销授权、清空学习记录或删除画像。完整边界与彻底清理步骤见 [隐私说明](PRIVACY.md) 与 [安装与数据清理指南](docs/INSTALL.md)。学习记忆、课程笔记和薄弱点也可在本机导出为 JSON / Markdown，字段约定见 [结构化导出格式](docs/EXPORT_FORMAT.md)。

---

## 开发者指南

从源码构建需要 **JDK 17**（安装发布 ZIP 包无需额外配置 JDK）。

### 构建、测试与校验

Windows PowerShell：

```powershell
.\gradlew.bat clean test verifyPluginStructure buildPlugin
```

Linux / macOS：

```bash
chmod +x ./gradlew
./gradlew clean test verifyPluginStructure buildPlugin
```

GitHub Actions 用 Plugin Verifier 分别检查各 IDEA 功能版本线，并抽样检查 PyCharm、GoLand 与 CLion。也可以指定单个目标复查。

```powershell
.\gradlew.bat verifyPlugin '-PverificationIde=IC:2023.1'
.\gradlew.bat verifyPlugin '-PverificationIde=IU:2026.3'
.\gradlew.bat verifyPlugin '-PverificationIde=PC:2024.1'
.\gradlew.bat verifyPlugin '-PverificationIde=PY:2026.3'
.\gradlew.bat verifyPlugin '-PverificationIde=GO:2024.1'
.\gradlew.bat verifyPlugin '-PverificationIde=CL:2024.1'
```

已有目标 IDE 时，可用 `-PverificationIdePath=<IDEA 安装目录>` 验证本机安装。

构建完成后，离线安装包生成在 `build/distributions/CodeMentor-2.1.0.zip`。启动独立沙箱 IDEA 调试：

```powershell
.\gradlew.bat runIde
```

### 代码结构

```text
src/main/java/com/codementor/
├── action/      编辑器右键、快捷键与保存触发监听
├── context/     Java PSI 与 Python / Go / C / C++ 文本上下文提取、IDE 诊断收集
├── course/      共享课程库、B 站与本地视频课程解析、字幕解析与练习状态
├── history/     本机学习事件日志、统计聚合与 Markdown 导出
├── javaweb/     JavaWeb 分层识别与项目规则读取
├── learning/    知识点归并
├── model/       OpenAI 兼容请求客户端、脱敏、提示词与结构化结果校验
├── player/      独立浮动课程播放器（WebView2 / JCEF / 外部浏览器）与本地流媒体服务
├── practice/    薄弱知识点小练习生成
├── privacy/     文件排除规则、出站守卫与发送预览
├── project/     项目画像扫描、缓存与格式化
├── review/      评审 / 解释 / 验证 / 追问会话状态、缓存与过期检测
├── settings/    插件设置页、项目授权与 PasswordSafe 封装
└── ui/          代码导师侧栏、跟课助手侧栏、建议卡片与对话框
```

---

## 相关文档与反馈

- [安装与数据清理指南](docs/INSTALL.md)
- [JetBrains Marketplace 上架检查清单](docs/MARKETPLACE_CHECKLIST.md)
- [隐私与数据说明](PRIVACY.md)
- [English README](README.en.md)
- [架构说明](docs/ARCHITECTURE.md)
- [结构化导出格式](docs/EXPORT_FORMAT.md)
- [更新日志](CHANGELOG.md)
- [问题反馈 / 功能建议](https://github.com/CreateKIBO/code_learning_helper/issues)

## 开源协议

本项目基于 [Apache License 2.0](LICENSE) 开源。
