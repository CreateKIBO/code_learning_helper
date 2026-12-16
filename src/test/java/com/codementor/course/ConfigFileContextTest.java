package com.codementor.course;

import com.codementor.course.ConfigFileContext.Kind;
import com.codementor.course.CourseTutor.Task;
import com.codementor.model.PrivacyFilter;
import com.codementor.review.ReviewContext;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Configuration file pieces attached to a course question (XML, YAML, properties, Gradle, TOML, JSON). */
class ConfigFileContextTest {
    static final String POM = """
            <project>
              <modelVersion>4.0.0</modelVersion>
              <dependencies>
                <dependency>
                  <groupId>org.springframework.boot</groupId>
                  <artifactId>spring-boot-starter-web</artifactId>
                </dependency>
              </dependencies>
            </project>
            """;

    @Test
    void commonTextConfigurationFilesAreRecognised() {
        assertEquals(Kind.XML, ConfigFileContext.kindOf("pom.xml"));
        assertEquals(Kind.XML, ConfigFileContext.kindOf("applicationContext.XML"));
        assertEquals(Kind.YAML, ConfigFileContext.kindOf("application.yml"));
        assertEquals(Kind.YAML, ConfigFileContext.kindOf("docker-compose.yaml"));
        assertEquals(Kind.PROPERTIES, ConfigFileContext.kindOf("application-dev.properties"));
        assertEquals(Kind.GRADLE, ConfigFileContext.kindOf("build.gradle"));
        assertEquals(Kind.GRADLE, ConfigFileContext.kindOf("settings.gradle.kts"));
        assertEquals(Kind.TOML, ConfigFileContext.kindOf("libs.versions.toml"));
        assertEquals(Kind.JSON, ConfigFileContext.kindOf("package.json"));
        for (String other : new String[]{"Main.java", "Main.kt", "notes.txt", "logo.png", "app.jar", "README.md", null}) {
            assertNull(ConfigFileContext.kindOf(other), String.valueOf(other));
        }
    }

    @Test
    void aSelectionIsAttachedAsSelected() {
        int start = POM.indexOf("<dependency>");
        int end = POM.indexOf("</dependency>") + "</dependency>".length();
        var excerpt = ConfigFileContext.excerpt(POM, start, end, end, true);
        assertTrue(excerpt.selection());
        assertFalse(excerpt.truncated());
        assertEquals(POM.substring(start, end), excerpt.text());
        assertEquals(4, excerpt.startLine());
        assertEquals(7, excerpt.endLine());

        String longSelection = "key.line=value\n".repeat(1_000);
        var cut = ConfigFileContext.excerpt(longSelection, 0, longSelection.length(), 0, true);
        assertTrue(cut.truncated());
        assertTrue(cut.text().length() <= ConfigFileContext.MAX_SELECTION_CHARS);
        assertTrue(cut.text().endsWith("value"), "cut on a whole line");
    }

    @Test
    void withoutASelectionTheLinesAroundTheCaretAreAttachedWithinTheLimit() {
        StringBuilder yaml = new StringBuilder();
        for (int i = 1; i <= 200; i++) yaml.append("key").append(i).append(": value").append(i).append('\n');
        String text = yaml.toString();
        int caret = text.indexOf("key100:");
        var excerpt = ConfigFileContext.excerpt(text, caret, caret, caret, false);
        assertFalse(excerpt.selection());
        assertTrue(excerpt.text().contains("key100: value100"));
        assertEquals(100 - ConfigFileContext.NEARBY_LINES_EACH_SIDE, excerpt.startLine());
        assertEquals(100 + ConfigFileContext.NEARBY_LINES_EACH_SIDE, excerpt.endLine());

        // Long lines: fewer lines, still centred on the caret and within the limit.
        StringBuilder wide = new StringBuilder();
        for (int i = 1; i <= 60; i++) wide.append("k").append(i).append('=').append("v".repeat(300)).append('\n');
        String wideText = wide.toString();
        int wideCaret = wideText.indexOf("k30=");
        var narrowed = ConfigFileContext.excerpt(wideText, wideCaret, wideCaret, wideCaret, false);
        assertTrue(narrowed.text().length() <= ConfigFileContext.MAX_NEARBY_CHARS);
        assertTrue(narrowed.text().contains("k30="));

        // One very long line (minified JSON): a window around the caret.
        String minified = "{" + "\"a\":1,".repeat(2_000) + "\"target\":true}";
        int jsonCaret = minified.indexOf("\"target\"");
        var window = ConfigFileContext.excerpt(minified, 0, 0, jsonCaret, false);
        assertTrue(window.truncated());
        assertTrue(window.text().length() <= ConfigFileContext.MAX_NEARBY_CHARS);
        assertTrue(window.text().contains("\"target\""));

        assertNull(ConfigFileContext.excerpt("   \n\n  ", 0, 0, 0, false));
        // A blank selection falls back to the lines around the caret.
        int blank = POM.indexOf("\n") + 1;
        assertFalse(ConfigFileContext.excerpt(POM, blank, blank + 1, blank, true).selection());
    }

