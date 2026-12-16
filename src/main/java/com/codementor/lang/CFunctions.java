package com.codementor.lang;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the function definition around an offset in C or C++ source from the text alone: no C/C++ plugin, compiler or
 * project model. Comments, literals and preprocessor lines are ignored ({@link CodeText}); namespaces, classes and
 * {@code extern "C"} blocks are entered so methods defined inside a class are found and named {@code Class::method}.
 * A brace opens a function body when it follows a declarator {@code name(…)} (with qualifiers, a trailing return type
 * or a constructor initializer list in between).
 */
public final class CFunctions {
    private static final Set<String> NOT_A_DECLARATOR = Set.of(
            "alignas", "_Alignas", "__attribute__", "__declspec", "decltype", "noexcept", "throw", "__asm__", "asm",
            "_Pragma", "__pragma", "requires", "static_assert", "_Static_assert");
    private static final Set<String> STATEMENTS = Set.of(
            "if", "while", "for", "switch", "return", "sizeof", "catch", "do", "else");
    private static final Pattern ACCESS_LABEL = Pattern.compile("^(?:public|private|protected)\\s*:(?!:)\\s*");
    private static final Pattern ACCESS_ANYWHERE = Pattern.compile("\\b(?:public|private|protected)\\s*:(?!:)");
    private static final Pattern NAMESPACE = Pattern.compile("^(?:inline\\s+)?namespace\\b\\s*([\\w:]*)");
    private static final Pattern EXTERN_BLOCK = Pattern.compile("^extern\\s*\"\\s*\"\\s*$");
    private static final Pattern TYPE_KEYWORD = Pattern.compile("\\b(class|struct|union|enum)\\b");
    private static final Pattern TYPE_NAME = Pattern.compile(
            "\\b(?:class|struct|union)\\b(?:\\s*\\[\\[[^\\]]*\\]\\])?\\s*([A-Za-z_]\\w*(?:\\s*::\\s*[A-Za-z_]\\w*)*)");
    private static final Pattern OPERATOR = Pattern.compile(
            "\\boperator\\s*(\\(\\s*\\)|\\[\\s*\\]|new\\s*\\[\\s*\\]|delete\\s*\\[\\s*\\]|\"\\s*\"\\s*[A-Za-z_]\\w*"
                    + "|[^\\s(]+)\\s*\\(");

    private CFunctions() {}

    /** The function containing {@code offset}, or {@code null} outside every function definition. */
    public static @Nullable FunctionSpan enclosing(String text, int offset) {
        if (text == null || text.isEmpty()) return null;
        CodeText code = CodeText.of(text, CodeText.Dialect.C_FAMILY);
        return CodeText.enclosing(code, functions(code), offset);
    }

    /** Every function definition, in order. */
    public static List<FunctionSpan> functions(String text) {
        if (text == null || text.isEmpty()) return List.of();
        return functions(CodeText.of(text, CodeText.Dialect.C_FAMILY));
    }

    private enum Kind { FUNCTION, NAMESPACE, CLASS, EXTERN, MEMBER_INIT, BLOCK }

    private record Header(Kind kind, String name, int start) {}

    private record Scope(Kind kind, String name) {}

    private static List<FunctionSpan> functions(CodeText code) {
        char[] c = code.clean;
        List<FunctionSpan> found = new ArrayList<>();
        Deque<Scope> scopes = new ArrayDeque<>();
        int statement = 0;
        int parens = 0;
        int i = 0;
        while (i < c.length) {
            char ch = c[i];
            if (ch == '(') {
                parens++;
            } else if (ch == ')') {
                parens = Math.max(0, parens - 1);
            } else if (ch == ';' && parens == 0) {
                statement = i + 1;
            } else if (ch == '}') {
                if (!scopes.isEmpty()) scopes.pop();
                parens = 0;
                statement = i + 1;
            } else if (ch == '{') {
                if (parens > 0) {
                    // A braced argument or initializer inside parentheses.
                    i = code.matching(i) + 1;
                    continue;
                }
                Header header = classify(code, statement, i);
                switch (header.kind()) {
                    case FUNCTION -> {
                        int close = code.matching(i);
                        String qualified = qualify(scopes, header.name());
                        found.add(code.span(simpleName(header.name()), qualified, header.start(), close));
                        i = close + 1;
                        statement = i;
                        continue;
                    }
                    case NAMESPACE, CLASS, EXTERN -> {
                        scopes.push(new Scope(header.kind(), header.name()));
                        statement = i + 1;
                    }
                    case MEMBER_INIT -> {
                        // b{y} in a constructor initializer list: the body brace comes later in the same header.
                        i = code.matching(i) + 1;
                        continue;
                    }
                    case BLOCK -> {
                        i = code.matching(i) + 1;
                        continue;
                    }
                }
            }
            i++;
        }
        return found;
    }

