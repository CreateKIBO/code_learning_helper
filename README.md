# CodeMentor · IntelliJ IDEA Java 学习助手

CodeMentor 是一个给个人用的 IntelliJ IDEA 插件，主要做两件事：**在编辑器里帮你读懂和改进 Java / JavaWeb 代码**，以及**在 IDEA 里边看课边记笔记、边写练习**。

它不会替你直接改代码或生成整个工程，更偏向「先看懂、自己改、再校验」的节奏。

- 离线安装包：`build/distributions/code-mentor-1.6.1.zip`
- 相关文档：[安装与卸载](docs/INSTALL.md) · [隐私说明](PRIVACY.md) · [架构说明](docs/ARCHITECTURE.md) · [更新日志](CHANGELOG.md)

---

## 功能一览

### 1. 代码导师（编辑器内学习）

把光标放进任意 Java 方法，或者直接选中一段代码：

| 功能 | 入口 / 快捷键 | 说明 |
|------|---------------|------|
| 评审代码 | `Alt+M` / 右键菜单 | 给出整体评价和最多 3 条可落地的改进建议，每条带代码原文、思考提示和下一步动作 |
| 解释代码 | `Alt+Shift+M` / 右键菜单 | 按执行顺序逐段讲解这段代码在做什么、为什么这样写，支持一键定位到对应行 |
| 下一步怎么写 | 右键 / 侧栏 | 可填一个当前目标，只给当下这一步要写什么和完成标准，不直接甩完整代码 |
| 带着问题问导师 | 右键 / 侧栏 | 直接针对当前方法或选区提具体问题 |
| 修改验证 & 追问 | 建议卡片底部 | 改完完整方法后可原地验证是否解决，也能继续追问换种讲法或要个小例子 |
| 项目画像（可选） | 首次使用时询问 / 侧栏管理 | 授权后在本机扫描项目 Java 类的声明结构（不含方法体），让讲解更贴合你项目的分层和写法 |
| 复习与小练习 | 侧栏「生成小练习」/「更多…」 | 统计经常踩坑的知识点，可导出 Markdown 复习清单或生成分步提示的小练习 |

支持在项目根目录放一个 `.codementor/rules.md` 写下你自己的编码约定（会随请求发送，别往里写密钥）。保存 Java 文件自动触发评审默认关闭，有需要可在设置里开启。

### 2. 跟课助手与浮动课程播放器

在 IDEA 右侧打开 **CodeMentor** 工具窗口，切到 **「跟课助手」** 标签页即可使用：

- **B 站 & 本地视频课程**：支持粘贴 B 站单视频、多 P、合集链接，或直接导入本地视频文件/文件夹（递归识别章节与同名 `.srt` / `.vtt` 字幕），也支持手动导入目录。
- **跨项目共享进度与笔记**：课程目录、观看进度、笔记、字幕和问答保存在本机共享库，切到别的项目也能接着看；练习方法绑定和检查报告按当前项目独立保存。
- **独立浮动播放器**：点击「继续学习」弹出独立悬浮窗（Windows x64 使用 WebView2，其他系统使用 IDEA 内置 JCEF 或系统浏览器）。支持 B 站登录、纯净模式、窗口置顶、**可手动调节的失焦透明度（带实时预览滑块）**、尺寸预设和右侧笔记/字幕栏。切标签页或关闭项目都不会打断播放。
- **联动写笔记 & 查练习**：笔记里支持一键插入当前视频 `[mm:ss]` 时间点和 IDEA 编辑器里的选中代码，支持 `Ctrl+S` 立即保存和 `Ctrl+单击` 时间点回跳；把光标放在练习方法里绑定后，可结合课程笔记/字幕检查练习并跳回对应视频片段。

#### 播放器默认快捷键（均可在 IDEA Keymap 中修改）

