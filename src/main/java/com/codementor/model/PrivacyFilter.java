package com.codementor.model;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 发送内容的尽力型敏感信息遮盖器。
 *
 * <p>过滤器只处理高置信场景：敏感名称的赋值、认证头、JWT、常见令牌前缀、
 * URI user-info 和私钥块。它不能代替发送预览或文件排除策略。
 */
public final class PrivacyFilter {

    private static final String MASK = "***";
    private static final String KEY_NAME = "[A-Za-z][A-Za-z0-9_.-]{0,127}";
    private static final Pattern KEY_SEPARATORS = Pattern.compile("[^A-Za-z0-9]");
    private static final Pattern NUMBER_LITERAL =
            Pattern.compile("[-+]?\\d+(?:\\.\\d+)?");

    private static final Pattern PRIVATE_KEY_BLOCK = Pattern.compile(
            "-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?"
                    + "-----END [A-Z ]*PRIVATE KEY-----",
            Pattern.CASE_INSENSITIVE);

    /**
     * 键值分隔符：{@code :}、{@code =}，以及 Go/Pascal 的 {@code :=}。比较运算 {@code ==}（以及 {@code ===}）不是赋值，
     * 不再把第二个 {@code =} 当作取值遮成 {@code =***}；{@code x := …} 也不再变成 {@code x :***}。
     */
    private static final String SEPARATOR = "(?::=|[:=](?!=))";

    /** Java、JSON、properties 和 YAML 中带引号的键值赋值。 */
    private static final Pattern QUOTED_ASSIGNMENT = Pattern.compile(
            "(?m)([\\\"']?(" + KEY_NAME + ")[\\\"']?\\s*" + SEPARATOR + "\\s*)"
                    + "(?:\\\"((?:\\\\.|[^\\\"\\\\\\r\\n])*)\\\""
                    + "|'((?:\\\\.|[^'\\\\\\r\\n])*)'"
                    + "|`((?:\\\\.|[^`\\\\\\r\\n])*)`)"
    );

    /** Map.of、setProperty 等 Java 调用中的 "敏感键", "字面量"。 */
    private static final Pattern QUOTED_KEY_ARGUMENT = Pattern.compile(
            "(?m)([\\\"'](" + KEY_NAME + ")[\\\"']\\s*,\\s*)"
                    + "(?:\\\"((?:\\\\.|[^\\\"\\\\\\r\\n])*)\\\""
                    + "|'((?:\\\\.|[^'\\\\\\r\\n])*)')"
    );

    /** properties、YAML、.env 等不带引号的简单字面量。 */
    private static final Pattern UNQUOTED_ASSIGNMENT = Pattern.compile(
            "(?m)([\\\"']?(" + KEY_NAME + ")[\\\"']?\\s*" + SEPARATOR + "\\s*)"
                    + "([^\\s,;#&}\\]\\)\\(\\\"'`]+)"
    );

    /** URL 查询串里的敏感参数，例如 access_token=...。 */
    private static final Pattern QUERY_PARAMETER = Pattern.compile(
            "(?i)([?&](" + KEY_NAME + ")=)([^&\\s\\\"'<>#]+)"
    );

    /** https://user:password@host、redis://:password@host 等 URI user-info。 */
    private static final Pattern URI_USER_INFO = Pattern.compile(
            "(?i)(\\b[a-z][a-z0-9+.-]*://[^\\s/@:]*:)([^\\s/@]+)(@)"
    );

    private static final Pattern AUTH_SCHEME = Pattern.compile(
            "(?i)(\\b(?:Bearer|Basic)\\s+)([A-Za-z0-9._~+/=-]{8,})"
    );

    /** 三段式 JWT；限制每段最小长度，避免遮盖普通的 a.b.c 文本。 */
    private static final Pattern JWT = Pattern.compile(
            "(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]{5,}"
                    + "\\.[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]{5,}"
                    + "(?![A-Za-z0-9_-])"
    );

