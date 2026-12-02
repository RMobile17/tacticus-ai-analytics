package com.tacticus.analytics.bot;

import org.telegram.telegrambots.meta.api.objects.User;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ActivityLogger {

    private static final DateTimeFormatter TS_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern CHAT_ID_PATTERN = Pattern.compile("chatId=(-?\\d+)");

    private final Path logFile;

    public ActivityLogger(Path logFile) {
        this.logFile = logFile;
    }

    public void logSystem(String action, String details) {
        writeLine("SYSTEM", action, details);
    }

    public void logUser(long chatId, User from, String action, String details) {
        String userPart = formatUser(chatId, from);
        writeLine(userPart, action, details);
    }

    private synchronized void writeLine(String actor, String action, String details) {
        String timestamp = LocalDateTime.now().format(TS_FORMAT);
        String cleanDetails = (details == null || details.isBlank())
                ? ""
                : " | " + details.replace('\n', ' ').replace('\r', ' ').trim();
        String line = "[" + timestamp + "] " + actor + " | " + action + cleanDetails;

        System.out.println("[ACTIVITY] " + line);

        try {
            Path parent = logFile.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            Files.writeString(
                    logFile,
                    line + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("Warning: Failed to write activity log: " + e.getMessage());
        }
    }

    public synchronized String buildStatsReport(int recentLimit) {
        if (!Files.exists(logFile)) {
            return "Журнал активности пока пуст (файл activity.log ещё не создан).";
        }

        try {
            List<String> lines = Files.readAllLines(logFile, StandardCharsets.UTF_8);
            Set<String> uniqueChats = new LinkedHashSet<>();
            int totalStarts = 0;
            int totalGenerations = 0;
            int totalDenied = 0;
            int totalErrors = 0;

            List<String> userEvents = new ArrayList<>();
            for (String line : lines) {
                Matcher m = CHAT_ID_PATTERN.matcher(line);
                if (m.find()) {
                    uniqueChats.add(m.group(1));
                    userEvents.add(line);
                }
                if (line.contains("| CMD_START")) {
                    totalStarts++;
                } else if (line.contains("| GENERATE_SUCCESS")) {
                    totalGenerations++;
                } else if (line.contains("| ACCESS_DENIED")) {
                    totalDenied++;
                } else if (line.contains("| GENERATE_ERROR") || line.contains("| KEY_FAILED")) {
                    totalErrors++;
                }
            }

            StringBuilder sb = new StringBuilder();
            sb.append("📊 Статистика Tacticus Bot:\n");
            sb.append("• Уникальных пользователей: ").append(uniqueChats.size()).append("\n");
            sb.append("• Запусков /start: ").append(totalStarts).append("\n");
            sb.append("• Успешных генераций: ").append(totalGenerations).append("\n");
            sb.append("• Отказов в доступе: ").append(totalDenied).append("\n");
            sb.append("• Ошибок API/генерации: ").append(totalErrors).append("\n");

            if (!uniqueChats.isEmpty()) {
                sb.append("• Chat ID пользователей: ").append(String.join(", ", uniqueChats)).append("\n");
            }

            sb.append("\n🕒 Последние действия (до ").append(recentLimit).append("):\n");
            if (userEvents.isEmpty()) {
                sb.append("Пока нет записей от пользователей.");
            } else {
                int fromIdx = Math.max(0, userEvents.size() - recentLimit);
                for (int i = fromIdx; i < userEvents.size(); i++) {
                    sb.append(userEvents.get(i)).append("\n");
                }
            }

            String result = sb.toString();
            if (result.length() > 3900) {
                return result.substring(result.length() - 3900);
            }
            return result;
        } catch (IOException e) {
            return "Ошибка чтения activity.log: " + e.getMessage();
        }
    }

    private static String formatUser(long chatId, User from) {
        if (from == null) {
            return "chatId=" + chatId;
        }
        StringBuilder sb = new StringBuilder("chatId=").append(chatId);
        if (from.getUserName() != null && !from.getUserName().isBlank()) {
            sb.append(" @").append(from.getUserName());
        }
        String first = from.getFirstName() != null ? from.getFirstName().trim() : "";
        String last = from.getLastName() != null ? from.getLastName().trim() : "";
        String fullName = (first + " " + last).trim();
        if (!fullName.isEmpty()) {
            sb.append(" (\"").append(fullName).append("\")");
        }
        return sb.toString();
    }
}