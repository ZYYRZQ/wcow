package com.wcow.platform.common.mail;

import java.util.List;

/**
 * 邮件内容载体。
 *
 * @param to 收件人，必填，最多 50 个
 * @param cc 抄送，可空
 * @param bcc 密送，可空
 * @param subject 主题，必填，最多 200 个字符且禁止换行
 * @param text 正文，必填，最多 1 MiB
 * @param html 正文是否为 HTML
 */
public record MailMessage(
    List<String> to,
    List<String> cc,
    List<String> bcc,
    String subject,
    String text,
    boolean html) {}
