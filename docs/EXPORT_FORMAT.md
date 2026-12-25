# CodeMentor 结构化导出格式

本文定义本机「导出学习资料」的 JSON Schema v1 与 Markdown 约定。导出只写用户选择的本机文件，不联网，也不改写原有「导出复习清单」。

## 1. 入口与范围

- 跟课助手：`管理 → 导出学习资料…`，以及 `记忆 → 我的卡点 → 导出…`
- 代码导师：`更多… → 导出学习资料…`，以及 `更多… → 学习记忆… → 导出学习资料…`

可选格式：`JSON`、`Markdown`、`JSON + Markdown`。

可选范围：

| `scope` | 含义 |
| --- | --- |
| `CURRENT_COURSE` | 当前课程的目录、笔记、学习重点与讲义记忆，外加学习记忆和薄弱点 |
| `ALL_COURSES` | 共享课程库中的全部课程，外加学习记忆和薄弱点 |
| `MEMORY_ONLY` | 只导出学习记忆和薄弱点，`courses` 为空数组 |

「附带当前项目代码位置」默认关闭。开启后只读取当前项目的锚点文件，`filePath` 仅为项目相对路径。

## 2. JSON Schema v1

根对象字段：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `schemaVersion` | number | 固定为 `1` |
| `exportedAt` | string | ISO-8601 UTC，例如 `2026-12-25T06:16:00Z` |
| `scope` | string | `CURRENT_COURSE` / `ALL_COURSES` / `MEMORY_ONLY` |
| `includeProjectAnchors` | boolean | 本次是否附带当前项目代码位置 |
| `learnerMemory` | array | 共享层卡点 |
| `courses` | array | 课程；`MEMORY_ONLY` 时为空 |
| `weakPoints` | object | 学习历史薄弱点汇总 |

### 2.1 `learnerMemory[]`

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `memoryId` | string | 卡点 ID |
| `knowledgePoint` | string | 知识点 |
| `patternSummary` | string | 已脱敏的卡点摘要 |
| `status` | string | `ACTIVE` / `NEEDS_PRACTICE` / `MASTERED` |
| `sources` | string[] | `QUESTION` / `ASSESSMENT` / `REVIEW` |
| `occurrences` | number | 出现次数 |
| `distinctSessions` | number | 不同学习会话数 |
| `resolvedStreak` | number | 连续改对次数 |
| `priorAngles` | string[] | 已讲过的角度 |
| `recentQuestions` | string[] | 最近提问 |
| `lastTriggeredAt` | string | ISO-8601 UTC；未知时为空字符串 |
| `courseId` | string | 最近出现的课程；没有则为空字符串 |
| `anchors` | array | 仅在勾选代码位置时出现 |

`anchors[]`：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `filePath` | string | 项目相对路径 |
| `targetName` | string | 方法或目标名 |
| `issueSummary` | string | 问题摘要 |
| `snippet` | string | 已脱敏片段，最多 300 字符 |

不导出 `targetIdentity`、原始 `projectKey` 或其他项目的锚点文件。

### 2.2 `courses[]`

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `courseId` | string | 课程 ID |
| `title` | string | 课程标题 |
| `lessons` | array | 课节 |
| `handoutMemory` | array | 该课程已确认的 AI 讲义记忆 |

`lessons[]`：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `lessonId` | string | 课节 ID |
| `title` | string | 课节标题 |
| `watched` | boolean | 是否已看 |
| `seconds` | number | 播放进度秒数 |
| `notes` | string | 课节笔记，保留 `[mm:ss]` / `[hh:mm:ss]` |
| `handoutPoints` | array | 本集学习重点 |

`handoutPoints[]`：`text`、`source`、`sourceQuote`、`codeQuote`。

`handoutMemory[]`：`docTitle`、`section`、`concept`、`note`、`quote`。

课程对象不包含 `localPath`、`subtitlePath`、`sourceRoot`，讲义对象不包含原始 `sourcePath` 或 `sourceUrl`。

### 2.3 `weakPoints`

复用学习历史汇总：`reviewedSuggestions`、`explanationViews`、`completedVerifications`、`resolvedVerifications`、`helpfulFeedback`、`notHelpfulFeedback`、`falsePositiveFeedback`，以及 `items[]`（`knowledgePoint`、`occurrences`）。没有历史时各项为 0，`items` 为空数组。

## 3. 向后兼容

- 读取方应以 `schemaVersion` 判断格式。未知的更高版本应拒绝或按自己能识别的字段降级读取。
- v1 读取方应忽略无法识别的新增字段。
- 同一主版本内只追加可选字段，不改已有字段的含义或类型。
- 缺字段按空字符串、0、`false` 或空数组处理。

## 4. Markdown 约定

文件以 YAML frontmatter 开头：

```yaml
---
schemaVersion: 1
exportedAt: 2026-12-25T06:16:00Z
scope: ALL_COURSES
includeProjectAnchors: false
---
```

正文结构：

1. `# CodeMentor 学习导出`
2. `## 卡点复习清单`，再按 `### 需要练习`、`### 进行中`、`### 已掌握` 分组。`需要练习` 与 `进行中` 的条目为 `- [ ] 知识点`，`已掌握` 的条目为 `- [x] 知识点`，便于 Obsidian Tasks 识别
3. `## 薄弱点`
4. `## 课程`：每门课 `### 标题`，每集 `#### 课节（已看/未看） · N 秒`，随后是原文笔记（时间点原样保留）、`**本集学习重点**` 和课程级 `**讲义记忆**`

适合直接放入 Obsidian 库。时间点仍是普通文本，可用搜索或自建插件跳转。

## 5. 隐私边界

导出文件不得包含：

- API Key、模型地址、Cookie
- 本机绝对视频/字幕路径：`localPath`、`subtitlePath`、`sourceRoot`
- 讲义原始 `sourcePath` / `sourceUrl`
- 原始 `projectKey` 或其他项目的记忆文件
- 未勾选时的当前项目代码位置

笔记、摘要和片段会再走一遍本机脱敏，并受体积上限约束：单集笔记最多 20,000 字符，片段最多 300 字符，整份导出最多约 4,000,000 字符。写入使用 UTF-8 临时文件再替换目标文件。采集和写盘在后台线程完成。

脱敏是尽力保护。导出前仍应自行核对笔记里是否写进了不愿外传的内容。导出文件由你保存，插件不会上传。

## 6. 导入建议

### Obsidian

- 把 `.md` 放进库目录即可。frontmatter 可用来筛选 `scope` 和导出时间。
- 卡点清单可用 Tasks 或 Dataview 按标题分组查看。
- 课节笔记中的 `[mm:ss]` 保持原样，便于对照播放进度。

### Vellum 或自定义脚本

建议按这些字段映射：

| 导出字段 | 建议用途 |
| --- | --- |
| `learnerMemory[].knowledgePoint` + `status` | 复习卡片正面 / 掌握状态 |
| `learnerMemory[].patternSummary` + `recentQuestions` | 卡片背面 |
| `learnerMemory[].anchors[].filePath` | 仅本机跳转，不要同步到共享库 |
| `courses[].lessons[].notes` | 课节笔记页，保留时间点 |
| `courses[].lessons[].handoutPoints` | 本集提纲 |
| `courses[].handoutMemory` | 已确认讲义记忆 |
| `weakPoints.items` | 薄弱点统计 |

导入脚本应先检查 `schemaVersion == 1`，并丢弃任何看起来像绝对路径或密钥的字段。
