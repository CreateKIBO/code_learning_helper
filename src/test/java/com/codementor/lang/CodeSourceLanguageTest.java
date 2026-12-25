package com.codementor.lang;

import com.codementor.course.CoursePracticeTarget.Capture;
import com.codementor.course.CourseTutor;
import com.codementor.course.CourseTutor.Task;
import com.codementor.model.PrivacyFilter;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Go, C and C++ attached to a follow-along question, and how they are sent. */
class CodeSourceLanguageTest {
    static final String GO = """
            package store

            func (r *Repo) Save(item Item) error {
                password := "hunter2pass"
                return r.db.Insert(item, password)
            }

            var version = "1.0"
            """;

    static final String CPP = """
            #define DB_PASSWORD "hunter2pass"

            namespace shop {
            int Cart::add(int price) {
                total_ += price;
                return total_;
            }
            }
            """;

    private static final CourseTutor.Material MATERIAL = new CourseTutor.Material("课节", "", "", List.of(), "");

    @Test
    void filesAreRecognisedByTheirExtension() {
        assertEquals(SourceLanguages.GO, CodeSourceLanguage.languageOf("main.go"));
        assertEquals(SourceLanguages.C, CodeSourceLanguage.languageOf("list.c"));
        assertEquals(SourceLanguages.CPP, CodeSourceLanguage.languageOf("Cart.cpp"));
        assertEquals(SourceLanguages.CPP, CodeSourceLanguage.languageOf("Cart.cc"));
        assertEquals(SourceLanguages.CPP, CodeSourceLanguage.languageOf("Cart.hpp"));
        assertEquals(SourceLanguages.CPP, CodeSourceLanguage.languageOf("Legacy.C"));
        assertEquals("C/C++", CodeSourceLanguage.languageOf("list.h"));
        assertNull(CodeSourceLanguage.languageOf("main.py"));
        assertNull(CodeSourceLanguage.languageOf("go.mod"));
        assertNull(CodeSourceLanguage.languageOf("CMakeLists.txt"));
        assertNull(CodeSourceLanguage.languageOf("Makefile"));
        assertNull(CodeSourceLanguage.languageOf(null));
        assertTrue(CodeSourceLanguage.isGoFileName("main.go"));
        assertTrue(CodeSourceLanguage.isCFileName("list.c"));
        assertTrue(CodeSourceLanguage.isCppFileName("Cart.cxx"));
        assertFalse(CodeSourceLanguage.isCFileName("list.h"));
    }

    @Test
    void headersAreCUnlessTheyUseCppOnlyWords() {
        assertEquals(SourceLanguages.C, CodeSourceLanguage.headerLanguage("int add(int a, int b);\n"));
        assertEquals(SourceLanguages.CPP, CodeSourceLanguage.headerLanguage("namespace shop { int add(int a); }\n"));
        assertEquals(SourceLanguages.CPP, CodeSourceLanguage.headerLanguage("std::string name();\n"));
        assertEquals(SourceLanguages.CPP, CodeSourceLanguage.headerLanguage("class Cart;\n"));
        assertEquals(SourceLanguages.CPP, CodeSourceLanguage.headerLanguage("struct S {\npublic:\n    int x;\n};\n"));
    }

    @Test
    void goSelectionFunctionAndNearbyLines() {
        int start = GO.indexOf("password :=");
        int end = GO.indexOf('\n', start);
        var selected = CodeSourceLanguage.attachGo(GO, start, end, end, true);
        assertTrue(selected.excerpt().selection());
        assertNull(selected.function());

        int caret = GO.indexOf("return r.db");
        var function = CodeSourceLanguage.attachGo(GO, caret, caret, caret, false);
        assertNotNull(function);
        assertEquals("Repo.Save", function.function());
        assertTrue(function.excerpt().text().startsWith("func (r *Repo) Save(item Item) error {"));
        assertTrue(function.excerpt().text().endsWith("}"));
        assertEquals(3, function.excerpt().startLine());
        assertEquals(6, function.excerpt().endLine());

        int outside = GO.indexOf("var version");
        var nearby = CodeSourceLanguage.attachGo(GO, outside, outside, outside, false);
        assertNull(nearby.function());
        assertFalse(nearby.excerpt().selection());
        assertTrue(nearby.excerpt().text().contains("var version"));
    }

    @Test
    void cppFunctionAroundTheCaret() {
        int caret = CPP.indexOf("total_ += price");
        var attached = CodeSourceLanguage.attachC(CPP, caret, caret, caret, false);
        assertEquals("shop::Cart::add", attached.function());
        assertEquals(4, attached.excerpt().startLine());
        assertEquals(7, attached.excerpt().endLine());
    }

    @Test
    void goContextNamesTheLanguageAndMasksShortDeclarations() {
        int caret = GO.indexOf("return r.db");
        var attached = CodeSourceLanguage.attachGo(GO, caret, caret, caret, false);
        var context = CodeSourceLanguage.context("store/repo.go", true, SourceLanguages.GO, attached, 3L);
        assertTrue(context.getModelContext().startsWith("文件：store/repo.go（Go）\n范围：函数 Repo.Save()（第 3–6 行）"));
        assertFalse(context.getModelContext().contains("hunter2pass"));
        assertFalse(context.getCode().contains("hunter2pass"));

        var request = CourseTutor.request(Task.QUESTION, MATERIAL, context, SourceLanguages.GO, "error 怎么返回？");
        assertFalse(request.data().contains("hunter2pass"));
        JsonObject data = JsonParser.parseString(request.data()).getAsJsonObject();
        assertEquals("Go", data.get("code_language").getAsString());
        assertTrue(data.has("code_context"));
        assertFalse(data.has("java_context"));
        assertFalse(data.has("file_context"));
        assertEquals("Go", request.codeLanguage());
    }

