package com.tacticus.analytics.bot;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class SessionStore implements AutoCloseable {

    private final ConcurrentHashMap<Long, UserSession> sessions = new ConcurrentHashMap<>();
    private final Properties savedEmails = new Properties();
    private final Properties savedLanguages = new Properties();
    private final Path emailsStorePath;
    private final Path langsStorePath;
    private final Duration ttl;
    private final ScheduledExecutorService cleaner;

    public SessionStore(Path emailsStorePath, Path langsStorePath, int ttlMinutes) {
        this.emailsStorePath = emailsStorePath;
        this.langsStorePath = langsStorePath;
        this.ttl = Duration.ofMinutes(ttlMinutes);
        loadProperties(emailsStorePath, savedEmails, "email mappings");
        loadProperties(langsStorePath, savedLanguages, "language mappings");
        this.cleaner = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "session-cleaner");
            t.setDaemon(true);
            return t;
        });
        this.cleaner.scheduleAtFixedRate(this::evictExpired, 1, 1, TimeUnit.MINUTES);
    }

    public UserSession getOrCreate(long chatId) {
        UserSession session = sessions.computeIfAbsent(chatId, id -> new UserSession());
        session.touch();
        return session;
    }

    public void clear(long chatId) {
        UserSession removed = sessions.remove(chatId);
        if (removed != null) {
            removed.clearSensitive();
        }
    }

    public synchronized String getSavedEmail(long chatId) {
        return savedEmails.getProperty(String.valueOf(chatId));
    }

    public synchronized void saveEmail(long chatId, String email) {
        if (email == null || email.isBlank()) {
            return;
        }
        savedEmails.setProperty(String.valueOf(chatId), email.trim());
        saveProperties(emailsStorePath, savedEmails, "Saved Telegram chatId -> email mappings (no API keys stored)");
    }

    public synchronized String getSavedLanguage(long chatId) {
        return savedLanguages.getProperty(String.valueOf(chatId));
    }

    public synchronized void saveLanguage(long chatId, String lang) {
        if (lang == null || lang.isBlank()) {
            return;
        }
        savedLanguages.setProperty(String.valueOf(chatId), BotMessages.normalizeLang(lang));
        saveProperties(langsStorePath, savedLanguages, "Saved Telegram chatId -> language mappings");
    }

    private void loadProperties(Path path, Properties target, String label) {
        if (!Files.exists(path)) {
            return;
        }
        try (InputStream in = Files.newInputStream(path)) {
            target.load(in);
        } catch (IOException e) {
            System.err.println("Warning: Failed to read " + label + ": " + e.getMessage());
        }
    }

    private void saveProperties(Path path, Properties source, String comment) {
        try {
            Path parent = path.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            try (OutputStream out = Files.newOutputStream(path)) {
                source.store(out, comment);
            }
        } catch (IOException e) {
            System.err.println("Warning: Failed to persist properties to " + path + ": " + e.getMessage());
        }
    }

    private void evictExpired() {
        Instant cutoff = Instant.now().minus(ttl);
        var it = sessions.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            if (entry.getValue().getLastTouchedAt().isBefore(cutoff)) {
                entry.getValue().clearSensitive();
                it.remove();
            }
        }
    }

    @Override
    public void close() {
        cleaner.shutdownNow();
        sessions.values().forEach(UserSession::clearSensitive);
        sessions.clear();
    }
}