    /** 只匹配有稳定格式和合理最小长度的常见服务令牌。 */
    private static final Pattern KNOWN_TOKEN_PREFIX = Pattern.compile(
            "(?i)(?<![A-Za-z0-9])(?:"
                    + "(?:AKIA|ASIA)[0-9A-Z]{16}"
                    + "|gh[pousr]_[A-Za-z0-9_]{20,}"
                    + "|github_pat_[A-Za-z0-9_]{20,}"
                    + "|glpat-[A-Za-z0-9_-]{20,}"
                    + "|xox[baprs]-[A-Za-z0-9-]{10,}"
                    + "|sk-(?:proj-)?[A-Za-z0-9_-]{16,}"
                    + "|(?:sk|rk)_(?:live|test)_[A-Za-z0-9]{16,}"
                    + "|AIza[A-Za-z0-9_-]{30,}"
                    + ")(?![A-Za-z0-9])"
    );

    private static final Set<String> NON_SECRET_LITERALS = Set.of(
            "true", "false", "null", "none", "nil", "undefined", MASK);

    private PrivacyFilter() {}

    /** 返回遮盖后的副本；null 和空字符串保持原样。 */
    public static String mask(String content) {
        if (content == null || content.isEmpty()) return content;

        String result = content;
        if (result.contains("-----")) {
            result = PRIVATE_KEY_BLOCK.matcher(result).replaceAll(MASK);
        }
        if (result.contains("://")) {
            result = URI_USER_INFO.matcher(result).replaceAll("$1" + MASK + "$3");
        }
        result = AUTH_SCHEME.matcher(result).replaceAll("$1" + MASK);
        if (result.contains("eyJ")) {
            result = JWT.matcher(result).replaceAll(MASK);
        }
        result = KNOWN_TOKEN_PREFIX.matcher(result).replaceAll(MASK);
        result = maskQuotedAssignments(result);
        result = maskQuotedKeyArguments(result);
        result = maskUnquotedAssignments(result);
        return maskQueryParameters(result);
    }

    /**
     * XML 开始标签，例如 {@code <password>}、{@code <db:secret>}、{@code <property name="password">}。
     * 不用一个大正则匹配整个元素，避免长文本上正则递归导致栈溢出。
     */
    private static final Pattern XML_OPEN_TAG = Pattern.compile(
            "<((?:[A-Za-z_][\\w.-]*:)?([A-Za-z_][\\w.-]*))(\\s[^<>]*)?>");
    /** 从某个位置开始的 XML 结束标签。 */
    private static final Pattern XML_CLOSE_TAG = Pattern.compile("</([A-Za-z_][\\w.:-]*)\\s*>");
    private static final String CDATA_OPEN = "<![CDATA[";
    private static final String CDATA_CLOSE = "]]>";
    /** 一个 XML 开始标签。 */
    private static final Pattern XML_TAG = Pattern.compile("<[A-Za-z_][^<>]*>");
    /** 标签里给出键名的属性：{@code name="password"}、{@code key="api.token"}。 */
    private static final Pattern XML_NAME_ATTRIBUTE = Pattern.compile(
            "\\b(?:name|key)\\s*=\\s*([\"'])([^\"']{1,128})\\1");
    /** 同一标签里的取值属性：{@code value="…"}。 */
    private static final Pattern XML_VALUE_ATTRIBUTE = Pattern.compile("(\\bvalue\\s*=\\s*)([\"'])([^\"']*)\\2");

    /** YAML 块标量的开头：{@code password: |}、{@code "db.password": >-}、{@code - token: |2}，后面可跟注释。 */
    private static final Pattern YAML_BLOCK_HEADER = Pattern.compile(
            "^([ \\t]*(?:-[ \\t]+)*)(?:\"(" + KEY_NAME + ")\"|'(" + KEY_NAME + ")'|(" + KEY_NAME + "))"
                    + "[ \\t]*:[ \\t]*[|>](?:[+-]?[1-9]?|[1-9][+-]?)[ \\t]*(?:#.*)?$");

    /** Gradle Groovy 里用空格（或括号）隔开的字符串参数：{@code password '…'}、{@code password("…")}。 */
    private static final Pattern GRADLE_SPACE_ARGUMENT = Pattern.compile(
            "(?m)(?:^|[;{}])[ \t]*(" + KEY_NAME + ")([ \\t]+\\(?[ \\t]*|[ \\t]*\\([ \\t]*)"
                    + "(?:\"((?:\\\\.|[^\"\\\\\r\\n])*)\"|'((?:\\\\.|[^'\\\\\r\\n])*)')");

