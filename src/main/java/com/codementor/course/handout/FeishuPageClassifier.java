package com.codementor.course.handout;

import java.util.List;
import java.util.Locale;

/**
 * Decides what a fetched Feishu page is: a readable public document, or a sign-in page, a permission request,
 * a missing document or an empty shell that only fills in with scripts. Marker words are only trusted on short
 * pages, so a real document that merely mentions "没有权限" is not refused.
 */
final class FeishuPageClassifier {
    static final int MIN_VISIBLE_CHARS = 200;
    /** Above this, a page is a document whatever words it contains. */
    static final int MARKER_PAGE_LIMIT = 1_500;
    private static final List<String> LOGIN = List.of("登录", "扫码登录", "log in", "login", "sign in");
    private static final List<String> NO_PERMISSION = List.of("没有权限", "申请权限", "无权限", "无权访问", "暂无权限",
            "no permission", "request access", "don't have permission", "do not have access");
    private static final List<String> NOT_FOUND = List.of("文档已删除", "已被删除", "不存在", "已删除", "页面找不到",
            "not found", "has been deleted", "does not exist");

    enum Kind { PUBLIC, LOGIN, NO_PERMISSION, NOT_FOUND, SHELL, ERROR }

    private FeishuPageClassifier() {}

    static Kind classify(int status, HtmlTextParser.Page page) {
        if (status == 401) return Kind.LOGIN;
        if (status == 403) return Kind.NO_PERMISSION;
        if (status == 404 || status == 410) return Kind.NOT_FOUND;
        if (status < 200 || status >= 300) return Kind.ERROR;
        String text = (page.title() + "\n" + page.text()).toLowerCase(Locale.ROOT);
        if (page.visibleChars() < MARKER_PAGE_LIMIT) {
            if (page.hasPasswordField() || (page.hasForm() && contains(text, LOGIN))) return Kind.LOGIN;
            if (contains(text, NO_PERMISSION)) return Kind.NO_PERMISSION;
            if (contains(text, NOT_FOUND)) return Kind.NOT_FOUND;
        }
        if (page.visibleChars() < MIN_VISIBLE_CHARS) {
            if (page.visibleChars() < 40 && contains(text, LOGIN)) return Kind.LOGIN;
            return Kind.SHELL;
        }
        return Kind.PUBLIC;
    }

    private static boolean contains(String text, List<String> markers) {
        for (String marker : markers) if (text.contains(marker)) return true;
        return false;
    }

    static HandoutLinkException problem(Kind kind, int status) {
        return switch (kind) {
            case LOGIN -> new HandoutLinkException(HandoutLinkException.Kind.LOGIN);
            case NO_PERMISSION -> new HandoutLinkException(HandoutLinkException.Kind.NO_PERMISSION);
            case NOT_FOUND -> new HandoutLinkException(HandoutLinkException.Kind.NOT_FOUND);
            case SHELL -> new HandoutLinkException(HandoutLinkException.Kind.SHELL);
            case ERROR -> new HandoutLinkException(HandoutLinkException.Kind.NETWORK,
                    "飞书返回了错误（HTTP " + status + "）。请稍后重试，或导出 .docx / PDF 后导入，或复制正文后粘贴。");
            case PUBLIC -> throw new IllegalArgumentException("public page is not a problem");
        };
    }
}
