package com.codementor.lang;

import com.intellij.psi.PsiFile;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * The source languages available in the running IDE. The plugin depends only on the platform, so it installs in
 * PyCharm; Java comes from the optional {@code com.intellij.java} dependency and is used only when its classes can
 * be loaded (IntelliJ IDEA). Python is recognised from the file itself and needs no Python plugin.
 */
public final class SourceLanguages {
    /** The {@code fileKind} / {@code code_language} label of Python captures. */
    public static final String PYTHON = "Python";

    private static volatile List<SourceLanguage> available;

    private SourceLanguages() {}

    /**
     * {@code true} when the Java plugin's PSI is on this plugin's class path. Classes that use Java PSI
     * ({@link JavaSourceLanguage}, the code mentor, practice binding) must only be reached when this is true.
     */
    public static boolean javaAvailable() {
        return JavaProbe.AVAILABLE;
    }

    /** Java (only in an IDE with the Java plugin) first, then Python. */
    public static List<SourceLanguage> available() {
        List<SourceLanguage> languages = available;
        if (languages == null) {
            List<SourceLanguage> list = new ArrayList<>(2);
            if (javaAvailable()) list.add(JavaSourceLanguage.INSTANCE);
            list.add(PythonSourceLanguage.INSTANCE);
            languages = List.copyOf(list);
            available = languages;
        }
        return languages;
    }

    /** The language of {@code file}, or {@code null} when it is not source code attachable here. */
    public static @Nullable SourceLanguage of(@Nullable PsiFile file) {
        if (file == null) return null;
        for (SourceLanguage language : available()) {
            if (language.accepts(file)) return language;
        }
        return null;
    }

    /** Java, for practice binding and checking. Callers check {@link #javaAvailable()} first. */
    public static JavaSourceLanguage java() {
        if (!javaAvailable()) throw new IllegalArgumentException("绑定练习和检查练习只支持 Java 方法，需要在 IntelliJ IDEA 中使用。");
        return JavaSourceLanguage.INSTANCE;
    }

    /**
     * Whether {@code fileKind} names source code other than Java (sent as {@code code_context}); empty means Java and
     * any other label is a configuration file kind.
     */
    public static boolean isSourceKind(@Nullable String fileKind) {
        return fileKind != null && PYTHON.equalsIgnoreCase(fileKind.trim());
    }

    private static final class JavaProbe {
        static final boolean AVAILABLE = probe();

        private static boolean probe() {
            try {
                Class.forName("com.intellij.psi.PsiJavaFile", false, SourceLanguages.class.getClassLoader());
                return true;
            } catch (ClassNotFoundException | LinkageError missing) {
                return false;
            }
        }
    }
}