    @Test
    void cDefinesAreMaskedForSourceCodeOnly() {
        assertEquals("#define DB_PASSWORD \"***\"", PrivacyFilter.maskSourceCode("#define DB_PASSWORD \"hunter2pass\""));
        assertEquals("#define APP_NAME \"shop\"", PrivacyFilter.maskSourceCode("#define APP_NAME \"shop\""));
        String raw = PrivacyFilter.maskSourceCode("token := `hunter2pass`");
        assertFalse(raw.contains("hunter2pass"), raw);
        assertTrue(raw.contains("`***`"), raw);
        // Only literals are masked: an environment lookup is not a secret value.
        assertTrue(PrivacyFilter.maskSourceCode("apiKey := os.Getenv(\"KEY\")").contains("os.Getenv(\"KEY\")"));
        // #define is only handled for attached source code.
        assertEquals("#define DB_PASSWORD \"hunter2pass\"", PrivacyFilter.mask("#define DB_PASSWORD \"hunter2pass\""));
        // The request builder remasks attached C/C++ source, so a raw #define cannot leak through CourseTutor.
        var unmaskedDefine = new com.codementor.review.ReviewContext(
                "db.h", "db.h", "#define API_KEY \"c-raw-api-key\"",
                "文件：db.h（C）\n#define API_KEY \"c-raw-api-key\"", false, 1L, "f", -1, -1);
        var leaked = CourseTutor.request(Task.QUESTION, MATERIAL, unmaskedDefine, SourceLanguages.C, "这个宏是什么");
        assertFalse(leaked.data().contains("c-raw-api-key"), leaked.data());
        assertFalse(leaked.code().contains("c-raw-api-key"), leaked.code());
        assertTrue(CourseTutor.instructions(leaked).startsWith("你是 JetBrains IDE 里的中文 C 入门导师。"));
        assertFalse(CourseTutor.instructions(leaked).contains("IDEA"));

        var attached = CodeSourceLanguage.attachC(CPP, 0, CPP.indexOf('\n'), 0, true);
        var context = CodeSourceLanguage.context("db.h", true, SourceLanguages.CPP, attached, 1L);
        assertFalse(context.getModelContext().contains("hunter2pass"));
    }

    @Test
    void eachLanguageGetsItsOwnTutor() {
        String go = CourseTutor.instructions(Task.QUESTION, "Go");
        assertTrue(go.startsWith("你是 JetBrains IDE 里的中文 Go 入门导师。"));
        assertTrue(go.contains("一个 Go 知识点"));
        assertTrue(go.contains("按 Go 的语法和惯用写法讲解，不要把它当成 Java 或 Python 代码"));
        assertFalse(go.contains("Java 入门导师"));
        assertFalse(go.contains("IDEA"));

        String c = CourseTutor.instructions(Task.QUESTION, "C");
        assertTrue(c.startsWith("你是 JetBrains IDE 里的中文 C 入门导师。"));
        assertTrue(c.contains("不要把它当成 Java、Python 或 C++ 代码"));
        assertTrue(c.contains("不要用 C++ 的类、引用、模板或标准库来解释"));
        assertFalse(c.contains("IDEA"));
        assertFalse(c.contains("Java 入门导师"));

        String cpp = CourseTutor.instructions(Task.QUESTION, "C++");
        assertTrue(cpp.startsWith("你是 JetBrains IDE 里的中文 C++ 入门导师。"));
        assertTrue(cpp.contains("一个 C++ 知识点"));
        assertTrue(cpp.contains("不要把它当成 Java、Python 或纯 C 代码"));
        assertFalse(cpp.contains("IDEA"));
        assertFalse(cpp.contains("Java 入门导师"));

        // Python keeps its paragraph word for word.
        String python = CourseTutor.instructions(Task.QUESTION, "Python");
        assertTrue(python.endsWith("按 Python 的语法、缩进和惯用写法讲解，不要把它当成 Java 代码，"
                + "不要套用 Java 的类型、语法或类库，也不要编造片段里没有的变量、函数或模块。\n"));
        assertFalse(python.contains("IDEA"));
        assertFalse(python.contains("Java 入门导师"));
        // Without code, the Java tutor stays.
        assertTrue(CourseTutor.instructions(Task.QUESTION).startsWith("你是 IDEA 里的中文 Java 入门导师。"));
    }

    @Test
    void goCAndCppAreCodeButNotJava() {
        var attached = CodeSourceLanguage.attachGo(GO, 0, 0, GO.indexOf("return r.db"), false);
        var context = CodeSourceLanguage.context("repo.go", true, SourceLanguages.GO, attached, 1L);
        for (String kind : List.of(SourceLanguages.GO, SourceLanguages.C, SourceLanguages.CPP, "c++", "go")) {
            assertTrue(SourceLanguages.isSourceKind(kind), kind);
            Capture capture = new Capture(null, null, context, kind);
            assertTrue(capture.isCode(), kind);
            assertFalse(capture.isJava(), kind);
        }
        assertFalse(new Capture(null, null, context, "TOML").isCode());
    }
}
