package com.codementor.context;

import com.codementor.lang.CFunctions;
import com.codementor.lang.CodeSourceLanguage;
import com.codementor.lang.FunctionSpan;
import com.codementor.lang.GoFunctions;
import com.codementor.lang.PythonFunctions;
import com.codementor.lang.PythonSourceLanguage;
import com.codementor.lang.SourceLanguages;
import com.codementor.model.PrivacyFilter;
import com.codementor.review.ReviewContext;
import com.codementor.review.ReviewMode;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * Mentor context for Python, Go, C and C++. Reads the document text and the existing function scanners only:
 * no Java PSI type is referenced, so this class can load when the Java plugin is absent.
 */
public final class TextContextExtractor {
    private static final int MAX_IMPORT_LINES = 40;
    private static final int MAX_IMPORT_CHARS = 2_000;

    private TextContextExtractor() {}

    /**
     * {@code null} when the file is not Python, Go, C or C++, or when there is no selection and the caret is
     * outside every function.
     */
    public static @Nullable ReviewContext extract(Project project, ContextTarget target, PsiFile psiFile) {
        if (project == null || target == null || psiFile == null) return null;
        String language = languageOf(psiFile);
        if (language == null) return null;
        ProjectFilePath.Result path = ProjectFilePath.resolve(project, psiFile);
        Document document = target.document();
        return extractText(
                path.relativePath(),
                path.insideProject(),
                language,
                document.getText(),
                target.selectionStart(),
                target.selectionEnd(),
                target.effectiveOffset(),
                target.hasSelection(),
                document.getModificationStamp());
    }

    /**
     * Text-only extraction used by tests and by {@link #extract}. Selection wins when it is non-blank;
     * otherwise the function around {@code caret} is required.
     */
    public static @Nullable ReviewContext extractText(
            String relativePath,
            boolean insideProject,
            String language,
            String text,
            int selectionStart,
            int selectionEnd,
            int caret,
            boolean hasSelection,
            long documentStamp) {
        if (language == null || language.isBlank() || text == null) return null;
        String path = relativePath == null || relativePath.isBlank() ? "unknown" : relativePath;

        boolean selected = hasSelection
                && selectionStart >= 0
                && selectionEnd <= text.length()
                && selectionEnd > selectionStart;
        String selectedText = selected ? text.substring(selectionStart, selectionEnd) : "";
        selected = !selectedText.isBlank();

        String rawCode;
        String targetName;
        String targetIdentity;
        int methodStart = -1;
        int methodEnd = -1;
        if (selected) {
            rawCode = selectedText;
            targetName = "选中代码";
            targetIdentity = "";
        } else {
            FunctionTarget function = functionAt(language, text, caret);
            if (function == null || function.code().isBlank()) return null;
            rawCode = function.code();
            targetName = function.qualifiedName();
            targetIdentity = identity(language, text, function);
            methodStart = function.startOffset();
            methodEnd = function.endOffset();
        }

        String maskedCode = PrivacyFilter.maskSourceCode(rawCode);
        String imports = PrivacyFilter.maskSourceCode(importSummary(language, text));
        ModelContextBuilder.Result bounded = ModelContextBuilder.build(new ModelContextBuilder.Input(
                "// 文件：" + path + "（" + language + "）",
                imports,
                "",
                List.of(),
                targetName,
                maskedCode,
                List.of(),
                List.of(language)));

        return new ReviewContext(
                path,
                targetName,
                maskedCode,
                bounded.text(),
                bounded.truncated(),
                documentStamp,
                fingerprint(maskedCode),
                methodStart,
                methodEnd,
                null,
                "",
                ReviewMode.REVIEW,
                List.of(language),
                List.of(),
                insideProject)
                .withTargetIdentity(targetIdentity)
                .withSourceLanguage(language);
    }

