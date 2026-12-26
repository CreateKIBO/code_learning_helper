package com.codementor.context;

import com.codementor.lang.SourceLanguages;
import com.codementor.review.ReviewContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Text mentor extraction for Python, Go, C and C++: selection, function span, identity, masking and budget. */
class TextContextExtractorTest {
    private static final String PYTHON = """
            import os
            from pathlib import Path

            class Cart:
                def load(self):
                    password = "hunter2pass"
                    token = os.getenv("APP_TOKEN")
                    return token

            print(Cart())
            """;

    private static final String GO = """
            package store

            import (
                "os"
            )

            func (r *Repo) Save(item Item) error {
                password := "hunter2pass"
                secret := os.Getenv("APP_SECRET")
                return r.db.Insert(item, password, secret)
            }
            """;

    private static final String C = """
            #include <stdio.h>
            #define DB_PASSWORD "hunter2pass"

            int add(int left, int right) {
                const char *home = getenv("HOME");
                return left + right + (home ? 0 : 1);
            }
            """;

    private static final String CPP = """
            #include <string>
            #define API_KEY "hunter2pass"

            namespace shop {
            int Cart::add(int price) {
                total_ += price;
                return total_;
            }
            }
            """;

    @Test
    void selectionKeepsOffsetsUnsetAndMasksSecrets() {
        ReviewContext python = selection(PYTHON, SourceLanguages.PYTHON, "password = \"hunter2pass\"");
        assertEquals("选中代码", python.getTargetName());
        assertEquals("", python.getTargetIdentity());
        assertEquals(-1, python.getMethodStart());
        assertEquals(-1, python.getMethodEnd());
        assertEquals(SourceLanguages.PYTHON, python.getSourceLanguage());
        assertFalse(python.isJava());
        assertFalse(python.getCode().contains("hunter2pass"));
        assertTrue(python.getCode().contains("***"));

        ReviewContext go = selection(GO, SourceLanguages.GO, "password := \"hunter2pass\"");
        assertFalse(go.getCode().contains("hunter2pass"));
        ReviewContext c = selection(C, SourceLanguages.C, "#define DB_PASSWORD \"hunter2pass\"");
        assertFalse(c.getCode().contains("hunter2pass"));
        ReviewContext cpp = selection(CPP, SourceLanguages.CPP, "#define API_KEY \"hunter2pass\"");
        assertFalse(cpp.getCode().contains("hunter2pass"));
    }

    @Test
    void functionExtractionRecordsExactOffsetsAndStableIdentity() {
        assertFunction(PYTHON, SourceLanguages.PYTHON, "Cart.load", "password = \"changed\"");
        assertFunction(GO, SourceLanguages.GO, "Repo.Save", "password := \"changed\"");
        assertFunction(C, SourceLanguages.C, "add", "return left + right;");
        assertFunction(CPP, SourceLanguages.CPP, "shop::Cart::add", "return total_;");
    }

    @Test
    void environmentLookupsAreNotMasked() {
        ReviewContext python = function(PYTHON, SourceLanguages.PYTHON, "return token");
        assertTrue(python.getCode().contains("os.getenv(\"APP_TOKEN\")"));
        ReviewContext go = function(GO, SourceLanguages.GO, "os.Getenv");
        assertTrue(go.getCode().contains("os.Getenv(\"APP_SECRET\")"));
        ReviewContext c = function(C, SourceLanguages.C, "getenv");
        assertTrue(c.getCode().contains("getenv(\"HOME\")"));
    }

    @Test
    void identityStaysStableWhenSignatureOrDecoratorChanges() {
        assertStableIdentity(
                """
                @trace
                def load(self, timeout=1):
                    return token
                """,
                """
                @other
                @trace
                def load(self, timeout=9, retries=2) -> str:
                    return token
                """,
                SourceLanguages.PYTHON,
                "return token",
                "Python:load:0");
        assertStableIdentity(
                """
                func (r *Repo) Save(item Item) error {
                    return r.db.Insert(item)
                }
                """,
                """
                func (r *Repo) Save(item Item, force bool) (int, error) {
                    return r.db.Insert(item)
                }
                """,
                SourceLanguages.GO,
                "return r.db.Insert",
                "Go:Repo.Save:0");
        assertStableIdentity(
                """
                int add(int left, int right) {
                    return left + right;
                }
                """,
                """
                long add(long left, long right) {
                    return left + right;
                }
                """,
                SourceLanguages.C,
                "return left + right",
                "C:add:0");
        assertStableIdentity(
                """
                int Cart::add(int price) {
                    return total_;
                }
                """,
                """
                long Cart::add(long price, bool tax) {
                    return total_;
                }
                """,
                SourceLanguages.CPP,
                "return total_",
                "C++:Cart::add:0");
    }

