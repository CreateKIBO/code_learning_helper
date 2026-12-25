package com.codementor.course.handout;

import java.io.IOException;

/** A handout that cannot be imported; the message is shown to the learner as is. */
public class HandoutException extends IOException {
    public static final String OLD_FORMAT = "暂不支持旧版 .doc / .ppt。请在 Word 或 PowerPoint 中「另存为」.docx / .pptx 后再导入。";
    public static final String UNREADABLE = "无法读取这份讲义：文件已损坏或受密码保护。";
    public static final String ZIP_LIMIT = "讲义压缩包内容异常（解压后过大或条目过多），已停止解析。";
    public static final String UNSAFE_ENTRY = "讲义压缩包含有异常的文件路径，已停止解析。";
    public static final String XML_DECLARATION = "讲义文件含有不支持的 XML 声明，已停止解析。";
    public static final String EMPTY = "没有从这份讲义中识别出文字（可能只有图片），没有导入。";
    public static final String TOO_LONG = "讲义内容过长（超过 60 万字），请拆分后再导入。";
    public static final String UNSUPPORTED = "只支持 .md、.txt、.docx、.pptx、.pdf 讲义，也可以粘贴文字或输入公开网页链接（含飞书公开链接）。";
    public static final String SCANNED = "这份 PDF 几乎没有可提取的文字（可能是扫描件或图片），没有导入。请找带文字的版本，或复制文字后用「粘贴本集讲义」。";
    public static final String PDF_ENCRYPTED = "这份 PDF 设置了密码或权限保护，无法读取。请导出不加密的副本后再导入。";
    public static final String PDF_BROKEN = "无法读取这份 PDF：文件已损坏或不是有效的 PDF。";
    public static final String PDF_LIMIT = "PDF 内容异常（解压后过大或对象过多），已停止解析。";
    public static final String PDF_PAGES = "PDF 页数过多（超过 2000 页），请拆分后再导入。";
    public static final String PDF_FONT = "这份 PDF 使用的字体编码无法识别，提取出的文字大多无法辨认，没有导入。请导出 .docx 或另存一份 PDF 后再试，或复制文字后粘贴。";

    public HandoutException(String message) {
        super(message);
    }

    public HandoutException(String message, Throwable cause) {
        super(message, cause);
    }

    static HandoutException tooLarge(String limit) {
        return new HandoutException("讲义文件过大（超过 " + limit + "），请拆分后再导入。");
    }
}