    static @Nullable String languageOf(PsiFile file) {
        VirtualFile virtualFile = file.getVirtualFile();
        String name = virtualFile != null ? virtualFile.getName() : file.getName();
        if (PythonSourceLanguage.isPythonFileName(name)) return SourceLanguages.PYTHON;
        String kind = CodeSourceLanguage.languageOf(name);
        if (kind == null) return null;
        if ("C/C++".equals(kind)) return CodeSourceLanguage.headerLanguage(file.getText());
        return kind;
    }

    private static @Nullable FunctionTarget functionAt(String language, String text, int caret) {
        int offset = Math.max(0, Math.min(caret, text.length()));
        if (SourceLanguages.PYTHON.equals(language)) {
            PythonFunctions.Function function = PythonFunctions.enclosing(text, offset);
            if (function == null) return null;
            return new FunctionTarget(
                    function.qualifiedName(),
                    function.startOffset(),
                    function.endOffset(),
                    text.substring(function.startOffset(), function.endOffset()));
        }
        FunctionSpan span = SourceLanguages.GO.equals(language)
                ? GoFunctions.enclosing(text, offset)
                : CFunctions.enclosing(text, offset);
        if (span == null) return null;
        return new FunctionTarget(
                span.qualifiedName(),
                span.startOffset(),
                span.endOffset(),
                text.substring(span.startOffset(), span.endOffset()));
    }

    /**
     * Language, qualified name, and the same-name occurrence index in this file. Parameter lists, return types,
     * Python decorators and the function body can change without changing the identity. Two functions that share
     * a qualified name stay distinct because they occupy different source-order slots.
     */
    static String identity(String language, String text, FunctionTarget function) {
        return language + ":" + function.qualifiedName() + ":" + occurrenceIndex(language, text, function);
    }

    private static int occurrenceIndex(String language, String text, FunctionTarget function) {
        int index = 0;
        if (SourceLanguages.PYTHON.equals(language)) {
            for (PythonFunctions.Function candidate : PythonFunctions.functions(text)) {
                if (!function.qualifiedName().equals(candidate.qualifiedName())) continue;
                if (candidate.startOffset() == function.startOffset()) return index;
                index++;
            }
            return 0;
        }
        List<FunctionSpan> spans = SourceLanguages.GO.equals(language)
                ? GoFunctions.functions(text)
                : CFunctions.functions(text);
        for (FunctionSpan candidate : spans) {
            if (!function.qualifiedName().equals(candidate.qualifiedName())) continue;
            if (candidate.startOffset() == function.startOffset()) return index;
            index++;
        }
        return 0;
    }

    static String importSummary(String language, String text) {
        String[] lines = text.split("\\R", -1);
        List<String> kept = new ArrayList<>();
        int chars = 0;
        boolean inGoImport = false;
        for (String line : lines) {
            String trimmed = line.strip();
            boolean take = false;
            if (SourceLanguages.PYTHON.equals(language)) {
                take = trimmed.startsWith("import ") || trimmed.startsWith("from ");
            } else if (SourceLanguages.GO.equals(language)) {
                if (trimmed.startsWith("import (")) {
                    inGoImport = true;
                    take = true;
                } else if (inGoImport) {
                    take = true;
                    if (trimmed.startsWith(")")) inGoImport = false;
                } else {
                    take = trimmed.startsWith("import ");
                }
            } else {
                take = trimmed.startsWith("#include") || trimmed.startsWith("using ");
            }
            if (!take || trimmed.isEmpty()) continue;
            if (kept.size() >= MAX_IMPORT_LINES || chars + trimmed.length() > MAX_IMPORT_CHARS) break;
            kept.add(trimmed);
            chars += trimmed.length() + 1;
        }
        return kept.isEmpty() ? "" : String.join("\n", kept);
    }

    private static String fingerprint(String code) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(code.getBytes(StandardCharsets.UTF_8));
            StringBuilder value = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                value.append(String.format("%02x", digest[i]));
            }
            return value.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", e);
        }
    }

    record FunctionTarget(String qualifiedName, int startOffset, int endOffset, String code) {}
}
