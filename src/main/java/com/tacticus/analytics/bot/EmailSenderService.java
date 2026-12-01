package com.tacticus.analytics.bot;

import jakarta.activation.DataHandler;
import jakarta.mail.Authenticator;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.PasswordAuthentication;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;

import java.util.List;
import java.util.Properties;

public class EmailSenderService {

    public record Attachment(String fileName, byte[] content, String mimeType) {
    }

    private final BotConfig config;
    private final Session mailSession;

    public EmailSenderService(BotConfig config) {
        this.config = config;
        Properties props = new Properties();
        props.put("mail.smtp.host", config.smtpHost());
        props.put("mail.smtp.port", String.valueOf(config.smtpPort()));
        props.put("mail.smtp.auth", String.valueOf(config.smtpAuth()));
        props.put("mail.smtp.connectiontimeout", "15000");
        props.put("mail.smtp.timeout", "30000");
        props.put("mail.smtp.writetimeout", "30000");

        if (config.smtpStartTls()) {
            props.put("mail.smtp.starttls.enable", "true");
        }
        if (config.smtpSsl()) {
            props.put("mail.smtp.ssl.enable", "true");
        }

        if (config.smtpAuth()) {
            this.mailSession = Session.getInstance(props, new Authenticator() {
                @Override
                protected PasswordAuthentication getPasswordAuthentication() {
                    return new PasswordAuthentication(config.smtpUsername(), config.smtpPassword());
                }
            });
        } else {
            this.mailSession = Session.getInstance(props);
        }
    }

    public void sendReport(String toEmail, String subject, String body, List<Attachment> attachments)
            throws MessagingException {
        MimeMessage message = new MimeMessage(mailSession);
        message.setFrom(new InternetAddress(config.smtpFrom()));
        message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(toEmail, false));
        message.setSubject(subject, "UTF-8");

        Multipart multipart = new MimeMultipart();

        MimeBodyPart textPart = new MimeBodyPart();
        textPart.setText(body, "UTF-8");
        multipart.addBodyPart(textPart);

        for (Attachment attachment : attachments) {
            MimeBodyPart filePart = new MimeBodyPart();
            ByteArrayDataSource dataSource = new ByteArrayDataSource(attachment.content(), attachment.mimeType());
            filePart.setDataHandler(new DataHandler(dataSource));
            filePart.setFileName(attachment.fileName());
            multipart.addBodyPart(filePart);
        }

        message.setContent(multipart);
        Transport.send(message);
    }
}