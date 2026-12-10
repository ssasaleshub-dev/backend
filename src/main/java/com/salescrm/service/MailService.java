package com.salescrm.service;

import com.salescrm.domain.User;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import reactor.core.publisher.Mono;
import tech.jhipster.config.JHipsterProperties;

/**
 * Service for sending emails asynchronously.
 */
@Service
public class MailService {

    private static final Logger LOG = LoggerFactory.getLogger(MailService.class);

    private static final String USER = "user";

    private static final String BASE_URL = "baseUrl";

    private final JHipsterProperties jHipsterProperties;

    private final JavaMailSender javaMailSender;

    private final MessageSource messageSource;

    private final SpringTemplateEngine templateEngine;

    public MailService(
        JHipsterProperties jHipsterProperties,
        JavaMailSender javaMailSender,
        MessageSource messageSource,
        SpringTemplateEngine templateEngine
    ) {
        this.jHipsterProperties = jHipsterProperties;
        this.javaMailSender = javaMailSender;
        this.messageSource = messageSource;
        this.templateEngine = templateEngine;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationLogService notificationLogService;

    private void logEmail(String to, String subject, String content, String status, String detail) {
        if (notificationLogService == null) return;
        // Account emails carry one-time codes; hide any that sit outside the usual code box
        String text = content == null ? null : NotificationLogService.readableText(content).replaceAll("\\b\\d{6}\\b", "[hidden]");
        notificationLogService.record(NotificationLogService.EMAIL, "ACCOUNT_EMAIL", to, subject, text, status, detail, null, null);
    }

    public void sendEmail(String to, String subject, String content, boolean isMultipart, boolean isHtml) {
        Mono.defer(() -> {
            sendEmailSync(to, subject, content, isMultipart, isHtml);
            return Mono.empty();
        }).subscribe();
    }

    private void sendEmailSync(String to, String subject, String content, boolean isMultipart, boolean isHtml) {
        LOG.debug(
            "Send email[multipart '{}' and html '{}'] to '{}' with subject '{}' and content={}",
            isMultipart,
            isHtml,
            to,
            subject,
            content
        );

        // Prepare message using a Spring helper
        MimeMessage mimeMessage = javaMailSender.createMimeMessage();
        try {
            boolean hasCidLogo = content != null && content.contains("cid:brandLogo");
            MimeMessageHelper message = new MimeMessageHelper(
                mimeMessage,
                hasCidLogo ? MimeMessageHelper.MULTIPART_MODE_MIXED_RELATED : (isMultipart ? MimeMessageHelper.MULTIPART_MODE_MIXED : MimeMessageHelper.MULTIPART_MODE_NO),
                StandardCharsets.UTF_8.name()
            );
            message.setTo(to);
            try {
                message.setFrom(new jakarta.mail.internet.InternetAddress(jHipsterProperties.getMail().getFrom(), "SSA Saleshub"));
            } catch (Exception ex) {
                message.setFrom(jHipsterProperties.getMail().getFrom());
            }
            message.setSubject(subject);
            message.setText(content, isHtml);

            // Transactional Anti-Spam headers
            mimeMessage.addHeader("Auto-Submitted", "auto-generated");
            mimeMessage.addHeader("X-Auto-Response-Suppress", "All");
            mimeMessage.addHeader("Precedence", "bulk");

            if (hasCidLogo) {
                org.springframework.core.io.Resource logoRes = new org.springframework.core.io.ClassPathResource("static/brand-logo.jpg");
                if (logoRes.exists()) {
                    message.addInline("brandLogo", logoRes, "image/jpeg");
                }
            }

            javaMailSender.send(mimeMessage);
            LOG.debug("Sent email to User '{}'", to);
            logEmail(to, subject, content, NotificationLogService.SENT, null);
        } catch (MailException | MessagingException e) {
            LOG.warn("Email could not be sent to user '{}'", to, e);
            logEmail(to, subject, content, NotificationLogService.FAILED, e.getMessage());
        }
    }

    public void sendEmailFromTemplate(User user, String templateName, String titleKey) {
        Mono.defer(() -> {
            sendEmailFromTemplateSync(user, templateName, titleKey);
            return Mono.empty();
        }).subscribe();
    }

    private void sendEmailFromTemplateSync(User user, String templateName, String titleKey) {
        if (user.getEmail() == null) {
            LOG.debug("Email doesn't exist for user '{}'", user.getLogin());
            return;
        }
        Locale locale = Locale.forLanguageTag(user.getLangKey());
        Context context = new Context(locale);
        context.setVariable(USER, user);
        context.setVariable(BASE_URL, jHipsterProperties.getMail().getBaseUrl());
        String content = templateEngine.process(templateName, context);
        String subject = messageSource.getMessage(titleKey, null, locale);
        sendEmailSync(user.getEmail(), subject, content, false, true);
    }

    public void sendActivationEmail(User user) {
        LOG.debug("Sending activation email to '{}'", user.getEmail());
        sendEmailFromTemplate(user, "mail/activationEmail", "email.activation.title");
    }

    public void sendCreationEmail(User user) {
        LOG.debug("Sending creation email to '{}'", user.getEmail());
        sendEmailFromTemplate(user, "mail/creationEmail", "email.activation.title");
    }

    public void sendPasswordResetMail(User user) {
        LOG.debug("Sending password reset email to '{}'", user.getEmail());
        sendEmailFromTemplate(user, "mail/passwordResetEmail", "email.reset.title");
    }
}
