import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask

// ============================================================
//  CodeMentor — IntelliJ 插件构建脚本
//  使用 IntelliJ Platform Gradle Plugin 2.x（2.18.1）
//  官方文档: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin.html
// ============================================================

plugins {
    id("java")
    id("org.jetbrains.intellij.platform") version "2.18.1"
}

group = "com.codementor"
version = providers.gradleProperty("pluginVersion").get()

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// ---- 官方仓库 ----
// IntelliJ Platform 2.x 的专用仓库必须通过 intellijPlatform { ... } 声明。
repositories {
    mavenCentral()

    intellijPlatform {
        defaultRepositories()
    }
}

// ---- 依赖 ----
dependencies {
    intellijPlatform {
        // Gradle 插件 2.18 的最低开发平台是 2023.3，保留现有 JBR 17 测试基准。
        // 2023.1/2023.2 以及后续版本由 Plugin Verifier 校验同一个 ZIP。
        intellijIdeaCommunity(property("platformVersion") as String)

        // 编译和测试时使用 Java 插件（PsiMethod / PsiClass 等 Java PSI）。运行时它在 plugin.xml 中是可选依赖：
        // 代码导师在各 IDE 中加载；Java PSI 扫描、保存触发评审和练习绑定只在有 Java 插件时使用。
        // 可用 -PverificationIde=PC:<版本>（2025.3 前的 PyCharm Community）、PY:<版本>（统一版 PyCharm）、
        // GO:<版本>、CL:<版本> 分别校验 PyCharm、GoLand、CLion。
        bundledPlugin("com.intellij.java")

        // IntelliJ Platform 测试框架
        testFramework(TestFrameworkType.Platform)
        // Java PSI / Code Insight 夹具（LightJavaCodeInsightFixtureTestCase）
        testFramework(TestFrameworkType.Plugin.Java)
    }

    // The Windows artifact supplies the SWT/AWT bridge and the WebView2 loader.
    implementation("org.eclipse.platform:org.eclipse.swt.win32.win32.x86_64:3.126.0") {
        isTransitive = false
    }

    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testImplementation("junit:junit:4.13.2")
    // IntelliJ 2024.1 的 JUnit5TestSessionListener 仍引用 junit.framework.TestCase。
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// ---- 插件 DSL 配置 ----
intellijPlatform {
    // 本插件没有自定义 searchable-options 关键词。关闭可选的无界面索引，
    // 避免 IDEA 2024.1 内置 Gradle 配置页在新宿主 JDK 上输出无关异常。
    buildSearchableOptions = false

    pluginConfiguration {
        name = providers.gradleProperty("pluginName")
        version = providers.gradleProperty("pluginVersion")
        changeNotes = """
            <h3>2.1.0 — 2026-12-26</h3>
            <ul>
                <li>The code mentor can now explain, review, suggest the next step, follow up, and verify in place for Python, Go, C, and C++. It works in PyCharm, GoLand, CLion, and for non-Java files opened in IntelliJ IDEA.</li>
                <li>Non-Java analysis extracts the current function or selection as plain text and keeps a stable target identity. Prompts are language-specific, suggestions can use the LANGUAGE_USAGE category, and source-level masking covers secrets, including C/C++ #define values.</li>
                <li>Java PSI analysis, save-triggered review, the project profile, bound exercises, and exercise checks still load only in IntelliJ IDEA.</li>
                <li>The plugin ID stays io.github.createkibo.codementor. You can install 2.1.0 over 2.0.0. If you installed a 1.x ZIP whose ID was com.codementor, uninstall that build, then install 2.1.0.</li>
            </ul>
            <h3>2.0.0 — 2026-12-25</h3>
            <ul>
                <li>The course assistant, floating player, and handouts now run in IntelliJ IDEA, PyCharm, GoLand, and CLion. Course questions can attach a Python, Go, C, or C++ selection or the function at the caret, plus XML, YAML, properties, Gradle, TOML, and JSON snippets.</li>
                <li>Generate lesson study points from the bound handouts. Playing a lesson through to the end marks it watched.</li>
                <li>Import a single public HTTPS page or file, including public Feishu documents. Optional AI handout notes are previewed first and saved only after the source quotes are checked.</li>
                <li>Export learner memory, course notes, study points, confirmed handout notes, and weak points as local JSON or Markdown.</li>
                <li>The plugin ID is now io.github.createkibo.codementor. If you installed a 1.x ZIP whose ID was com.codementor, uninstall that build, then install 2.0.0. Courses, notes, learner memory, settings, and the API Key stay in the same local folders.</li>
            </ul>
        """.trimIndent()

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = providers.gradleProperty("pluginUntilBuild")
        }
    }

    pluginVerification {
        // Older IDEs expose JCEF in the platform and have no optional JCEF plugin to resolve.
        failureLevel = listOf(
            VerifyPluginTask.FailureLevel.COMPATIBILITY_PROBLEMS,
            VerifyPluginTask.FailureLevel.INVALID_PLUGIN,
        )
        val target = providers.gradleProperty("verificationIde").orNull
        val product = target?.substringBefore(':')
        // IDEA ships com.intellij.java, so keep the strict Java PSI check there.
        // Other JetBrains IDEs do not, and the verifier still flags the optional Java classes.
        if (product != null && product !in setOf("IC", "IU")) {
            ignoredProblemsFile = file("gradle/plugin-verifier-optional-java.txt")
        }
        ides {
            val localIde = providers.gradleProperty("verificationIdePath").orNull
            when {
                localIde != null -> local(file(localIde))
                target != null -> {
                    val release = target.substringAfter(':', missingDelimiterValue = "")
                    create(product!!, release)
                }
                else -> current()
            }
        }
    }

    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN")
    }

    // Sign only when both values are present. Missing variables must not fail local or CI builds.
    val certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN").orNull
    val privateKey = providers.environmentVariable("PRIVATE_KEY").orNull
    if (!certificateChain.isNullOrBlank() && !privateKey.isNullOrBlank()) {
        signing {
            this.certificateChain = certificateChain
            this.privateKey = privateKey
            providers.environmentVariable("PRIVATE_KEY_PASSWORD").orNull?.let { password = it }
        }
    }
}

tasks {
    withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        // 2023.x 和 2024.1 的 IDE 仍运行在 Java 17。
        options.release.set(17)
    }

    processResources {
        // 让离线安装包自身携带发布与隐私条款，而不是只依赖仓库页面。
        from(rootProject.file("LICENSE")) {
            into("META-INF")
        }
        from(rootProject.file("NOTICE")) {
            into("META-INF")
        }
        from(rootProject.file("PRIVACY.md")) {
            into("META-INF")
        }
    }

    test {
        useJUnitPlatform()
    }

    named<Zip>("buildPlugin") {
        archiveFileName.set(providers.gradleProperty("pluginName").map { name ->
            "$name-${project.version}.zip"
        })
    }
}