    @Test
    void theRequestCarriesAMaskedFileContextAndJavaRequestsAreUnchanged() {
        String properties = "spring.datasource.url=jdbc:mysql://localhost:3306/shop\nspring.datasource.password=hunter2secret\n";
        var excerpt = ConfigFileContext.excerpt(properties, 0, properties.length(), 0, true);
        ReviewContext context = ConfigFileContext.context("src/main/resources/application.properties", true,
                Kind.PROPERTIES, excerpt, 7);
        assertEquals("src/main/resources/application.properties", context.getFilePath());
        assertTrue(context.getModelContext().contains("properties 配置"));
        assertTrue(context.getModelContext().contains("选中的第 1–2 行"));

        var material = new CourseTutor.Material("配置数据源", "", "", List.of(), "");
        var request = CourseTutor.request(Task.QUESTION, material, context, Kind.PROPERTIES.label(), "这个 url 什么意思？");
        JsonObject data = JsonParser.parseString(request.data()).getAsJsonObject();
        assertEquals("properties", data.get("file_kind").getAsString());
        assertFalse(data.has("java_context"));
        assertTrue(data.get("file_context").getAsString().contains("spring.datasource.url"));
        assertFalse(request.data().contains("hunter2secret"), request.data());
        assertTrue(request.hasFileContext());
        assertTrue(CourseTutor.instructions(Task.QUESTION, true).contains("file_context"));

        // Java: exactly the request and instructions as before.
        ReviewContext java = new ReviewContext("src/Main.java", "main", "int i = 0;", "class Main {}", false, 1, "f", 0, 10);
        var before = CourseTutor.request(Task.QUESTION, material, java, "问题");
        assertEquals(before.data(), CourseTutor.request(Task.QUESTION, material, java, "", "问题").data());
        assertTrue(before.data().contains("\"java_context\""));
        assertFalse(before.hasFileContext());
        assertEquals(CourseTutor.instructions(Task.QUESTION), CourseTutor.instructions(Task.QUESTION, false));
    }

    @Test
    void xmlSecretsAreMaskedBeforeTheyLeave() {
        String xml = """
                <settings>
                  <server>
                    <id>nexus</id>
                    <username>deploy</username>
                    <password>hunter2secret</password>
                  </server>
                  <bean id="ds" class="com.zaxxer.hikari.HikariDataSource">
                    <property name="jdbcUrl" value="jdbc:mysql://localhost/shop"/>
                    <property name="password" value="s3cretValue"/>
                    <property name="password" value="${db.password}"/>
                  </bean>
                </settings>
                """;
        var excerpt = ConfigFileContext.excerpt(xml, 0, xml.length(), 0, true);
        ReviewContext context = ConfigFileContext.context("settings.xml", true, Kind.XML, excerpt, 1);
        String sent = CourseTutor.request(Task.QUESTION, new CourseTutor.Material("Maven", "", "", List.of(), ""),
                context, Kind.XML.label(), "这是什么？").data();
        assertFalse(sent.contains("hunter2secret"), sent);
        assertFalse(sent.contains("s3cretValue"), sent);
        assertTrue(sent.contains("nexus"));
        assertTrue(sent.contains("jdbc:mysql://localhost/shop"));
        assertTrue(sent.contains("${db.password}"), "placeholders are not secrets");
        assertTrue(PrivacyFilter.maskXml("<db:password>p4ssw0rdValue</db:password>").contains("<db:password>***</db:password>"));
        assertEquals("<password>${db.password}</password>", PrivacyFilter.maskXml("<password>${db.password}</password>"));
    }