| 操作 | 快捷键 |
|------|--------|
| 播放 / 暂停 | `Ctrl+Alt+Shift+K` |
| 后退 5 秒 | `Ctrl+Alt+Shift+,` |
| 前进 5 秒 | `Ctrl+Alt+Shift+.` |
| 展开 / 收起笔记栏 | `Ctrl+Alt+Shift+M` |
| 显示 / 隐藏播放器 | `Ctrl+Alt+Shift+O` |

---

## 环境要求与安装

- **当前兼容版本**：IntelliJ IDEA **2024.1.x**（build `241.*`，`gradle.properties` 中锁定为 `241`–`241.*`）。后续版本（2024.2+）需经 Plugin Verifier 验证后再放开范围。
- **源码构建环境**：JDK 17（安装离线 ZIP 包无需额外配置运行环境）。

### 本地构建与校验

```powershell
.\gradlew.bat clean test verifyPluginStructure buildPlugin
```

启动沙箱 IDEA 调试：

```powershell
.\gradlew.bat runIde
```

构建完成后，在 IDEA 中进入 **Settings → Plugins → ⚙ → Install Plugin from Disk…**，选择 `build/distributions/code-mentor-1.6.1.zip` 安装并重启即可。

---

## 初次配置

进入 **Settings → Tools → CodeMentor**：

1. 在「常用模型预设」选一个模型服务（内置智谱 GLM、DeepSeek、通义千问、OpenAI、Gemini 预设），或者手填兼容 OpenAI 格式的接口地址和模型名。
   - 支持直接填根地址（如 `https://api.deepseek.com`）、`/v1` 地址或完整的 `/chat/completions` 地址，会自动规范化。
2. 填入你的 API Key（保存在 IDEA 自带的 PasswordSafe 中，不会写进项目或明文配置文件；留空表示沿用已保存的 Key）。
3. 按自己当前水平选「初学 / 进阶 / JavaWeb」。
4. 如果接的是本机模型（Ollama / LM Studio 等），勾选允许本机 HTTP 接口。
5. 点「测试连接」，确认接口和返回格式正常即可开始使用。

---

## 隐私与本地数据

- **先看再发**：每个项目首次向某个模型地址发送请求时，会弹出脱敏后的发送预览，确认授权后才发送；更换接口地址会自动重新确认。
- **自动过滤与遮盖**：默认排除 `.env`、常见私钥/证书、`.git`、`build`、`target`、`out`、`node_modules` 和项目目录外的文件，发送前也会尽力遮盖常见密钥和令牌（仍建议在预览里再瞄一眼）。
- **本机存储位置**：
  - 共享课程库：`<IDEA config>/codementor/courses/`
  - 项目画像：`<IDEA system>/codementor/project-profiles/`（只存类与方法签名，不存方法体）
  - 学习统计日志：`<IDEA system>/codementor/learning-events.jsonl`（带体积上限和轮转，不含完整源码）
- 在侧栏「更多… → 隐私与数据…」或「项目画像…」里可以随时撤销授权、清空学习记录或删除画像。细节见 [PRIVACY.md](PRIVACY.md)。

---

## 代码结构

```text
src/main/java/com/codementor/
├── action/      编辑器右键、快捷键和保存触发监听
├── context/     Java PSI 上下文提取与诊断收集
├── course/      共享课程库、B 站 / 本地视频目录解析、字幕解析与练习状态
├── history/     本机学习事件日志、统计与 Markdown 导出
├── javaweb/     JavaWeb 分层识别与项目规则读取
├── learning/    知识点归并
├── model/       OpenAI 兼容请求客户端、脱敏、提示词与结果校验
├── player/      浮动课程播放器（Windows WebView2 / JCEF / 外部浏览器）与本地流媒体服务
├── practice/    薄弱知识点小练习
├── privacy/     文件排除策略、出站检查与发送预览
├── project/     项目画像扫描、缓存与格式化
├── review/      评审/解释/验证/追问会话状态、缓存与过期检测
├── settings/    插件设置页、项目授权与 PasswordSafe 封装
└── ui/          代码导师侧栏、跟课助手侧栏、建议卡片与对话框
```

完整说明见 [架构说明](docs/ARCHITECTURE.md)。
