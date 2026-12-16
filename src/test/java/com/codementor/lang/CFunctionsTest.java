package com.codementor.lang;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The function definition around the caret, found from C or C++ text alone. */
class CFunctionsTest {
    static final String CPP = """
            #include <vector>
            #define MAX(a, b) \\
                ((a) > (b) ? (a) : (b))

            namespace shop {

            class Cart : public Base<int> {
            public:
                Cart() : items{}, total_(0) {
                    reset();
                }

                int total() const {
                    return total_;   // "}" in comment
                }

            private:
                std::vector<int> items;
                int total_ = 0;
            };

            int Cart::add(int price) {
                const char* s = "{";
                total_ += price;
                return total_;
            }

            bool operator==(const Cart& a, const Cart& b) {
                return a.total() == b.total();
            }

            }  // namespace shop

            int main() {
                auto f = [](int x) { return x; };
                return f(0);
            }
            """;

    static final String C = """
            #include <stdio.h>

            struct point { int x; int y; };

            static const struct ops table = { .open = 0 };

            struct point make_point(int x, int y) {
                struct point p = { x, y };
                return p;
            }

            #ifdef __cplusplus
            extern "C" {
            #endif
            int add(int a, int b)
            {
                /* { not a brace */
                return a + b;
            }
            #ifdef __cplusplus
            }
            #endif
            """;

    private static FunctionSpan at(String text, String marker) {
        return CFunctions.enclosing(text, text.indexOf(marker) + 1);
    }

    @Test
    void constructorWithAnInitializerListInsideClassAndNamespace() {
        var constructor = at(CPP, "reset();");
        assertNotNull(constructor);
        assertEquals("Cart", constructor.name());
        assertEquals("shop::Cart::Cart", constructor.qualifiedName());
        assertEquals(9, constructor.startLine());
        assertEquals(11, constructor.endLine());
    }

    @Test
    void methodsOutOfLineDefinitionsAndOperators() {
        var total = at(CPP, "return total_;   //");
        assertEquals("shop::Cart::total", total.qualifiedName());
        assertEquals(13, total.startLine());
        assertEquals(15, total.endLine());

        var add = at(CPP, "total_ += price");
        assertEquals("add", add.name());
        assertEquals("shop::Cart::add", add.qualifiedName());
        assertEquals(22, add.startLine());
        assertEquals(26, add.endLine());

        var equals = at(CPP, "a.total() == b.total()");
        assertEquals("shop::operator==", equals.qualifiedName());
        assertEquals(28, equals.startLine());
        assertEquals(30, equals.endLine());
    }

    @Test
    void aLambdaBelongsToTheFunctionAroundIt() {
        var main = at(CPP, "return x;");
        assertEquals("main", main.qualifiedName());
        assertEquals(34, main.startLine());
        assertEquals(37, main.endLine());
    }

    @Test
    void membersMacrosAndNamespacesAreNotFunctions() {
        assertNull(at(CPP, "std::vector<int> items;"));
        assertNull(at(CPP, "#define MAX"));
        assertNull(at(CPP, "namespace shop"));
        assertNull(CFunctions.enclosing("", 0));
    }

    @Test
    void cFunctionsWithStructReturnsExternCAndBraceOnTheNextLine() {
        var make = at(C, "return p;");
        assertEquals("make_point", make.qualifiedName());
        assertEquals(7, make.startLine());
        assertEquals(10, make.endLine());

        var add = at(C, "return a + b;");
        assertEquals("add", add.qualifiedName());
        assertEquals(15, add.startLine());
        assertEquals(19, add.endLine());
        assertEquals(C.indexOf("int add("), add.startOffset());
    }

    @Test
    void structBodiesAndInitializersAreNotFunctions() {
        assertNull(at(C, "int x; int y;"));
        assertNull(at(C, ".open = 0"));
        assertNull(at(C, "#include"));
    }
}