    /**
     * 先遮盖 XML 写法里的敏感值，再按 {@link #mask} 处理。用于附带的 XML 配置片段；{@link #mask} 本身不变。
     * 只遮盖敏感键名（与键值赋值相同的判断）下的字面量，{@code ${…}} 占位符和数字保持原样。
     * 元素名本身是敏感键名，或开始标签里的 {@code name}/{@code key} 属性是敏感键名时，元素文本（含 CDATA）会被遮盖；
     * 同一标签里 {@code value="…"} 的取值也会遮盖。
     */
    public static String maskXml(String content) {
        if (content == null || content.isEmpty()) return content;
        return mask(maskXmlValues(content));
    }

    /**
     * 附带的配置文件片段（XML、YAML、properties、Gradle、TOML、JSON）的脱敏：在 {@link #maskXml} 的基础上，
     * 另外遮盖 YAML {@code |}/{@code >} 块标量里的多行值，以及 Gradle Groovy 用空格隔开的字符串参数。
     * 这两条规则只用于配置片段，不进入 {@link #mask}，Java 代码的遮盖结果不变。
     */
    public static String maskConfig(String content) {
        if (content == null || content.isEmpty()) return content;
        String result = maskXmlValues(content);
        result = maskYamlBlockScalars(result);
        result = maskGradleSpaceArguments(result);
        List<Integer> indicatorLines = new ArrayList<>();
        List<String> indicators = new ArrayList<>();
        result = protectYamlBlockIndicators(result, indicatorLines, indicators);
        return restoreYamlBlockIndicators(mask(result), indicatorLines, indicators);
    }

    /** C/C++ 宏定义的字符串值：{@code #define DB_PASSWORD "…"}。 */
    private static final Pattern C_DEFINE_STRING = Pattern.compile(
            "(?m)^([ \\t]*#[ \\t]*define[ \\t]+(" + KEY_NAME + ")[ \\t]+)"
                    + "\"((?:\\\\.|[^\"\\\\\r\n])*)\"");

    /**
     * 附带的 Go、C、C++ 代码片段的脱敏：先遮盖 C/C++ {@code #define} 里敏感名称下的字符串值，再按 {@link #mask} 处理
     * （Go 的 {@code :=} 由 {@link #mask} 的分隔符覆盖）。
     */
    public static String maskSourceCode(String content) {
        if (content == null || content.isEmpty()) return content;
        if (content.indexOf('#') < 0) return mask(content);
        Matcher define = C_DEFINE_STRING.matcher(content);
        if (!define.find()) return mask(content);
        StringBuilder result = new StringBuilder(content.length());
        do {
            if (!isSensitiveKey(define.group(2)) || !looksLikeLiteralSecret(define.group(3))) {
                define.appendReplacement(result, Matcher.quoteReplacement(define.group()));
            } else {
                define.appendReplacement(result, Matcher.quoteReplacement(define.group(1) + "\"" + MASK + "\""));
            }
        } while (define.find());
        define.appendTail(result);
        return mask(result.toString());
    }

    private static String maskXmlValues(String content) {
        Matcher open = XML_OPEN_TAG.matcher(content);
        StringBuilder elements = new StringBuilder(content.length());
        int copied = 0;
        int from = 0;
        while (from < content.length() && open.find(from)) {
            int bodyStart = open.end();
            int closeStart = closingTagStart(content, open.group(1), bodyStart);
            if (closeStart < 0) {
                from = bodyStart;
                continue;
            }
            String body = content.substring(bodyStart, closeStart);
            boolean sensitive = isSensitiveKey(open.group(2)) || hasSensitiveNameAttribute(open.group(3));
            String maskedBody = sensitive ? maskXmlBody(body) : body;
            elements.append(content, copied, bodyStart).append(maskedBody);
            copied = closeStart;
            // Continue after this element, so nested elements are not looked at separately.
            from = content.indexOf('>', closeStart) + 1;
            if (from == 0) break;
        }
        elements.append(content, copied, content.length());
        Matcher tag = XML_TAG.matcher(elements.toString());
        StringBuffer tags = new StringBuffer(elements.length());
        while (tag.find()) {
            String text = tag.group();
            if (hasSensitiveNameAttribute(text)) {
                Matcher value = XML_VALUE_ATTRIBUTE.matcher(text);
                if (value.find() && looksLikeLiteralSecret(value.group(3))) {
                    text = text.substring(0, value.start()) + value.group(1) + value.group(2) + MASK + value.group(2)
                            + text.substring(value.end());
                }
            }
            tag.appendReplacement(tags, Matcher.quoteReplacement(text));
        }
        tag.appendTail(tags);
        return tags.toString();
    }

