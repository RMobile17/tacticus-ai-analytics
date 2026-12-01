package com.tacticus.analytics.bot;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class SessionStore implements AutoCloseable {

    private final ConcurrentHashMap<Long, UserSession> sessions = new ConcurrentHashMap<>();
    private final Properties savedEmails = new Properties();
    private final Path emailsStorePath;
    private final Duration ttl;
    private final ScheduledExecutorService cleaner;

    public SessionStore(Path emailsStorePath, int ttlMinutes) {
        this.emailsStorePath = emailsStorePath;
        this.ttl = Duration.ofMinutes(ttlMinutes);
        loadSavedEmails();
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
        try {
            Path parent = emailsStorePath.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            try (OutputStream out = Files.newOutputStream(emailsStorePath)) {
                savedEmails.store(out, "Saved Telegram chatId -> email mappings (no API keys stored)");
            }
        } catch (IOException e) {
            System.err.println("Warning: Failed to persist email mapping: " + e.getMessage());
        }
    }

    private synchronized void loadSavedEmails() {
        if (!Files.exists(emailsStorePath)) {
            return;
        }
        try (InputStream in = Files.newInputStream(emailsStorePath)) {
            savedEmails.load(in);
        } catch (IOException e) {
            System.err.println("Warning: Failed to read email mappings: " + e.getMessage());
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