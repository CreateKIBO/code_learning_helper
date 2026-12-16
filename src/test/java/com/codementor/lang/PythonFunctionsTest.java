package com.codementor.lang;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The {@code def} / {@code async def} around the caret, found from Python text alone. */
class PythonFunctionsTest {
    static final String SOURCE = """
            import os

            @decorator
            def top(a,
                    b):
                \"""Doc
            not indented
                \"""
                return a + b

            class Cart:
                def total(self):
                    def inner(x):
                        return x * 2
                    return sum(inner(i) for i in self.items)

                async def load(self):
                    data = (
            1, 2)
                    return data

            x = top(1, 2)
            """;

    private static PythonFunctions.Function at(String marker) {
        return PythonFunctions.enclosing(SOURCE, SOURCE.indexOf(marker) + 1);
    }

    @Test
    void multiLineSignatureDocstringAndDecoratorBelongToTheFunction() {
        var top = at("not indented");
        assertNotNull(top);
        assertEquals("top", top.qualifiedName());
        assertEquals(3, top.startLine());
        assertEquals(9, top.endLine());
        assertEquals(SOURCE.indexOf("@decorator"), top.startOffset());
        assertEquals(SOURCE.indexOf("    return a + b") + "    return a + b".length(), top.endOffset());
        assertEquals("top", at("@decorator").qualifiedName());
        assertEquals("top", at("b):").qualifiedName());
    }

    @Test
    void theInnermostFunctionWinsAndMethodsAreQualifiedByTheirClass() {
        var inner = at("return x * 2");
        assertEquals("Cart.total.inner", inner.qualifiedName());
        assertEquals(13, inner.startLine());
        assertEquals(14, inner.endLine());

        var total = at("return sum(");
        assertEquals("Cart.total", total.qualifiedName());
        assertEquals(12, total.startLine());
        assertEquals(15, total.endLine());
    }

    @Test
    void asyncDefAndBracketContinuationAtColumnZero() {
        var load = at("1, 2)");
        assertNotNull(load);
        assertEquals("load", load.name());
        assertEquals("Cart.load", load.qualifiedName());
        assertEquals(17, load.startLine());
        assertEquals(20, load.endLine());
    }

    @Test
    void codeOutsideEveryFunctionHasNone() {
        assertNull(at("import os"));
        assertNull(at("x = top(1, 2)"));
        assertNull(at("class Cart"));
        assertNull(PythonFunctions.enclosing("", 0));
    }

    @Test
    void tabsCrlfAndOneLineFunctions() {
        String text = "def a(): return 1\r\ndef b():\r\n\tif x:\r\n\t\treturn 2\r\n\treturn 3\r\nprint(b())\r\n";
        assertEquals("a", PythonFunctions.enclosing(text, 2).name());
        var b = PythonFunctions.enclosing(text, text.indexOf("return 2"));
        assertEquals("b", b.name());
        assertEquals(2, b.startLine());
        assertEquals(5, b.endLine());
        assertEquals(text.indexOf("\treturn 3") + "\treturn 3".length(), b.endOffset());
        assertNull(PythonFunctions.enclosing(text, text.indexOf("print")));
    }

    @Test
    void hashesAndBracketsInsideStringsDoNotConfuseTheScan() {
        String text = """
                def f():
                    s = "( # not a comment"
                    t = ')'
                    return s
                y = 1
                """;
        var f = PythonFunctions.enclosing(text, text.indexOf("return s"));
        assertEquals("f", f.name());
        assertEquals(4, f.endLine());
        assertNull(PythonFunctions.enclosing(text, text.indexOf("y = 1")));
    }
}
