package com.codementor.lang;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The top-level {@code func} around the caret, found from Go text alone. */
class GoFunctionsTest {
    static final String SOURCE = """
            package main

            import "fmt"

            // Repo stores things. func fake() {
            type Repo[T any] struct {
                items []T
            }

            func (r *Repo[T]) Add(item T) error {
                s := "}"
                r.items = append(r.items, item)
                return nil
            }

            func adder() func(int) int {
                sum := 0
                return func(x int) int {
                    sum += x
                    return sum
                }
            }

            func Pair() (a, b int, e struct{ msg string }) {
                return 1, 2, struct{ msg string }{"ok"}
            }

            var handler = func() {
                fmt.Println(`raw }
            text`)
            }

            func external(x int) int
            """;

    private static FunctionSpan at(String marker) {
        return GoFunctions.enclosing(SOURCE, SOURCE.indexOf(marker) + 1);
    }

    @Test
    void methodsAreNamedByTheirReceiverTypeAndBracesInStringsAreIgnored() {
        var add = at("r.items = append");
        assertNotNull(add);
        assertEquals("Add", add.name());
        assertEquals("Repo.Add", add.qualifiedName());
        assertEquals(10, add.startLine());
        assertEquals(14, add.endLine());
        assertEquals(SOURCE.indexOf("func (r *Repo[T])"), add.startOffset());
        assertEquals("Repo.Add", at("func (r *Repo[T])").qualifiedName());
    }

    @Test
    void aFunctionLiteralBelongsToTheDeclarationAroundIt() {
        var adder = at("sum += x");
        assertEquals("adder", adder.qualifiedName());
        assertEquals(16, adder.startLine());
        assertEquals(22, adder.endLine());
    }

    @Test
    void resultListsWithStructTypesDoNotEndTheHeader() {
        var pair = at("struct{ msg string }{\"ok\"}");
        assertEquals("Pair", pair.qualifiedName());
        assertEquals(24, pair.startLine());
        assertEquals(26, pair.endLine());
    }

    @Test
    void outsideDeclarationsThereIsNoFunction() {
        assertNull(at("fmt.Println"), "a package-level function literal is not a declaration");
        assertNull(at("items []T"));
        assertNull(at("Repo stores things"), "comments are ignored");
        assertNull(at("func external"), "a declaration without a body");
        assertNull(at("import"));
        assertNull(GoFunctions.enclosing("", 0));
    }

    @Test
    void receiverTypes() {
        assertEquals("Repo", GoFunctions.receiverType("r *Repo[T]"));
        assertEquals("Repo", GoFunctions.receiverType("Repo"));
        assertEquals("Server", GoFunctions.receiverType(" s Server "));
        assertEquals("", GoFunctions.receiverType(""));
    }
}
