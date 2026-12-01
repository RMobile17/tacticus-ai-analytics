package com.tacticus.analytics.bot;

import com.tacticus.analytics.model.PlayerModels.PlayerApiResponse;

import java.time.Instant;

public class UserSession {

    public enum State {
        IDLE,
        WAIT_KEY,
        WAIT_EMAIL,
        CONFIG_PARAMS
    }

    private State state = State.IDLE;
    private String apiKey;
    private PlayerApiResponse cachedPlayerData;
    private String email;
    private boolean unlockedOnly = true;
    private boolean includeBosses = false;
    private String fileFormat = "md";
    private boolean sendToChat = false;
    private Instant lastTouchedAt = Instant.now();

    public synchronized State getState() {
        return state;
    }

    public synchronized void setState(State state) {
        this.state = state;
        touch();
    }

    public synchronized String getApiKey() {
        return apiKey;
    }

    public synchronized void setApiKey(String apiKey) {
        this.apiKey = apiKey;
        touch();
    }

    public synchronized PlayerApiResponse getCachedPlayerData() {
        return cachedPlayerData;
    }

    public synchronized void setCachedPlayerData(PlayerApiResponse cachedPlayerData) {
        this.cachedPlayerData = cachedPlayerData;
        touch();
    }

    public synchronized String getEmail() {
        return email;
    }

    public synchronized void setEmail(String email) {
        this.email = email;
        touch();
    }

    public synchronized boolean isUnlockedOnly() {
        return unlockedOnly;
    }

    public synchronized void setUnlockedOnly(boolean unlockedOnly) {
        this.unlockedOnly = unlockedOnly;
        touch();
    }

    public synchronized boolean isIncludeBosses() {
        return includeBosses;
    }

    public synchronized void setIncludeBosses(boolean includeBosses) {
        this.includeBosses = includeBosses;
        touch();
    }

    public synchronized String getFileFormat() {
        return fileFormat;
    }

    public synchronized void setFileFormat(String fileFormat) {
        this.fileFormat = "txt".equalsIgnoreCase(fileFormat) ? "txt" : "md";
        touch();
    }

    public synchronized boolean isSendToChat() {
        return sendToChat;
    }

    public synchronized void setSendToChat(boolean sendToChat) {
        this.sendToChat = sendToChat;
        touch();
    }

    public synchronized Instant getLastTouchedAt() {
        return lastTouchedAt;
    }

    public synchronized void touch() {
        this.lastTouchedAt = Instant.now();
    }

    public synchronized void clearSensitive() {
        this.apiKey = null;
        this.cachedPlayerData = null;
        this.state = State.IDLE;
        touch();
    }
}