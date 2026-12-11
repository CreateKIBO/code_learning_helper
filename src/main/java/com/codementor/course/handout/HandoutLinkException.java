package com.codementor.course.handout;

/** A Feishu link that could not be read; {@link #kind()} lets the UI offer the right way out. */
public final class HandoutLinkException extends HandoutException {
    public enum Kind {
        INVALID("请粘贴飞书文档的分享链接（https://…feishu.cn/docx/…、/wiki/… 或 /docs/…）。"),
        NOT_ALLOWED("只支持 feishu.cn、larksuite.com、larkoffice.com 上的飞书文档链接。"),
        UNSUPPORTED_TYPE("暂不支持读取飞书表格、多维表格、思维笔记等，请导出或复制文字。"),
        LOGIN("这个飞书链接需要登录才能查看。CodeMentor 不会登录飞书，也不保存账号或 Cookie。"
                + "请在飞书中把文档「导出为 Word（.docx）」或 PDF 后导入，或复制正文后粘贴。"),
        NO_PERMISSION("这个飞书文档没有对「获得链接的人」公开。请让作者开启公开阅读，或导出 .docx / PDF 后导入，或复制粘贴。"),
        NOT_FOUND("这个飞书文档不存在或已被删除。请确认链接，或导出 .docx / PDF 后导入。"),
        SHELL("飞书页面需要浏览器脚本才能显示正文，无法直接读取。请导出 .docx / PDF 后导入，或复制正文后粘贴。"
                + "（也可以导出 Markdown。）"),
        TIMEOUT("连接飞书超时，请检查网络后重试，或导出 .docx / PDF 后导入。"),
        TOO_LARGE("飞书页面内容过大（超过 5 MB），请导出后拆分导入。"),
        REDIRECTS("飞书链接跳转异常（跳转过多或跳到了不受信任的地址），已停止。请导出 .docx / PDF 后导入，或复制粘贴。"),
        NOT_HTML("这个链接返回的不是网页，无法读取。请导出 .docx / PDF 后导入，或复制粘贴。"),
        NETWORK("无法连接飞书，请检查网络后重试，或导出 .docx / PDF 后导入，或复制正文后粘贴。");

        final String message;

        Kind(String message) {
            this.message = message;
        }
    }

    private final Kind kind;

    public HandoutLinkException(Kind kind) {
        super(kind.message);
        this.kind = kind;
    }

    public HandoutLinkException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }

    /** The fallback buttons make sense: the learner should export or paste instead of retrying the link. */
    public boolean suggestsFallback() {
        return kind != Kind.INVALID;
    }
}
