# CodeMentor 2.1.0 JetBrains Marketplace 上架检查清单

本清单用于把 CodeMentor 2.1.0 提交到 [JetBrains Marketplace](https://plugins.jetbrains.com/)。仓库和安装包中不得放入 `PUBLISH_TOKEN`、证书、私钥或 API Key。

插件 ID：`io.github.createkibo.codementor`  
版本：`2.1.0`  
兼容：IntelliJ IDEA / PyCharm / GoLand / CLion，build `231`–`263.*`  
安装包：`build/distributions/CodeMentor-2.1.0.zip`  
核对日期：`2026-12-26`

## 1. 打包验证

在仓库根目录、JDK 17 下执行：

```bash
chmod +x ./gradlew
./gradlew clean test verifyPluginProjectConfiguration verifyPluginStructure buildPlugin
./gradlew verifyPlugin -PverificationIde=GO:2024.1
```

确认：

- [ ] 上述命令全部成功。
- [ ] 产物路径是 `build/distributions/CodeMentor-2.1.0.zip`。
- [ ] ZIP 内 `META-INF/plugin.xml` 的 `<id>` 为 `io.github.createkibo.codementor`，`<version>` 为 `2.1.0`。
- [ ] `<vendor email="1362281442@qq.com" url="https://github.com/CreateKIBO/code_learning_helper">Kibo</vendor>`。
- [ ] `<description>` 以完整英文介绍开头，其后是精简中文简介。
- [ ] `<change-notes>` 含 `2.1.0 — 2026-12-26` 与还原后的 `2.0.0 — 2026-12-25`，并写明从 `2.0.0` 可覆盖升级、从 `com.codementor` 升级需先卸载再安装。
- [ ] ZIP 内存在 `META-INF/pluginIcon.svg`、`META-INF/LICENSE`、`META-INF/NOTICE`、`META-INF/PRIVACY.md`。
- [ ] 未改动 Java 包名 `com.codementor.*`、设置文件 `codeMentor.xml`、PasswordSafe 服务名 `CodeMentor`、本机目录 `codementor/`。

可用下面的命令抽查 ZIP（Linux）：

```bash
unzip -l build/distributions/CodeMentor-2.1.0.zip
unzip -p build/distributions/CodeMentor-2.1.0.zip code-mentor/lib/code-mentor-2.1.0.jar > /tmp/code-mentor-2.1.0.jar
unzip -l /tmp/code-mentor-2.1.0.jar | grep -E 'META-INF/(plugin.xml|pluginIcon.svg|LICENSE|NOTICE|PRIVACY.md)'
unzip -p /tmp/code-mentor-2.1.0.jar META-INF/plugin.xml | head -n 40
```

`plugin.xml`、图标和法律文件位于安装包内的 `code-mentor/lib/code-mentor-2.1.0.jar`。

## 2. 图标核对

Marketplace 使用 `src/main/resources/META-INF/pluginIcon.svg`。

- [ ] 文件名是 `pluginIcon.svg`，与 `plugin.xml` 同目录。
- [ ] `width="40"`、`height="40"`、`viewBox="0 0 40 40"`。
- [ ] 图形在 40×40 画布内，没有依赖外部字体或外部图片。
- [ ] 在浅色和深色 IDE 主题下都能辨认。

当前图标已按 40×40 提供。若以后改图标，先改 SVG，再重新 `buildPlugin`。

## 3. 上传表单字段

在 Marketplace 创建插件或上传新版本时核对：

| 字段 | 填写内容 |
|------|----------|
| Plugin name | CodeMentor |
| Plugin ID | `io.github.createkibo.codementor`（以 ZIP 内 `plugin.xml` 为准，上传后不可改） |
| Version | 2.1.0 |
| Vendor | Kibo |
| Vendor email | 1362281442@qq.com |
| Vendor URL | https://github.com/CreateKIBO/code_learning_helper |
| License | Apache License 2.0 |
| Source / homepage | https://github.com/CreateKIBO/code_learning_helper |
| Privacy policy | https://github.com/CreateKIBO/code_learning_helper/blob/main/PRIVACY.md |
| Tags | Education、Learning、Java、Python、Go、C++ 等与功能相符的标签，不要填写未提供的能力 |
| Compatible IDEs | IntelliJ IDEA、PyCharm、GoLand、CLion |
| Since / until | 231 / 263.* |

描述使用 `plugin.xml` 中的英文正文，不要改成只含中文或夸大未实现的功能。Java PSI 分析、保存触发评审、项目画像、绑定练习和检查练习仅在 IntelliJ IDEA 中提供；Python、Go、C 与 C++ 代码导师可在 PyCharm、GoLand、CLion 中使用，也可在 IntelliJ IDEA 打开的非 Java 文件中使用。表单和截图说明里要写清楚。

截图与链接：

- [ ] 浮动播放器：`docs/screenshots/floating-player.jpg`
- [ ] 代码导师：`docs/screenshots/code-mentor.png`
- [ ] 跟课助手：`docs/screenshots/course-assistant.png`
- [ ] 隐私说明链接可公开访问，且页首版本为 CodeMentor 2.1.0（2026-12-26）
- [ ] 安装说明链接：https://github.com/CreateKIBO/code_learning_helper/blob/main/docs/INSTALL.md
- [ ] 英文说明链接：https://github.com/CreateKIBO/code_learning_helper/blob/main/README.en.md

## 4. 首次手动提交

第一次上架由维护者在浏览器中完成，不要把令牌写进仓库。

1. 用 JetBrains 账号登录 Marketplace，确认供应商资料中的名称、邮箱和主页与 `plugin.xml` 一致。
2. 选择上传插件，提交 `CodeMentor-2.1.0.zip`。
3. 核对自动读出的插件 ID、版本、兼容范围、描述和 change notes。
4. 补齐标签、截图、许可证和隐私政策链接。
5. 提交审核。审核期间不要改插件 ID。
6. 若审核要求修改描述、图标或兼容范围，先改仓库并重新打包，再上传同一版本的替换包或按审核意见升版本。

从 `2.0.0` 升级可直接覆盖安装。从 1.x 本地 ZIP 升级的用户需要先卸载 `com.codementor` 再安装本插件。把这两句话留在 change notes、README 和 `docs/INSTALL.md` 中。

## 5. 后续用 `PUBLISH_TOKEN` 自动发版

首次上架并通过审核后，后续版本可以在本机或受保护的 CI 中发布。令牌只放在环境变量里。

1. 在 JetBrains 账号中生成 Marketplace 发布令牌。
2. 仅在当前 shell 或 CI secret 中设置 `PUBLISH_TOKEN`。不要写入 `gradle.properties`、脚本或提交记录。
3. 如需签名，再设置 `CERTIFICATE_CHAIN` 和 `PRIVATE_KEY`；私钥有密码时再设置 `PRIVATE_KEY_PASSWORD`。缺少这些变量时，普通构建和 `buildPlugin` 仍应成功，只是不签名。
4. 先重新执行第 1 节的打包验证。
5. 确认版本号已升高，且 change notes 已更新后，再执行：

```bash
./gradlew publishPlugin
```

6. 发布后到 Marketplace 核对版本、兼容 IDE 和描述。然后清除当前 shell 中的令牌和证书环境变量。

`publishPlugin` 读取 `intellijPlatform.publishing.token`，其值来自环境变量 `PUBLISH_TOKEN`。没有令牌时不要运行该任务。