    /**
     * Start of {@code </name>} that closes the element whose body starts at {@code bodyStart}, or -1 when the body
     * holds a nested element or the element is not closed within the scanned range.
     */
    private static int closingTagStart(String content, String name, int bodyStart) {
        int limit = Math.min(content.length(), bodyStart + MAX_XML_BODY_SCAN);
        int i = bodyStart;
        while (i < limit) {
            int lt = content.indexOf('<', i);
            if (lt < 0 || lt >= limit) return -1;
            if (content.startsWith(CDATA_OPEN, lt)) {
                int close = content.indexOf(CDATA_CLOSE, lt + CDATA_OPEN.length());
                if (close < 0) return -1;
                i = close + CDATA_CLOSE.length();
                continue;
            }
            Matcher close = XML_CLOSE_TAG.matcher(content).region(lt, content.length());
            if (close.lookingAt() && close.group(1).equals(name)) return lt;
            return -1;
        }
        return -1;
    }

    private static final int MAX_XML_BODY_SCAN = 4_000;

    private static boolean hasSensitiveNameAttribute(@Nullable String attributes) {
        if (attributes == null) return false;
        Matcher name = XML_NAME_ATTRIBUTE.matcher(attributes);
        return name.find() && isSensitiveKey(name.group(2));
    }

    /** Masks literal text and CDATA sections of an element's body; {@code ${…}} placeholders stay. */
    private static String maskXmlBody(String body) {
        StringBuilder out = new StringBuilder(body.length());
        int index = 0;
        while (index < body.length()) {
            int open = body.indexOf(CDATA_OPEN, index);
            if (open < 0) {
                out.append(maskXmlText(body.substring(index)));
                break;
            }
            out.append(maskXmlText(body.substring(index, open)));
            int close = body.indexOf(CDATA_CLOSE, open + CDATA_OPEN.length());
            if (close < 0) {
                out.append(maskXmlText(body.substring(open)));
                break;
            }
            String inner = body.substring(open + CDATA_OPEN.length(), close);
            out.append(CDATA_OPEN).append(looksLikeLiteralSecret(inner) ? MASK : inner).append(CDATA_CLOSE);
            index = close + CDATA_CLOSE.length();
        }
        return out.toString();
    }

    /** Masks a text run as a whole, keeping the whitespace around it. */
    private static String maskXmlText(String text) {
        if (!looksLikeLiteralSecret(text)) return text;
        int start = 0;
        int end = text.length();
        while (start < end && Character.isWhitespace(text.charAt(start))) start++;
        while (end > start && Character.isWhitespace(text.charAt(end - 1))) end--;
        return text.substring(0, start) + MASK + text.substring(end);
    }

    /** Placeholder that {@link #looksLikeLiteralSecret} leaves unchanged, used to hide a block indicator from {@link #mask}. */
    private static final String YAML_BLOCK_INDICATOR_HOLD = "${}";

    private static final Pattern YAML_BLOCK_INDICATOR = Pattern.compile(
            "^([ \\t]*(?:-[ \\t]+)*(?:\"(?:" + KEY_NAME + ")\"|'(?:" + KEY_NAME + ")'|(?:" + KEY_NAME + "))"
                    + "[ \\t]*:[ \\t]*)([|>](?:[+-]?[1-9]?|[1-9][+-]?))");

