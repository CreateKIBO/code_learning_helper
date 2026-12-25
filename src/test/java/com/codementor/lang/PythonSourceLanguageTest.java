package com.codementor.lang;

import com.codementor.course.CoursePracticeTarget.Capture;
import com.codementor.course.CourseTutor;
import com.codementor.course.CourseTutor.Task;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Python attached to a follow-along question: selection, function around the caret, and how it is sent. */
class PythonSourceLanguageTest {
    static final String SOURCE = """
            import os

            class Cart:
                async def load(self):
                    password = "hunter2pass"
                    return await fetch(self.url)

            print(Cart())
            """;

    @Test
    void pythonFilesAreRecognisedByName() {
        assertTrue(PythonSourceLanguage.isPythonFileName("main.py"));
        assertTrue(PythonSourceLanguage.isPythonFileName("Tool.PYW"));
        assertFalse(PythonSourceLanguage.isPythonFileName("main.pyc"));
        assertFalse(PythonSourceLanguage.isPythonFileName("Main.java"));
        assertFalse(PythonSourceLanguage.isPythonFileName(null));
    }

    @Test
    void aSelectionIsAttachedAsSelected() {
        int start = SOURCE.indexOf("password");
        int end = SOURCE.indexOf("\n", start);
        var attached = PythonSourceLanguage.attach(SOURCE, start, end, end, true);
        assertNotNull(attached);
        assertTrue(attached.excerpt().selection());
        assertNull(attached.function());
        assertEquals(SOURCE.substring(start, end), attached.excerpt().text());
    }

    @Test
    void withoutASelectionTheFunctionAroundTheCaretIsAttached() {
        int caret = SOURCE.indexOf("return await");
        var attached = PythonSourceLanguage.attach(SOURCE, caret, caret, caret, false);
        assertNotNull(attached);
        assertEquals("Cart.load", attached.function());
        assertFalse(attached.excerpt().selection());
        assertTrue(attached.excerpt().text().startsWith("    async def load(self):"));
        assertTrue(attached.excerpt().text().endsWith("return await fetch(self.url)"));
        assertEquals(4, attached.excerpt().startLine());
        assertEquals(6, attached.excerpt().endLine());

        // A blank selection counts as none.
        var blank = PythonSourceLanguage.attach(SOURCE, caret - 4, caret, caret, true);
        assertEquals("Cart.load", blank.function());
    }

    @Test
    void outsideEveryFunctionTheLinesAroundTheCaretAreAttached() {
        int caret = SOURCE.indexOf("print(");
        var attached = PythonSourceLanguage.attach(SOURCE, caret, caret, caret, false);
        assertNotNull(attached);
        assertNull(attached.function());
        assertFalse(attached.excerpt().selection());
        assertTrue(attached.excerpt().text().contains("print(Cart())"));
        assertNull(PythonSourceLanguage.attach("   \n", 0, 0, 0, false));
    }

    @Test
    void aLongFunctionIsCutAtALineEnd() {
        String text = "def big():\n" + "    x = 1\n".repeat(800);
        var attached = PythonSourceLanguage.attach(text, 3, 3, 3, false);
        String body = attached.excerpt().text();
        assertTrue(attached.excerpt().truncated());
        assertTrue(body.length() <= com.codementor.course.ConfigFileContext.MAX_SELECTION_CHARS);
        assertTrue(body.endsWith("x = 1"));
        assertEquals(1 + body.chars().filter(c -> c == '\n').count(), attached.excerpt().endLine());
    }

    @Test
    void theContextNamesPythonAndTheFunctionAndIsMasked() {
        int caret = SOURCE.indexOf("return await");
        var attached = PythonSourceLanguage.attach(SOURCE, caret, caret, caret, false);
        var context = PythonSourceLanguage.context("app/cart.py", true, attached, 7L);
        assertTrue(context.getModelContext().startsWith("文件：app/cart.py（Python）\n范围：函数 Cart.load()（第 4–6 行）"));
        assertFalse(context.getCode().contains("hunter2pass"));
        assertFalse(context.getModelContext().contains("hunter2pass"));
        assertEquals(7L, context.getDocumentStamp());
    }

    @Test
    void pythonIsCodeButNotJavaAndNotConfiguration() {
        var attached = PythonSourceLanguage.attach(SOURCE, 0, 0, SOURCE.indexOf("return await"), false);
        var context = PythonSourceLanguage.context("cart.py", true, attached, 1L);
        Capture python = new Capture(null, null, context, SourceLanguages.PYTHON);
        assertTrue(python.isCode());
        assertFalse(python.isJava());
        assertTrue(new Capture(null, null, context, "").isCode());
        assertFalse(new Capture(null, null, context, "YAML").isCode());
        assertTrue(SourceLanguages.isSourceKind("Python"));
        assertFalse(SourceLanguages.isSourceKind(""));
        assertFalse(SourceLanguages.isSourceKind("XML"));
    }

    @Test
    void pythonIsSentAsCodeContextAndTheTutorIsNotAJavaTutor() {
        var attached = PythonSourceLanguage.attach(SOURCE, 0, 0, SOURCE.indexOf("return await"), false);
        var context = PythonSourceLanguage.context("cart.py", true, attached, 1L);
        var material = new CourseTutor.Material("协程", "", "", List.of(), "");
        var request = CourseTutor.request(Task.QUESTION, material, context, SourceLanguages.PYTHON, "await 做了什么？");
        JsonObject data = JsonParser.parseString(request.data()).getAsJsonObject();
        assertEquals("Python", data.get("code_language").getAsString());
        assertTrue(data.get("code_context").getAsString().contains("async def load"));
        assertFalse(data.has("java_context"));
        assertFalse(data.has("file_context"));
        assertFalse(request.hasFileContext());
        assertEquals("Python", request.codeLanguage());

        String instructions = CourseTutor.instructions(request);
        assertTrue(instructions.startsWith("你是 JetBrains IDE 里的中文 Python 入门导师。"));
        assertTrue(instructions.contains("一个 Python 知识点"));
        assertTrue(instructions.contains("code_context"));
        assertTrue(instructions.contains("不要把它当成 Java 代码"));
        assertFalse(instructions.contains("Java 入门导师"));
        assertFalse(instructions.contains("Java 知识点"));
        assertFalse(instructions.contains("IDEA"));
    }

    @Test
    void javaAndConfigurationRequestsKeepTheirInstructions() {
        var material = new CourseTutor.Material("数组", "", "", List.of(), "");
        var none = CourseTutor.request(Task.QUESTION, material, null, "为什么");
        assertEquals("", none.codeLanguage());
        assertEquals(CourseTutor.instructions(Task.QUESTION), CourseTutor.instructions(none));
        assertTrue(CourseTutor.instructions(none).startsWith("你是 IDEA 里的中文 Java 入门导师。"));

        var attached = PythonSourceLanguage.attach(SOURCE, 0, 0, SOURCE.indexOf("print("), false);
        var context = PythonSourceLanguage.context("a.yml", true, attached, 1L);
        var config = CourseTutor.request(Task.QUESTION, material, context, "YAML", "这是什么");
        assertEquals("", config.codeLanguage());
        assertEquals(CourseTutor.instructions(Task.QUESTION, true), CourseTutor.instructions(config));
    }
}
