# CodeMentor 安装与数据清理指南

适用于 **CodeMentor 2.1.0**，兼容 **IntelliJ IDEA / PyCharm / GoLand / CLion 2023.1–2026.3**（`231`–`263.*`）。

## 运行环境

- **IDE**：IntelliJ IDEA、PyCharm、GoLand、CLion 2023.1–2026.3。代码导师在上述 IDE 中都可用：IntelliJ IDEA 分析 Java，也可按文件文本分析 Python、Go、C 与 C++；PyCharm、GoLand、CLion 分别分析 Python、Go 与 C/C++。Java 项目画像、保存触发评审、绑定练习和检查练习只在 IntelliJ IDEA 中加载；跟课助手、浮动播放器和讲义在上述 IDE 中都可用。
- **源码构建**：需要 JDK 17。安装 ZIP 后使用当前 IDEA 自带的 JetBrains Runtime。
- **浮动播放器**：Windows x64 默认使用 Microsoft Edge WebView2 Runtime（Windows 10/11 通常已预装）。其他系统或 WebView2 不可用时，会回退到 IDEA 内置 JCEF 窗口，再不行则交给系统浏览器打开。
- **AI 模型**：需要自行准备 OpenAI 兼容接口的 API Key（默认预填智谱 `glm-5.2`，也可切换为 DeepSeek、通义千问、OpenAI、Gemini 或任意自定义地址）。

## 安装方式

### 从发布包安装（推荐）

1. 打开 `Settings / Preferences → Plugins`。
2. 点击右上角齿轮图标，选择 `Install Plugin from Disk...`。
3. 选中 `CodeMentor-2.1.0.zip` 并按提示重启 IDE。从 `2.0.0` 升级可直接覆盖安装。若已安装插件 ID 为 `com.codementor` 的 1.x 版本，请先按下方「升级与数据迁移」卸载旧插件。

### 从源码构建

Windows PowerShell：

```powershell
.\gradlew.bat clean test verifyPluginProjectConfiguration verifyPluginStructure buildPlugin
```

Linux / macOS：

```bash
chmod +x ./gradlew
./gradlew clean test verifyPluginProjectConfiguration verifyPluginStructure buildPlugin
```

构建完成后，安装包位于 `build/distributions/CodeMentor-2.1.0.zip`。本地调试可直接运行 `.\gradlew.bat runIde` 启动沙箱 IDEA，不影响日常环境。

## 首次配置

打开 `Settings / Preferences → Tools → CodeMentor`：

1. 在「模型预设」中选择常用服务（或选「自定义」手动填写接口地址和模型名）。预设只填地址与模型，不会改动已保存的 API Key。
2. 填入 API Key（仅存于 IntelliJ PasswordSafe，不会明文回填，也不会写入项目文件）。
3. 按需要调整教学级别（初学 / 进阶 / JavaWeb）、排除文件规则，以及是否开启「每次手动分析前都先预览发送内容」。保存时自动评审默认关闭。
4. 点击「测试连接」，结果会直接显示在设置页底部。测试只发一条最小验证请求，不读取项目代码。

> 接口地址默认要求 HTTPS；若对接本机模型或代理，可手动勾选「允许本机 HTTP 接口」（仅限 `localhost`、`127.0.0.0/8` 和 `::1`）。

## 导入讲义与管理记忆

1. 进入「跟课助手 → 记忆 → 讲义资料」。点「导入…」选择文件、文件夹、粘贴文字，或选「公开链接…」输入一个公开 HTTPS 网址。支持静态网页、飞书单篇公开文档、GitHub 文件页、Markdown、TXT、DOCX、PPTX 和文字版 PDF。在线内容限 5 MB。只读取单篇内容，无需注册飞书应用。知识库目录请改用具体页面。遇到登录、脚本或网络限制时，可在有权限的情况下导出文件或粘贴正文。
2. 核对页码、代码缩进和适用课节后确认。双击查看原文。文件和链接可手动刷新，正文变化会清除旧的讲义记忆。粘贴内容需重新导入。
3. 如需整理知识点，先在 CodeMentor 设置中配置模型，在导入预览勾选「保存后用 AI 整理为讲义记忆」，也可选中已导入的讲义点「AI 整理…」。每次先预览发送范围，长讲义只发送节选。核对生成内容和原文引文，再点「保存讲义记忆」。取消或失败不影响已导入的原文。点「讲义记忆…」可查看、重新整理或清除。本集学习重点仍用「生成本集学习重点」，与讲义记忆分开保存。
4. 「提问记忆」按课程整理重复问题。「我的卡点」汇总跟课和代码导师的卡点，代码位置只在对应项目显示，也可从「代码导师 → 更多… → 学习记忆… → 查看我的卡点…」进入。
5. 「附带相关讲义」控制原文与 AI 归纳的检索。「附带相关讲义」和「附带学习记忆」默认开启，可分别关闭。学习记忆开关在两个侧栏同步，关闭后仍会在本机记录。课程提问记忆独立于这两个开关。

## 浮动课程播放器说明