    /**
     * {@link #mask} treats {@code |} and {@code >} as unquoted values. Those characters are YAML block
     * syntax, not secrets, so hide them until the generic mask has run.
     */
    private static String protectYamlBlockIndicators(
            String input, List<Integer> indicatorLines, List<String> indicators) {
        String[] lines = input.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String bare = stripCarriageReturn(line);
            if (!YAML_BLOCK_HEADER.matcher(bare).matches()) continue;
            Matcher indicator = YAML_BLOCK_INDICATOR.matcher(bare);
            if (!indicator.find()) continue;
            indicatorLines.add(i);
            indicators.add(indicator.group(2));
            lines[i] = indicator.group(1) + YAML_BLOCK_INDICATOR_HOLD + bare.substring(indicator.end())
                    + line.substring(bare.length());
        }
        return String.join("\n", lines);
    }

    private static String restoreYamlBlockIndicators(
            String input, List<Integer> indicatorLines, List<String> indicators) {
        if (indicators.isEmpty()) return input;
        String[] lines = input.split("\n", -1);
        for (int n = 0; n < indicators.size(); n++) {
            int i = indicatorLines.get(n);
            if (i >= lines.length) continue;
            int at = lines[i].indexOf(YAML_BLOCK_INDICATOR_HOLD);
            if (at < 0) continue;
            lines[i] = lines[i].substring(0, at) + indicators.get(n)
                    + lines[i].substring(at + YAML_BLOCK_INDICATOR_HOLD.length());
        }
        return String.join("\n", lines);
    }

    /**
     * YAML {@code password: |} / {@code password: >}: masks each non-blank, more-indented line of the block.
     * Runs before {@link #mask}, which would otherwise turn the {@code |} or {@code >} itself into {@code ***}.
     */
    private static String maskYamlBlockScalars(String input) {
        String[] lines = input.split("\\n", -1);
        for (int i = 0; i < lines.length; i++) {
            Matcher header = YAML_BLOCK_HEADER.matcher(stripCarriageReturn(lines[i]));
            if (!header.find()) continue;
            String key = firstPresent(header.group(2), header.group(3), header.group(4));
            if (!isSensitiveKey(key)) continue;
            int keyIndent = indentOf(stripCarriageReturn(lines[i]));
            for (int j = i + 1; j < lines.length; j++) {
                String line = lines[j];
                String bare = stripCarriageReturn(line);
                if (bare.isBlank()) continue;
                if (indentOf(bare) <= keyIndent) break;
                if (!looksLikeLiteralSecret(bare)) continue;
                int indent = indentOf(bare);
                int end = bare.length();
                while (end > indent && Character.isWhitespace(bare.charAt(end - 1))) end--;
                lines[j] = bare.substring(0, indent) + MASK + bare.substring(end) + line.substring(bare.length());
            }
        }
        return String.join("\n", lines);
    }

    private static String maskGradleSpaceArguments(String input) {
        if (input.indexOf('\'') < 0 && input.indexOf('"') < 0) return input;
        Matcher matcher = GRADLE_SPACE_ARGUMENT.matcher(input);
        if (!matcher.find()) return input;
        StringBuilder result = new StringBuilder(input.length());
        do {
            String value = firstPresent(matcher.group(3), matcher.group(4));
            if (!isSensitiveKey(matcher.group(1)) || !looksLikeLiteralSecret(value)) {
                matcher.appendReplacement(result, Matcher.quoteReplacement(matcher.group()));
                continue;
            }
            String quote = matcher.group(3) != null ? "\"" : "'";
            int quoteStart = (matcher.group(3) != null ? matcher.start(3) : matcher.start(4)) - matcher.start();
            matcher.appendReplacement(result,
                    Matcher.quoteReplacement(matcher.group().substring(0, quoteStart) + MASK + quote));
        } while (matcher.find());
        matcher.appendTail(result);
        return result.toString();
    }

    /** 取值后面紧跟 {@code (} 时是函数调用，例如 {@code apiKey := os.Getenv("KEY")}，不是字面量，不遮盖。 */
    private static boolean followedByCall(String input, int end) {
        int i = end;
        while (i < input.length() && (input.charAt(i) == ' ' || input.charAt(i) == '\t')) i++;
        return i < input.length() && input.charAt(i) == '(';
    }

    private static String stripCarriageReturn(String line) {
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
    }

    private static int indentOf(String line) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
        return i;
    }

    private static String maskQuotedAssignments(String input) {
        if ((input.indexOf(':') < 0 && input.indexOf('=') < 0)
                || (input.indexOf('"') < 0 && input.indexOf('\'') < 0 && input.indexOf('`') < 0)) {
            return input;
        }
        Matcher matcher = QUOTED_ASSIGNMENT.matcher(input);
        if (!matcher.find()) return input;
        StringBuilder result = new StringBuilder(input.length());
        do {
            String value = firstPresent(
                    matcher.group(3), matcher.group(4), matcher.group(5));
            if (!isSensitiveKey(matcher.group(2)) || !looksLikeLiteralSecret(value)) {
                matcher.appendReplacement(result, Matcher.quoteReplacement(matcher.group()));
                continue;
            }
            String quote = matcher.group(3) != null
                    ? "\""
                    : matcher.group(4) != null ? "'" : "`";
            matcher.appendReplacement(
                    result,
                    Matcher.quoteReplacement(matcher.group(1) + quote + MASK + quote));
        } while (matcher.find());
        matcher.appendTail(result);
        return result.toString();
    }

    private static String maskQuotedKeyArguments(String input) {
        if (input.indexOf(',') < 0 || (input.indexOf('"') < 0 && input.indexOf('\'') < 0)) {
            return input;
        }
        Matcher matcher = QUOTED_KEY_ARGUMENT.matcher(input);
        if (!matcher.find()) return input;
        StringBuilder result = new StringBuilder(input.length());
        do {
            String value = firstPresent(matcher.group(3), matcher.group(4));
            if (!isSensitiveKey(matcher.group(2)) || !looksLikeLiteralSecret(value)) {
                matcher.appendReplacement(result, Matcher.quoteReplacement(matcher.group()));
                continue;
            }
            String quote = matcher.group(3) != null ? "\"" : "'";
            matcher.appendReplacement(
                    result,
                    Matcher.quoteReplacement(matcher.group(1) + quote + MASK + quote));
        } while (matcher.find());
        matcher.appendTail(result);
        return result.toString();
    }

    private static String maskUnquotedAssignments(String input) {
        if (input.indexOf(':') < 0 && input.indexOf('=') < 0) return input;
        Matcher matcher = UNQUOTED_ASSIGNMENT.matcher(input);
        if (!matcher.find()) return input;
        StringBuilder result = new StringBuilder(input.length());
        do {
            String value = matcher.group(3);
            if (!isSensitiveKey(matcher.group(2)) || !looksLikeLiteralSecret(value)
                    || followedByCall(input, matcher.end())) {
                matcher.appendReplacement(result, Matcher.quoteReplacement(matcher.group()));
                continue;
            }
            matcher.appendReplacement(
                    result,
                    Matcher.quoteReplacement(matcher.group(1) + MASK));
        } while (matcher.find());
        matcher.appendTail(result);
        return result.toString();
    }

    private static String maskQueryParameters(String input) {
        if (input.indexOf('=') < 0 || (input.indexOf('?') < 0 && input.indexOf('&') < 0)) {
            return input;
        }
        Matcher matcher = QUERY_PARAMETER.matcher(input);
        if (!matcher.find()) return input;
        StringBuilder result = new StringBuilder(input.length());
        do {
            if (!isSensitiveKey(matcher.group(2))
                    || !looksLikeLiteralSecret(matcher.group(3))) {
                matcher.appendReplacement(result, Matcher.quoteReplacement(matcher.group()));
                continue;
            }
            matcher.appendReplacement(
                    result,
                    Matcher.quoteReplacement(matcher.group(1) + MASK));
        } while (matcher.find());
        matcher.appendTail(result);
        return result.toString();
    }

    private static String firstPresent(String... values) {
        for (String value : values) {
            if (value != null) return value;
        }
        return "";
    }

    private static boolean isSensitiveKey(String key) {
        if (key == null || key.isBlank()) return false;
        String normalized = KEY_SEPARATORS.matcher(key).replaceAll("")
                .toLowerCase(Locale.ROOT);
        return normalized.endsWith("password")
                || normalized.endsWith("passwd")
                || normalized.endsWith("pwd")
                || normalized.endsWith("secret")
                || normalized.endsWith("secrets")
                || normalized.endsWith("token")
                || normalized.endsWith("apikey")
                || normalized.endsWith("accesskey")
                || normalized.endsWith("privatekey")
                || normalized.endsWith("secretkey")
                || normalized.endsWith("signingkey")
                || normalized.endsWith("encryptionkey")
                || normalized.endsWith("credential")
                || normalized.endsWith("credentials")
                || normalized.endsWith("authorization");
    }

    private static boolean looksLikeLiteralSecret(String value) {
        if (value == null || value.isBlank()) return false;
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (NON_SECRET_LITERALS.contains(normalized)
                || NUMBER_LITERAL.matcher(normalized).matches()
                || normalized.startsWith("${")
                || normalized.startsWith("{{")) {
            return false;
        }
        return true;
    }
}
