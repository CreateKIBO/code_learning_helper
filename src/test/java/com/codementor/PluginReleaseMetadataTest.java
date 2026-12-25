package com.codementor;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Release metadata: Marketplace plugin ID changed, local package and data names did not. */
class PluginReleaseMetadataTest {
    @Test
    void pluginIdChangedWithoutRuntimeLookupsOfTheLegacyId() throws Exception {
        String pluginXml = Files.readString(Path.of("src/main/resources/META-INF/plugin.xml"));
        assertTrue(pluginXml.contains("<id>io.github.createkibo.codementor</id>"));
        assertFalse(pluginXml.contains("<id>com.codementor</id>"));
        assertTrue(pluginXml.contains("id=\"com.codementor.settings.CodeMentorConfigurable\""));
        assertTrue(pluginXml.contains("email=\"1362281442@qq.com\""));

        String settings = Files.readString(Path.of("src/main/java/com/codementor/settings/CodeMentorSettings.java"));
        assertTrue(settings.contains("codeMentor.xml"));

        List<String> lookups = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file);
                if (text.contains("PluginId")
                        || text.contains("PluginManagerCore.getPlugin")
                        || text.contains("\"com.codementor\"")) {
                    lookups.add(file.toString());
                }
            }
        }
        assertEquals(List.of(), lookups, "no runtime plugin-id lookup needs to follow the Marketplace ID change");
    }
}