- **打开方式**：在「跟课助手」里点「继续学习」或「播放本集」即可唤起独立悬浮窗；在练习报告里点「回看课程依据」会临时跳到对应时间点，不覆盖当前续学进度。
- **跨项目独立**：切换工具窗口、在编辑器里写代码，甚至关闭触发播放的项目，都不会打断当前播放。
- **常用控制**：
  - 置顶策略：跟随 IDEA 前台（默认）/ 始终置顶 / 从不置顶；
  - 视频尺寸：480×270 / 640×360 / 960×540，也可自由拖动缩放；
  - 失焦透明度：窗口切走时自动淡化，可在「更多 → 失焦透明度」选择预设比例，或用滑块在 25%–95% 之间实时预览微调；
  - 纯净模式：自动隐藏 B 站页头、推荐和评论区，随时可一键切回完整页；
  - 内置笔记栏：自动保存（`Ctrl+S` 立即保存）、`Ctrl+Z / Y` 按集撤销重做、`+ 时间点` / `+ 选中代码` 插入、`Ctrl+点击` 时间点跳转，支持勾选「记笔记时暂停」。
- **默认快捷键**（可在 `Keymap → Plug-ins → CodeMentor` 中修改）：
  - 播放 / 暂停：`Ctrl+Alt+Shift+K`
  - 后退 / 前进 5 秒：`Ctrl+Alt+Shift+,` / `Ctrl+Alt+Shift+.`
  - 显隐笔记栏：`Ctrl+Alt+Shift+M`
  - 显隐播放器：`Ctrl+Alt+Shift+O`

## 升级与数据迁移

- **从 2.0.0 升级到 2.1.0**：插件 ID 仍是 `io.github.createkibo.codementor`，可直接用 `Install Plugin from Disk...` 覆盖安装 `CodeMentor-2.1.0.zip` 并重启。设置、API Key、课程库和学习记录会自动保留。
- **从 1.x 升级到 2.x**：1.x 本地 ZIP 的插件 ID 是 `com.codementor`，2.x 改为 `io.github.createkibo.codementor`。IDE 把它们视为两个插件，不能直接覆盖安装。请先在 `Settings / Preferences → Plugins → Installed` 卸载旧版 CodeMentor 并重启，再安装 `CodeMentor-2.1.0.zip`。卸载旧插件不会删除本机数据。课程、笔记、记忆、设置和 API Key 会自动保留，因为设置文件仍是 `options/codeMentor.xml`，PasswordSafe 服务名仍是 `CodeMentor`，数据目录仍是 `codementor/`。
- **2.1.0 之后的常规升级**：插件 ID 不变时，直接用 `Install Plugin from Disk...` 覆盖安装新版 ZIP 并重启，设置、API Key、课程库和学习记录会自动保留。
- **从 1.4 / 1.5 升级**：旧版本把课程进度保存在各项目的 `.idea/workspace.xml` 中；首次用 1.6+ 打开旧项目时，会自动合并到全局共享课程库（`codementor/courses/`）。若同一门课在多个旧项目里有冲突的笔记/字幕，会保留在「其他版本」里供切换；若有多个续学位置，会在顶部提示选择一次。

## 卸载与彻底清理数据

直接卸载插件只会移除插件本身，不会自动删除本地数据。如需彻底清理，建议先在插件内操作，再卸载：

1. 等侧栏正在进行的请求结束（或点取消）。
2. 在代码导师侧栏打开 `更多… → 隐私与数据…`，按需撤销本项目授权、清除本地学习记录；若开启过项目画像，在 `更多… → 项目画像…` 中选择「撤销并删除」。
3. 在 `Settings / Preferences → Tools → CodeMentor` 中关闭功能、撤销已打开项目的授权，并勾选「清除已保存的 API Key」后点 `Apply`。
4. 在 `Settings / Preferences → Plugins → Installed` 卸载 CodeMentor 并重启 IDEA。

「学习记忆… → 清除学习者记忆」删除跨课程卡点和所有项目的代码位置。「隐私与数据… → 清除全部本地学习记录」还会删除学习历史。两者都保留课程库、提问记忆和讲义。需要清理讲义时可单独移除，移除课程则同时删除该课程的提问记忆和讲义，原文件保留。

### 手工清理（插件无法打开时兜底）

先通过 `Help → Diagnostic Tools → Special Files and Folders` 找到当前 IDE 的 config 和 system 目录，完全退出 IDEA 后再清理。

- **应用设置**：config 目录下的 `options/codeMentor.xml`
- **共享课程库**：config 目录下的 `codementor/courses/`
  - 每门课的目录包含 `question-memory.json`、`handouts-index.json` 和 `handouts/`。仅删除提问索引后，插件可从保留的问答重建。
- **学习者记忆**：config 目录下的 `codementor/learner-memory.json`（包括同名 `.tmp` 和 `.unreadable-时间戳` 副本），以及 system 目录下的 `codementor/project-memory/`
- **播放器偏好**：config 目录下 `options/other.xml` 中以 `CodeMentor.player.` 开头的条目
- **学习历史**：system 目录下的 `codementor/learning-events.jsonl`（含 `.1` 与 `.rotation.tmp`）
- **项目画像**：system 目录下的 `codementor/project-profiles/`
- **WebView2 登录与缓存**：system 目录下的 `codementor-webview2/`
- **项目授权与练习记录**：各项目 `.idea/workspace.xml` 中的 `CodeMentorProjectConsent`、`CodeMentorCourseExercises`（旧版为 `CodeMentorCourses`）组件——请仅删除对应 XML 节点，不要删除整个 `workspace.xml`
- **API Key**：在系统或 IDE 的 PasswordSafe 中删除服务名为 `CodeMentor`、用户名为 `apiKey` 的凭据

详细的数据与网络边界说明见根目录 [PRIVACY.md](../PRIVACY.md)。
