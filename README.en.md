<div align="center">
  <img src="src/main/resources/META-INF/pluginIcon.svg" width="72" height="72" alt="CodeMentor Logo" />
  <h1>CodeMentor</h1>
  <p><strong>A zero-config floating course player, plus a multilingual code mentor</strong></p>
  <p>
    <img src="https://img.shields.io/badge/version-2.1.0-2ea44f" alt="Version 2.1.0" />
    <img src="https://img.shields.io/badge/IDEA%20%2F%20PyCharm%20%2F%20GoLand%20%2F%20CLion-2023.1%E2%80%932026.3-087cfa" alt="IntelliJ IDEA, PyCharm, GoLand, CLion 2023.1–2026.3" />
    <img src="https://img.shields.io/badge/Java-17%2B-orange" alt="Java 17+" />
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-blue" alt="Apache-2.0 License" /></a>
  </p>
  <p>
    <a href="README.md">中文</a> ·
    <a href="#zero-config-floating-course-player--course-assistant">Course player</a> ·
    <a href="#multi-ide-feature-matrix">Multi-IDE matrix</a> ·
    <a href="#code-mentor">Code mentor</a> ·
    <a href="#handouts--ai-study-notes">Handouts</a> ·
    <a href="#dual-layer-learner-memory--jsonmarkdown-export">Memory and export</a> ·
    <a href="#privacy--local-storage">Privacy</a> ·
    <a href="#installation--buildverify-commands">Install</a> ·
    <a href="CHANGELOG.md">Changelog</a>
  </p>
</div>

---

## Overview

CodeMentor 2.1.0 is a local learning plugin for IntelliJ IDEA, PyCharm, GoLand, and CLion. The floating course player and course assistant work without an AI model. The same tool window also provides a code mentor that explains, reviews, and verifies the current Java, Python, Go, C, or C++ function or selection. It does not rewrite the project for you.

Watching a course, taking notes, and importing local videos or handouts do not require a model endpoint or an API key.

Upgrading from 2.0.0 is an in-place install of 2.1.0. If you installed a 1.x ZIP whose plugin ID was `com.codementor`, uninstall that build before installing 2.1.0 (`io.github.createkibo.codementor`). Courses, notes, learner memory, settings, and the API key stay in the same local folders. See [docs/INSTALL.md](docs/INSTALL.md).

---

## Zero-config Floating Course Player & Course Assistant

Import a Bilibili course or a local video folder, then choose **Continue learning** to open a separate player window. Switching editor tabs, hiding the tool window, or closing the project that started playback does not stop the video.

- **Sources**: Bilibili single videos, multi-part videos, and collections, or local files and folders with natural sorting and matching `.srt` / `.vtt` subtitles.
- **Player**: clean Bilibili page, pin modes, video size presets, and focus-loss opacity from 25% to 95%. Windows x64 uses WebView2. Other systems fall back to the IDE JCEF window or the system browser.
- **Notes**: the player and the course assistant share timestamped notes with autosave, undo, and click-to-seek.
- **Progress**: course catalog, resume position, watched marks, notes, subtitles, and questions live in a machine-local library shared across projects. Playing a lesson through to the end marks it watched.
- **Questions**: optional AI Q&A can attach the current selection or function. Chat history and repeated questions stay with the course.

Default player shortcuts, all remappable under `Keymap → Plug-ins → CodeMentor`:

| Action | Shortcut |
|--------|----------|
| Play / pause | `Ctrl+Alt+Shift+K` |
| Seek back 5 seconds | `Ctrl+Alt+Shift+,` |
| Seek forward 5 seconds | `Ctrl+Alt+Shift+.` |
| Show / hide notes | `Ctrl+Alt+Shift+M` |
| Show / hide player | `Ctrl+Alt+Shift+O` |

<p align="center">
  <img src="docs/screenshots/floating-player.jpg" alt="Floating course player in clean mode with the timestamped notes pane" width="100%" />
</p>

<table>
  <tr>
    <th width="50%">Code mentor</th>
    <th width="50%">Course assistant</th>
  </tr>
  <tr>
    <td align="center" valign="top">
      <img src="docs/screenshots/code-mentor.png" alt="Code mentor sidebar in IntelliJ IDEA" width="380" />
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/course-assistant.png" alt="Course assistant sidebar in IntelliJ IDEA" width="380" />
    </td>
  </tr>
</table>

---

## Multi-IDE Feature Matrix

| Capability | IntelliJ IDEA | PyCharm | GoLand | CLion |
|------------|:-------------:|:-------:|:------:|:-----:|
| Floating player, course progress, and notes | Yes | Yes | Yes | Yes |
| Handouts, lesson study points, optional AI handout memory | Yes | Yes | Yes | Yes |
| Course question can attach the current selection or function | Java; also Python / Go / C / C++ | Python | Go | C / C++ |
| Course question can attach a config-file snippet | Yes | Yes | Yes | Yes |
| Code mentor | Java; also text analysis of Python / Go / C / C++ | Python | Go | C / C++ |
| Java project profile and review on save | Yes | No | No | No |
| Bound exercises and exercise checks | Yes | No | No | No |
| Dual-layer learner memory and JSON / Markdown export | Yes | Yes | Yes | Yes |

Supported builds are 2023.1–2026.3 (`231`–`263.*`).

---

## Code Mentor

Available in IntelliJ IDEA, PyCharm, GoLand, and CLion. Place the caret in a function, or select code, then use a shortcut or the editor context menu. IntelliJ IDEA analyzes Java and can also analyze Python, Go, C, and C++ as text. PyCharm, GoLand, and CLion analyze Python, Go, and C/C++ respectively. The Java project profile, review on save, bound exercises, and exercise checks stay in IntelliJ IDEA.