    /** What the brace at {@code brace} opens, judged by the text since the last {@code ;}, {@code {} or {@code }}. */
    private static Header classify(CodeText code, int from, int brace) {
        String raw = new String(code.clean, from, brace - from);
        int offset = 0;
        while (offset < raw.length() && Character.isWhitespace(raw.charAt(offset))) offset++;
        Matcher label = ACCESS_LABEL.matcher(raw.substring(offset));
        if (label.find()) offset += label.end();
        int start = from + offset;
        String header = raw.substring(offset).stripTrailing();
        String body = withoutTemplatePrefix(header);

        Matcher namespace = NAMESPACE.matcher(body);
        if (namespace.find()) return new Header(Kind.NAMESPACE, namespace.group(1).replaceAll("\\s", ""), start);
        if (EXTERN_BLOCK.matcher(body).find()) return new Header(Kind.EXTERN, "", start);

        int declarator = -1;
        String name = null;
        Matcher operator = OPERATOR.matcher(header);
        if (operator.find() && depthAt(header, operator.start()) == 0) {
            declarator = operator.end() - 1;
            // Foo::operator== keeps its class; in bool operator==( the word before is the return type.
            boolean qualified = operator.start() > 0 && header.charAt(operator.start() - 1) == ':';
            name = (qualified ? qualifiedNameBefore(header, operator.start()) : "")
                    + header.substring(operator.start(), declarator).strip().replaceAll("\\s+", " ");
        }
        int declarationStart = 0;
        if (declarator < 0) {
            int paren = nextTopLevelParen(header, 0);
            while (paren >= 0) {
                String candidate = qualifiedNameBefore(header, paren);
                String last = candidate.substring(candidate.lastIndexOf(':') + 1);
                if (candidate.isEmpty() || STATEMENTS.contains(last)) return new Header(Kind.BLOCK, "", start);
                int close = matching(header, paren);
                if (NOT_A_DECLARATOR.contains(last)) {
                    paren = nextTopLevelParen(header, close + 1);
                    continue;
                }
                if (topLevelAssignment(header, declarationStart, paren)) return new Header(Kind.BLOCK, "", start);
                // A macro call before the real declarator (FOO(x) void f() {): the declarator is the later one.
                int later = nextDeclaratorBeforeInitializer(header, close + 1);
                if (later >= 0) {
                    declarationStart = close + 1;
                    paren = later;
                    continue;
                }
                declarator = paren;
                name = candidate;
                break;
            }
        }
        if (declarator < 0) {
            // static const struct ops table = { … }: an initializer, not a type body.
            if (topLevelAssignment(header, 0, header.length())) return new Header(Kind.BLOCK, "", start);
            Matcher type = TYPE_KEYWORD.matcher(body);
            if (type.find() && !type.group(1).equals("enum")) {
                Matcher typeName = TYPE_NAME.matcher(body);
                return new Header(Kind.CLASS, typeName.find() ? typeName.group(1).replaceAll("\\s", "") : "", start);
            }
            return new Header(Kind.BLOCK, "", start);
        }
        String tail = header.substring(matching(header, declarator) + 1);
        int colon = initializerColon(tail);
        if (colon >= 0) {
            char lastChar = header.charAt(header.length() - 1);
            if (CodeText.isIdentifierChar(lastChar) || lastChar == '>') return new Header(Kind.MEMBER_INIT, "", start);
        }
        // Q_OBJECT public: void f() {: the declaration starts after the last access label before the declarator.
        Matcher access = ACCESS_ANYWHERE.matcher(header.substring(0, declarator));
        while (access.find()) declarationStart = Math.max(declarationStart, access.end());
        while (declarationStart < header.length() && Character.isWhitespace(header.charAt(declarationStart))) {
            declarationStart++;
        }
        return new Header(Kind.FUNCTION, name, from + offset + declarationStart);
    }

    /** Drops leading {@code template<…>} clauses so their {@code class T} is not taken for a class. */
    private static String withoutTemplatePrefix(String header) {
        String rest = header;
        while (rest.startsWith("template")) {
            int angle = rest.indexOf('<');
            if (angle < 0 || !rest.substring(8, angle).isBlank()) break;
            int depth = 0;
            int end = -1;
            for (int k = angle; k < rest.length(); k++) {
                char ch = rest.charAt(k);
                if (ch == '<') depth++;
                else if (ch == '>' && --depth == 0) {
                    end = k;
                    break;
                }
            }
            if (end < 0) break;
            rest = rest.substring(end + 1).stripLeading();
        }
        return rest;
    }

