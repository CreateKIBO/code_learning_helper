package com.codementor.course.handout;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Java names in code or in a question, and a conservative test for lines that are code rather than prose. */
public final class JavaSymbols {
    public static final int MAX_SYMBOLS = 64;
    private static final Pattern DOTTED = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");
    private static final Set<String> KEYWORDS = Set.of(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue",
            "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if",
            "implements", "import", "instanceof", "int", "interface", "long", "native", "new", "package", "private",
            "protected", "public", "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while", "var", "record", "yield", "true",
            "false", "null", "java", "lang", "util", "the", "and", "or", "of", "to", "in", "is", "it", "a", "an");
    private static final Pattern CODE_START = Pattern.compile(
            "^(//|/\\*|\\*|@[A-Za-z]|import\\s|package\\s|public\\s|private\\s|protected\\s|static\\s|final\\s|"
                    + "class\\s|interface\\s|enum\\s|return\\b|if\\s*\\(|for\\s*\\(|while\\s*\\(|do\\s*\\{|else\\b|"
                    + "try\\s*\\{|catch\\s*\\(|switch\\s*\\(|case\\s|System\\.|\\}|\\{)");

    private JavaSymbols() {}

    /** Distinct names in order of first appearance: dotted calls ({@code System.out.println}) and identifiers. */
    public static List<String> extract(String text) {
        Set<String> symbols = new LinkedHashSet<>();
        if (text == null || text.isEmpty()) return List.of();
        Matcher dotted = DOTTED.matcher(text);
        while (dotted.find() && symbols.size() < MAX_SYMBOLS) symbols.add(dotted.group());
        Matcher identifier = IDENTIFIER.matcher(text);
        while (identifier.find() && symbols.size() < MAX_SYMBOLS) {
            String name = identifier.group();
            if (name.length() >= 2 && !KEYWORDS.contains(name)) symbols.add(name);
        }
        return List.copyOf(symbols);
    }

    /** A line that reads as Java: ends like a statement or block, or starts like a declaration or keyword. */
    public static boolean looksLikeCode(String line) {
        String trimmed = line.strip();
        if (trimmed.isEmpty()) return false;
        int cjk = 0;
        for (int i = 0; i < trimmed.length(); i++) {
            if (Character.UnicodeScript.of(trimmed.charAt(i)) == Character.UnicodeScript.HAN) cjk++;
        }
        boolean comment = trimmed.startsWith("//") || trimmed.startsWith("/*") || trimmed.startsWith("*");
        if (!comment && cjk * 2 > trimmed.length()) return false;
        if (trimmed.endsWith(";") || trimmed.endsWith("{") || trimmed.endsWith("}") || trimmed.endsWith("};")) return true;
        return CODE_START.matcher(trimmed).find();
    }
}