    @Test
    void sameNameFunctionsStayDistinctByOccurrence() {
        String python = """
                def load():
                    return 1

                def load():
                    return 2
                """;
        ReviewContext first = function(python, SourceLanguages.PYTHON, "return 1");
        ReviewContext second = function(python, SourceLanguages.PYTHON, "return 2");
        assertEquals("Python:load:0", first.getTargetIdentity());
        assertEquals("Python:load:1", second.getTargetIdentity());

        String cpp = """
                int Cart::add(int price) {
                    return price;
                }
                int Cart::add(int price, int tax) {
                    return price + tax;
                }
                """;
        ReviewContext overload0 = function(cpp, SourceLanguages.CPP, "return price;");
        ReviewContext overload1 = function(cpp, SourceLanguages.CPP, "return price + tax");
        assertEquals("C++:Cart::add:0", overload0.getTargetIdentity());
        assertEquals("C++:Cart::add:1", overload1.getTargetIdentity());
    }

    @Test
    void outsideProjectFlagAndImportSummaryArePreserved() {
        int caret = PYTHON.indexOf("return token");
        ReviewContext context = TextContextExtractor.extractText(
                "Cart.py", false, SourceLanguages.PYTHON, PYTHON,
                caret, caret, caret, false, 7L);
        assertNotNull(context);
        assertFalse(context.isInsideProject());
        assertEquals("Cart.py", context.getFilePath());
        assertTrue(context.getModelContext().contains("import os"));
        assertTrue(context.getModelContext().contains("from pathlib import Path"));
        assertTrue(context.getModelContext().contains("Python"));
        assertTrue(context.getModelContext().length() <= ModelContextBuilder.MAX_CONTEXT_CHARS);
    }

    @Test
    void oversizedFunctionIsTruncatedToTheModelBudget() {
        String body = "x = 1\n".repeat(4_000);
        String source = "def huge():\n    " + body.replace("\n", "\n    ") + "    return 1\n";
        int caret = source.indexOf("return 1");
        ReviewContext context = TextContextExtractor.extractText(
                "huge.py", true, SourceLanguages.PYTHON, source,
                caret, caret, caret, false, 1L);
        assertNotNull(context);
        assertTrue(context.isTruncated());
        assertTrue(context.getModelContext().length() <= ModelContextBuilder.MAX_CONTEXT_CHARS);
        assertTrue(context.getModelContext().contains("目标代码中段已按字符预算截断"));
    }

    @Test
    void caretOutsideEveryFunctionWithoutSelectionReturnsNull() {
        int caret = PYTHON.indexOf("print");
        assertNull(TextContextExtractor.extractText(
                "cart.py", true, SourceLanguages.PYTHON, PYTHON,
                caret, caret, caret, false, 1L));
    }

    private static void assertFunction(String source, String language, String qualified, String bodyEdit) {
        String needle = bodyNeedle(source, language);
        ReviewContext before = function(source, language, needle);
        assertEquals(qualified, before.getTargetName());
        assertTrue(before.getMethodStart() >= 0);
        assertTrue(before.getMethodEnd() > before.getMethodStart());
        String span = source.substring(before.getMethodStart(), before.getMethodEnd());
        assertTrue(span.contains(functionStart(source, language)));
        assertTrue(span.contains(needle) || before.getCode().contains("***"));
        String edited = source.replace(needle, bodyEdit);
        ReviewContext after = function(edited, language, bodyEdit);
        assertEquals(before.getTargetIdentity(), after.getTargetIdentity());
        assertFalse(before.getTargetIdentity().isBlank());
        assertTrue(before.getTargetIdentity().startsWith(language + ":" + qualified + ":"));
    }

    private static ReviewContext selection(String source, String language, String selected) {
        int start = source.indexOf(selected);
        assertTrue(start >= 0, selected);
        ReviewContext context = TextContextExtractor.extractText(
                "demo", true, language, source, start, start + selected.length(), start, true, 3L);
        assertNotNull(context);
        return context;
    }

    private static ReviewContext function(String source, String language, String needle) {
        int caret = source.indexOf(needle);
        assertTrue(caret >= 0, needle);
        ReviewContext context = TextContextExtractor.extractText(
                "demo", true, language, source, caret, caret, caret, false, 3L);
        assertNotNull(context);
        return context;
    }

    private static String bodyNeedle(String source, String language) {
        if (SourceLanguages.PYTHON.equals(language)) return "return token";
        if (SourceLanguages.GO.equals(language)) return "return r.db.Insert";
        if (SourceLanguages.C.equals(language)) return "return left + right";
        return "return total_;";
    }

    private static void assertStableIdentity(
            String before, String after, String language, String needle, String expected) {
        ReviewContext original = function(before, language, needle);
        ReviewContext edited = function(after, language, needle);
        assertEquals(expected, original.getTargetIdentity());
        assertEquals(original.getTargetIdentity(), edited.getTargetIdentity());
    }

    private static String functionStart(String source, String language) {
        if (SourceLanguages.PYTHON.equals(language)) return "def load";
        if (SourceLanguages.GO.equals(language)) return "func (r *Repo) Save";
        if (SourceLanguages.C.equals(language)) return "int add";
        return "int Cart::add";
    }
}