    /** {@code Ns::Class::name} (or {@code ~Class}) right before {@code index}, template arguments dropped. */
    private static String qualifiedNameBefore(String header, int index) {
        int end = index;
        while (end > 0 && Character.isWhitespace(header.charAt(end - 1))) end--;
        int begin = end;
        StringBuilder name = new StringBuilder();
        while (begin > 0) {
            char ch = header.charAt(begin - 1);
            if (ch == '>') {
                int depth = 0;
                int k = begin - 1;
                for (; k >= 0; k--) {
                    if (header.charAt(k) == '>') depth++;
                    else if (header.charAt(k) == '<' && --depth == 0) break;
                }
                if (k < 0) break;
                begin = k;
                continue;
            }
            if (CodeText.isIdentifierChar(ch) || ch == ':' || ch == '~') {
                name.insert(0, ch);
                begin--;
                continue;
            }
            if (Character.isWhitespace(ch) && begin >= 2 && header.charAt(begin - 2) == ':') {
                begin--;
                continue;
            }
            break;
        }
        String result = name.toString();
        while (result.startsWith(":")) result = result.substring(1);
        return result;
    }

    private static int nextTopLevelParen(String header, int from) {
        int angle = 0;
        for (int k = from; k < header.length(); k++) {
            char ch = header.charAt(k);
            if (ch == '<') angle++;
            else if (ch == '>' && angle > 0) angle--;
            else if (ch == '(' && angle == 0) return k;
        }
        return -1;
    }

    /**
     * The next declarator-like {@code name(} after {@code from} and before a constructor initializer list's
     * {@code :}; qualifiers such as {@code noexcept(…)} do not count. -1 when there is none.
     */
    private static int nextDeclaratorBeforeInitializer(String header, int from) {
        int colon = initializerColon(header.substring(from));
        int limit = colon < 0 ? header.length() : from + colon;
        int paren = nextTopLevelParen(header, from);
        while (paren >= 0 && paren < limit) {
            String candidate = qualifiedNameBefore(header, paren);
            String last = candidate.substring(candidate.lastIndexOf(':') + 1);
            if (!last.isEmpty() && !NOT_A_DECLARATOR.contains(last) && !STATEMENTS.contains(last)) return paren;
            paren = nextTopLevelParen(header, matching(header, paren) + 1);
        }
        return -1;
    }

    /** A single {@code :} (not {@code ::}) at bracket depth 0: the start of a constructor initializer list. */
    private static int initializerColon(String tail) {
        int depth = 0;
        for (int k = 0; k < tail.length(); k++) {
            char ch = tail.charAt(k);
            if (ch == '(' || ch == '[' || ch == '{' || ch == '<') depth++;
            else if ((ch == ')' || ch == ']' || ch == '}' || ch == '>') && depth > 0) depth--;
            else if (ch == ':' && depth == 0) {
                boolean doubled = (k + 1 < tail.length() && tail.charAt(k + 1) == ':') || (k > 0 && tail.charAt(k - 1) == ':');
                if (!doubled) return k;
                k++;
            }
        }
        return -1;
    }

    /** An {@code =} at depth 0 between {@code from} and the declarator: a variable with an initializer. */
    private static boolean topLevelAssignment(String header, int from, int paren) {
        int depth = 0;
        for (int k = from; k < paren; k++) {
            char ch = header.charAt(k);
            if (ch == '(' || ch == '[' || ch == '<') depth++;
            else if ((ch == ')' || ch == ']' || ch == '>') && depth > 0) depth--;
            else if (ch == '=' && depth == 0) {
                char before = k > 0 ? header.charAt(k - 1) : ' ';
                char after = k + 1 < header.length() ? header.charAt(k + 1) : ' ';
                if (before != '=' && before != '!' && before != '<' && before != '>' && after != '=') return true;
            }
        }
        return false;
    }

    private static int depthAt(String header, int index) {
        int depth = 0;
        for (int k = 0; k < index; k++) {
            char ch = header.charAt(k);
            if (ch == '(') depth++;
            else if (ch == ')' && depth > 0) depth--;
        }
        return depth;
    }

    private static int matching(String header, int open) {
        int depth = 0;
        for (int k = open; k < header.length(); k++) {
            char ch = header.charAt(k);
            if (ch == '(') depth++;
            else if (ch == ')' && --depth == 0) return k;
        }
        return header.length() - 1;
    }

    private static String qualify(Deque<Scope> scopes, String name) {
        StringBuilder qualified = new StringBuilder();
        var iterator = scopes.descendingIterator();
        while (iterator.hasNext()) {
            Scope scope = iterator.next();
            if (scope.kind() != Kind.EXTERN && !scope.name().isEmpty()) qualified.append(scope.name()).append("::");
        }
        return qualified.append(name).toString();
    }

    private static String simpleName(String name) {
        int separator = name.lastIndexOf("::");
        return separator < 0 ? name : name.substring(separator + 2);
    }
}