    @Test
    void xmlKeyAttributeTextAndCdataAreMasked() {
        assertEquals("<property name=\"password\">***</property>",
                PrivacyFilter.maskConfig("<property name=\"password\">s3cretValue</property>"));
        assertEquals("<entry key=\"jdbc.password\">***</entry>",
                PrivacyFilter.maskConfig("<entry key=\"jdbc.password\">s3cretValue</entry>"));
        assertEquals("<password><![CDATA[***]]></password>",
                PrivacyFilter.maskConfig("<password><![CDATA[s3cretValue]]></password>"));
        assertEquals("<property name=\"password\"><![CDATA[***]]></property>",
                PrivacyFilter.maskConfig("<property name=\"password\"><![CDATA[s3cretValue]]></property>"));
        assertEquals("<property name=\"password\">\n    ***\n</property>",
                PrivacyFilter.maskConfig("<property name=\"password\">\n    s3cretValue\n</property>"));
        // Placeholders, non-sensitive keys and the existing forms.
        assertEquals("<property name=\"password\">${db.password}</property>",
                PrivacyFilter.maskConfig("<property name=\"password\">${db.password}</property>"));
        assertEquals("<property name=\"jdbcUrl\">jdbc:mysql://localhost/shop</property>",
                PrivacyFilter.maskConfig("<property name=\"jdbcUrl\">jdbc:mysql://localhost/shop</property>"));
        assertEquals("<password>***</password>", PrivacyFilter.maskXml("<password>hunter2secret</password>"));
        assertEquals("<property name=\"password\" value=\"***\"/>",
                PrivacyFilter.maskXml("<property name=\"password\" value=\"s3cretValue\"/>"));
    }

    @Test
    void yamlBlockScalarValuesAreMasked() {
        assertEquals("db:\n  password: |\n    ***\n    ***\n  user: root\n",
                PrivacyFilter.maskConfig("db:\n  password: |\n    s3cretOne\n    s3cretTwo\n  user: root\n"));
        assertEquals("password: ***\n  ***\n", PrivacyFilter.maskConfig("password: >-\n  s3cretValue\n"));
        assertEquals("- \"db.token\": | # note\n    ***\n",
                PrivacyFilter.maskConfig("- \"db.token\": | # note\n    s3cretValue\n"));
        assertEquals("password: |\n  ${DB_PASSWORD}\n", PrivacyFilter.maskConfig("password: |\n  ${DB_PASSWORD}\n"));
        assertEquals("description: |\n  password rules\n", PrivacyFilter.maskConfig("description: |\n  password rules\n"));
        assertEquals("password: plainSecret", PrivacyFilter.maskConfig("password: plainSecret"));
    }

    @Test
    void gradleSpaceSeparatedArgumentsAreMasked() {
        assertEquals("password '***'", PrivacyFilter.maskConfig("password 's3cretValue'"));
        assertEquals("    storePassword \"***\"", PrivacyFilter.maskConfig("    storePassword \"s3cretValue\""));
        assertEquals("password('***')", PrivacyFilter.maskConfig("password('s3cretValue')"));
        assertEquals("password '${dbPassword}'", PrivacyFilter.maskConfig("password '${dbPassword}'"));
        assertEquals("implementation 'org.foo:bar:1.0'", PrivacyFilter.maskConfig("implementation 'org.foo:bar:1.0'"));
        // The generic mask used for Java code does not apply the Gradle rule.
        assertEquals("password 's3cretValue'", PrivacyFilter.mask("password 's3cretValue'"));
    }

    private static ReviewContext attached(String path, Kind kind, String text) {
        var excerpt = ConfigFileContext.excerpt(text, 0, text.length(), 0, true);
        return ConfigFileContext.context(path, true, kind, excerpt, 1);
    }

    @Test
    void attachedYamlAndGradlePiecesAreMaskedInTheRequest() {
        var material = new CourseTutor.Material("Maven", "", "", List.of(), "");
        String yaml = CourseTutor.request(Task.QUESTION, material,
                attached("src/main/resources/application.yml", Kind.YAML, "spring:\n  datasource:\n    password: |\n      yamlSecretValue\n"),
                Kind.YAML.label(), "这是什么？").data();
        assertFalse(yaml.contains("yamlSecretValue"), yaml);
        String gradle = CourseTutor.request(Task.QUESTION, material,
                attached("build.gradle", Kind.GRADLE, "signing {\n    password 'gradleSecretValue'\n}\n"),
                Kind.GRADLE.label(), "这是什么？").data();
        assertFalse(gradle.contains("gradleSecretValue"), gradle);
        String xml = CourseTutor.request(Task.QUESTION, material,
                attached("pom.xml", Kind.XML, "<property name=\"password\">xmlSecretValue</property>"),
                Kind.XML.label(), "这是什么？").data();
        assertFalse(xml.contains("xmlSecretValue"), xml);
    }
}