| Action | Entry | What it does |
|--------|-------|--------------|
| Review code | `Alt+M` | Overall assessment and up to three suggestions, each with a source excerpt, a prompt, and a next step |
| Explain code | `Alt+Shift+M` | Walks through the logic in execution order and can jump to the cited lines |
| Next step | Context menu / sidebar | One small task and its acceptance check, without pasting a full solution |
| Ask about this code | Context menu / sidebar | A specific question about the selection or current function or method |
| Verify and follow up | Suggestion card | Rechecks a full function or method after you edit it, or asks for another explanation |
| Project profile | Asked once / sidebar | After consent, scans local Java class and method signatures, not method bodies |
| Weak-point review | Sidebar | Summarizes recurring topics and can export a Markdown review list or generate a hinted exercise |

Optional project rules can live in `.codementor/rules.md`. Do not put secrets in that file. Review-on-save is off by default.

---

## Handouts & AI Study Notes

Handouts can be imported from Markdown, TXT, DOCX, PPTX, text-based PDF, pasted text, or one public HTTPS page or file, including a public Feishu document. Bind a handout to a lesson or to the whole course, then open the original sections and code.

**Lesson study points** generate 3–5 points for the current lesson. The plugin previews the handout excerpts first and saves a point only when its quote can be found in the source.

**AI handout memory** is optional. Import can request it, or you can run **AI organize…** later. The plugin previews the masked excerpts, then you confirm the generated notes against the source quotes. Course questions can retrieve related handout sections on this machine. AI notes stay separate from lesson study points and from learner memory.

---

## Dual-Layer Learner Memory & JSON/Markdown Export

The code mentor and the course assistant share code-free sticking-point summaries. Code locations stay in the current project's local cache. Open **Memory → My sticking points**, or **More… → Learning memory…**, to review, mark mastered, or delete an item.

**Export study data** writes learner memory, course notes, lesson study points, confirmed handout notes, and weak points as JSON (schema version 1) and/or Markdown. Export stays on this machine and does not change the older review-list export. Code locations are omitted unless you opt in, and then only as project-relative paths. Field details are in [docs/EXPORT_FORMAT.md](docs/EXPORT_FORMAT.md).

---

## Privacy & Local Storage

CodeMentor has no account system, telemetry, or relay server. AI requests go from this machine to the model endpoint you configure.

- The first request from a project to an endpoint shows a masked preview. A new project or a new endpoint asks again.
- Default exclusions cover `.env`, `secrets.*`, `credentials.*`, common key and certificate files, build output, and files outside the project. Common secrets are masked before sending.
- Settings roaming is off. The API key is stored in IntelliJ PasswordSafe under the service name `CodeMentor`.

| Data | Local location |
|------|----------------|
| Settings | `<IDE config>/options/codeMentor.xml` (no API key) |
| API key | IntelliJ PasswordSafe, service name `CodeMentor` |
| Shared course library | `<IDE config>/codementor/courses/` |
| Learner-memory summaries | `<IDE config>/codementor/learner-memory.json` |
| Project code locations | `<IDE system>/codementor/project-memory/` |
| Learning history | `<IDE system>/codementor/learning-events.jsonl` |

Full network and cleanup details are in [PRIVACY.md](PRIVACY.md) and [docs/INSTALL.md](docs/INSTALL.md).

---

## Installation & Build/Verify Commands

| Item | Requirement |
|------|-------------|
| IDEs | IntelliJ IDEA, PyCharm, GoLand, and CLion 2023.1–2026.3 |
| Recommended build IDE | IntelliJ IDEA 2024.1.1, the version used for day-to-day builds |
| Player | WebView2 on Windows x64; otherwise JCEF or the system browser |
| AI model | Optional. Any OpenAI-compatible Chat Completions endpoint |

Install a release ZIP:

1. Download `CodeMentor-2.1.0.zip` from [Releases](https://github.com/CreateKIBO/code_learning_helper/releases), or build it from source.
2. Open `Settings / Preferences → Plugins`, then **Install Plugin from Disk...**.
3. Select the ZIP and restart the IDE. Upgrading from 2.0.0 is an in-place install. Uninstall a 1.x build with plugin ID `com.codementor` first.

AI features are optional. Configure them under `Settings / Preferences → Tools → CodeMentor`: choose a provider preset or a custom endpoint, store the API key, then run **Test connection**.

Source builds need JDK 17.

Windows PowerShell:

```powershell
.\gradlew.bat clean test verifyPluginProjectConfiguration verifyPluginStructure buildPlugin
```

Linux / macOS:

```bash
chmod +x ./gradlew
./gradlew clean test verifyPluginProjectConfiguration verifyPluginStructure buildPlugin
```

The ZIP is written to `build/distributions/CodeMentor-2.1.0.zip`. To check one IDE:

```bash
./gradlew verifyPlugin -PverificationIde=GO:2024.1
```

Start a sandbox IDE with `./gradlew runIde`.

---

## Related docs

- [Chinese README](README.md)
- [Install and data cleanup](docs/INSTALL.md)
- [Marketplace checklist](docs/MARKETPLACE_CHECKLIST.md)
- [Privacy](PRIVACY.md)
- [Export format](docs/EXPORT_FORMAT.md)
- [Changelog](CHANGELOG.md)
- [Issues](https://github.com/CreateKIBO/code_learning_helper/issues)

## License

Apache License 2.0. See [LICENSE](LICENSE).
