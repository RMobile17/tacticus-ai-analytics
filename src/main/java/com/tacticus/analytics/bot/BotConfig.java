package com.tacticus.analytics.bot;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;

public record BotConfig(
        String botToken,
        Set<Long> allowedChatIds,
        Set<Long> adminChatIds,
        String smtpHost,
        int smtpPort,
        String smtpUsername,
        String smtpPassword,
        String smtpFrom,
        boolean smtpAuth,
        boolean smtpStartTls,
        boolean smtpSsl,
        int sessionTtlMinutes,
        int workerThreads) {

    public static BotConfig load() throws IOException {
        Properties props = new Properties();
        String configPathProp = System.getProperty("bot.config", "bot.properties");
        Path configPath = Path.of(configPathProp);
        if (Files.exists(configPath)) {
            try (InputStream in = Files.newInputStream(configPath)) {
                props.load(in);
            }
        }

        String botToken = require(resolve(props, "telegram.bot.token", "TELEGRAM_BOT_TOKEN"),
                "telegram.bot.token / TELEGRAM_BOT_TOKEN");
        Set<Long> allowedChatIds = parseChatIds(
                resolve(props, "telegram.allowed.chat.ids", "ALLOWED_CHAT_IDS"));
        Set<Long> adminChatIds = parseChatIds(
                resolve(props, "telegram.admin.chat.ids", "ADMIN_CHAT_IDS"));
        if (adminChatIds.isEmpty() && !allowedChatIds.isEmpty()) {
            adminChatIds = new HashSet<>(allowedChatIds);
        }

        String smtpHost = require(resolve(props, "smtp.host", "SMTP_HOST"), "smtp.host / SMTP_HOST");
        int smtpPort = parseInt(resolve(props, "smtp.port", "SMTP_PORT"), 587);
        String smtpUsername = resolve(props, "smtp.username", "SMTP_USERNAME");
        String smtpPassword = resolve(props, "smtp.password", "SMTP_PASSWORD");
        String smtpFrom = resolve(props, "smtp.from", "SMTP_FROM");
        if (smtpFrom == null || smtpFrom.isBlank()) {
            smtpFrom = smtpUsername;
        }
        require(smtpFrom, "smtp.from / SMTP_FROM");

        boolean smtpAuth = parseBool(resolve(props, "smtp.auth", "SMTP_AUTH"), true);
        boolean smtpStartTls = parseBool(resolve(props, "smtp.starttls", "SMTP_STARTTLS"), true);
        boolean smtpSsl = parseBool(resolve(props, "smtp.ssl", "SMTP_SSL"), false);
        int sessionTtlMinutes = parseInt(resolve(props, "bot.session.ttl.minutes", "BOT_SESSION_TTL_MINUTES"), 10);
        int workerThreads = parseInt(resolve(props, "bot.worker.threads", "BOT_WORKER_THREADS"), 4);

        return new BotConfig(
                botToken,
                Collections.unmodifiableSet(allowedChatIds),
                Collections.unmodifiableSet(adminChatIds),
                smtpHost,
                smtpPort,
                smtpUsername != null ? smtpUsername : "",
                smtpPassword != null ? smtpPassword : "",
                smtpFrom,
                smtpAuth,
                smtpStartTls,
                smtpSsl,
                Math.max(1, sessionTtlMinutes),
                Math.max(1, workerThreads));
    }

    public boolean isChatAllowed(long chatId) {
        return allowedChatIds.isEmpty() || allowedChatIds.contains(chatId);
    }

    public boolean isAdmin(long chatId) {
        return adminChatIds.contains(chatId);
    }

    private static String resolve(Properties props, String propKey, String envKey) {
        String envVal = System.getenv(envKey);
        if (envVal != null && !envVal.isBlank()) {
            return envVal.trim();
        }
        String propVal = props.getProperty(propKey);
        return propVal != null ? propVal.trim() : null;
    }

    private static String require(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing required configuration: " + name);
        }
        return value;
    }

    private static int parseInt(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return Integer.parseInt(raw.trim());
    }

    private static boolean parseBool(String raw, boolean fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return Boolean.parseBoolean(raw.trim());
    }

    private static Set<Long> parseChatIds(String raw) {
        Set<Long> ids = new HashSet<>();
        if (raw == null || raw.isBlank()) {
            return ids;
        }
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                ids.add(Long.parseLong(trimmed));
            }
        }
        return ids;
    }
}