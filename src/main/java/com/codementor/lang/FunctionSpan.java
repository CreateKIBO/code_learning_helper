package com.codementor.lang;

/**
 * A function found in source text. Lines are 1-based and inclusive; {@code startOffset} is the start of the first line
 * and {@code endOffset} the end of the last line without its line break.
 */
public record FunctionSpan(String name, String qualifiedName, int startLine, int endLine, int startOffset,
                           int endOffset) {}
