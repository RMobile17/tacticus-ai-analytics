package com.tacticus.analytics.bot;

import com.tacticus.analytics.TacticusApiDownloader;
import com.tacticus.analytics.TacticusApiDownloader.ApiRequestException;
import com.tacticus.analytics.TacticusKnowledgeGenerator;
import com.tacticus.analytics.bot.EmailSenderService.Attachment;
import com.tacticus.analytics.bot.UserSession.State;
import com.tacticus.analytics.common.GameDataLoader;
import com.tacticus.analytics.common.GameDataLoader.LoadedGameData;
import com.tacticus.analytics.common.GameDataLoader.StaticGameCatalog;
import com.tacticus.analytics.model.PlayerModels.PlayerApiResponse;
import com.tacticus.analytics.model.PlayerModels.PlayerDetails;
import org.telegram.telegrambots.longpolling.util.LongPollingSingleThreadUpdateConsumer;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.message.MaybeInaccessibleMessage;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.TelegramClient;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

public class TacticusBotHandler implements LongPollingSingleThreadUpdateConsumer, AutoCloseable {

    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");

    private final TelegramClient telegramClient;
    private final BotConfig config;
    private final StaticGameCatalog staticCatalog;
    private final String cachedBossesMarkdown;
    private final EmailSenderService emailSender;
    private final SessionStore sessionStore;
    private final ActivityLogger activityLogger;
    private final ExecutorService workers;

    public TacticusBotHandler(
            TelegramClient telegramClient,
            BotConfig config,
            StaticGameCatalog staticCatalog,
            String cachedBossesMarkdown,
            EmailSenderService emailSender,
            SessionStore sessionStore,
            ActivityLogger activityLogger) {
        this.telegramClient = telegramClient;
        this.config = config;
        this.staticCatalog = staticCatalog;
        this.cachedBossesMarkdown = cachedBossesMarkdown;
        this.emailSender = emailSender;
        this.sessionStore = sessionStore;
        this.activityLogger = activityLogger;
        this.workers = Executors.newFixedThreadPool(config.workerThreads());
    }

    @Override
    public void consume(Update update) {
        if (update.hasMessage() && update.getMessage().hasText()) {
            handleTextMessage(update.getMessage());
        } else if (update.hasCallbackQuery()) {
            handleCallbackQuery(update.getCallbackQuery());
        }
    }

    private String resolveLanguage(long chatId, User from) {
        String saved = sessionStore.getSavedLanguage(chatId);
        if (saved != null && !saved.isBlank()) {
            return BotMessages.normalizeLang(saved);
        }
        String detected = BotMessages.normalizeLang(from != null ? from.getLanguageCode() : null);
        sessionStore.saveLanguage(chatId, detected);
        return detected;
    }

    private void handleTextMessage(Message message) {
        long chatId = message.getChatId();
        User from = message.getFrom();
        String lang = resolveLanguage(chatId, from);
        String text = message.getText().trim();

        if (!config.isChatAllowed(chatId)) {
            activityLogger.logUser(chatId, from, "ACCESS_DENIED", "text=" + sanitizeForLog(text));
            sendText(chatId, BotMessages.get(lang, "access.denied"));
            return;
        }

        int messageId = message.getMessageId();

        if (text.equalsIgnoreCase("/start")) {
            activityLogger.logUser(chatId, from, "CMD_START", "lang=" + lang);
            UserSession session = sessionStore.getOrCreate(chatId);
            session.clearSensitive();
            session.setState(State.WAIT_KEY);
            sendTextWithKeyboard(
                    chatId,
                    BotMessages.get(lang, "start.welcome"),
                    buildLanguageKeyboard(lang, "start_lang:"));
            return;
        }

        if (text.equalsIgnoreCase("/help")) {
            activityLogger.logUser(chatId, from, "CMD_HELP", "");
            sendText(chatId, BotMessages.get(lang, "help.text"));
            return;
        }

        if (text.equalsIgnoreCase("/stats")) {
            if (!config.isAdmin(chatId)) {
                activityLogger.logUser(chatId, from, "STATS_DENIED", "");
                sendText(chatId, "Команда /stats доступна только администратору. Добавь telegram.admin.chat.ids="
                        + chatId + " в bot.properties.");
                return;
            }
            activityLogger.logUser(chatId, from, "CMD_STATS", "");
            sendText(chatId, activityLogger.buildStatsReport(15));
            return;
        }

        if (text.toLowerCase().startsWith("/lang")) {
            String[] parts = text.split("\\s+");
            if (parts.length >= 2) {
                String chosen = BotMessages.normalizeLang(parts[1]);
                sessionStore.saveLanguage(chatId, chosen);
                activityLogger.logUser(chatId, from, "CMD_LANG", "to=" + chosen);
                sendText(chatId, BotMessages.get(chosen, "lang.switched"));
            } else {
                activityLogger.logUser(chatId, from, "CMD_LANG_MENU", "");
                sendTextWithKeyboard(
                        chatId,
                        BotMessages.get(lang, "lang.choose"),
                        buildLanguageKeyboard(lang, "set_lang:"));
            }
            return;
        }

        if (text.equalsIgnoreCase("/cancel")) {
            sessionStore.clear(chatId);
            activityLogger.logUser(chatId, from, "CMD_CANCEL", "");
            sendText(chatId, BotMessages.get(lang, "cancel.done"));
            return;
        }

        if (text.toLowerCase().startsWith("/generate")) {
            deleteMessageQuietly(chatId, messageId);
            handleQuickGenerate(chatId, from, text, lang);
            return;
        }

        UserSession session = sessionStore.getOrCreate(chatId);
        State state = session.getState();

        if (state == State.WAIT_KEY) {
            deleteMessageQuietly(chatId, messageId);
            handleApiKeyInput(chatId, from, session, text, lang);
        } else if (state == State.WAIT_EMAIL) {
            handleEmailInput(chatId, from, session, text, lang);
        } else if (state == State.CONFIG_PARAMS) {
            sendText(chatId, BotMessages.get(lang, "config.use_buttons"));
        } else {
            activityLogger.logUser(chatId, from, "UNKNOWN_TEXT", "text=" + sanitizeForLog(text));
            sendText(chatId, BotMessages.get(lang, "unknown.command"));
        }
    }

    private void handleApiKeyInput(long chatId, User from, UserSession session, String apiKey, String lang) {
        if (apiKey.contains(" ") || apiKey.length() < 10) {
            activityLogger.logUser(chatId, from, "KEY_INVALID", "len=" + apiKey.length());
            sendText(chatId, BotMessages.get(lang, "key.invalid"));
            return;
        }

        sendText(chatId, BotMessages.get(lang, "key.checking"));

        workers.submit(() -> {
            try {
                PlayerApiResponse playerData = TacticusApiDownloader.fetchPlayerData(apiKey);
                session.setApiKey(apiKey);
                session.setCachedPlayerData(playerData);
                session.setState(State.WAIT_EMAIL);

                PlayerDetails details = playerData.player().details();
                String playerInfo = details != null
                        ? details.name() + " (Power Level " + details.powerLevel() + ")"
                        : BotMessages.get(lang, "config.confirmed_fallback");

                activityLogger.logUser(chatId, from, "KEY_VERIFIED", "player=" + playerInfo);

                String savedEmail = sessionStore.getSavedEmail(chatId);
                String prompt = BotMessages.get(lang, "key.confirmed", playerInfo);
                if (savedEmail != null && !savedEmail.isBlank()) {
                    InlineKeyboardMarkup markup = InlineKeyboardMarkup.builder()
                            .keyboardRow(new InlineKeyboardRow(
                                    InlineKeyboardButton.builder()
                                            .text(BotMessages.get(lang, "key.use_saved_email", savedEmail))
                                            .callbackData("use_saved_email")
                                            .build()))
                            .build();
                    sendTextWithKeyboard(chatId, prompt, markup);
                } else {
                    sendText(chatId, prompt);
                }
            } catch (ApiRequestException e) {
                activityLogger.logUser(chatId, from, "KEY_FAILED", "status=" + e.statusCode());
                sendText(chatId, BotMessages.get(lang, "key.error", e.getMessage()));
            } catch (Exception e) {
                activityLogger.logUser(chatId, from, "KEY_FAILED", "error=" + e.getMessage());
                sendText(chatId, BotMessages.get(lang, "key.network_error", e.getMessage()));
            }
        });
    }

    private void handleEmailInput(long chatId, User from, UserSession session, String email, String lang) {
        if (!EMAIL_PATTERN.matcher(email).matches()) {
            activityLogger.logUser(chatId, from, "EMAIL_INVALID", "");
            sendText(chatId, BotMessages.get(lang, "email.invalid"));
            return;
        }
        session.setEmail(email);
        sessionStore.saveEmail(chatId, email);
        session.setState(State.CONFIG_PARAMS);
        activityLogger.logUser(chatId, from, "EMAIL_SET", "email=" + email);
        sendTextWithKeyboard(chatId, buildConfigText(session, lang), buildConfigKeyboard(session, lang));
    }

    private void handleQuickGenerate(long chatId, User from, String commandText, String lang) {
        String[] tokens = commandText.trim().split("\\s+");
        if (tokens.length < 3) {
            sendText(chatId, BotMessages.get(lang, "generate.usage"));
            return;
        }

        String apiKey = tokens[1];
        String email = tokens[2];
        if (!EMAIL_PATTERN.matcher(email).matches()) {
            sendText(chatId, BotMessages.get(lang, "generate.invalid_email", email));
            return;
        }

        boolean unlockedOnly = true;
        boolean includeBosses = false;
        String format = "md";
        boolean sendToChat = false;

        for (int i = 3; i < tokens.length; i++) {
            String flag = tokens[i].toLowerCase();
            switch (flag) {
                case "--unlocked-only" -> unlockedOnly = true;
                case "--all" -> unlockedOnly = false;
                case "--with-bosses" -> includeBosses = true;
                case "--no-bosses" -> includeBosses = false;
                case "--send-chat" -> sendToChat = true;
                default -> {
                    if (flag.startsWith("--format=")) {
                        String value = flag.substring("--format=".length());
                        if ("txt".equals(value) || "md".equals(value)) {
                            format = value;
                        } else {
                            sendText(chatId, BotMessages.get(lang, "generate.invalid_format", value));
                            return;
                        }
                    } else {
                        sendText(chatId, BotMessages.get(lang, "generate.unknown_flag", tokens[i]));
                        return;
                    }
                }
            }
        }

        sessionStore.saveEmail(chatId, email);
        activityLogger.logUser(
                chatId,
                from,
                "GENERATE_START",
                "mode=quick email=" + email + " unlockedOnly=" + unlockedOnly + " bosses=" + includeBosses + " format="
                        + format + " sendChat=" + sendToChat);
        sendText(chatId, BotMessages.get(lang, "generate.accepted"));

        final boolean finalUnlockedOnly = unlockedOnly;
        final boolean finalIncludeBosses = includeBosses;
        final String finalFormat = format;
        final boolean finalSendToChat = sendToChat;

        workers.submit(() -> {
            try {
                PlayerApiResponse playerData = TacticusApiDownloader.fetchPlayerData(apiKey);
                executeGenerationAndDelivery(
                        chatId,
                        from,
                        playerData,
                        email,
                        finalUnlockedOnly,
                        finalIncludeBosses,
                        finalFormat,
                        finalSendToChat,
                        lang);
            } catch (ApiRequestException e) {
                activityLogger.logUser(chatId, from, "GENERATE_ERROR", "apiStatus=" + e.statusCode());
                sendText(chatId, BotMessages.get(lang, "generate.api_error", e.getMessage()));
            } catch (Exception e) {
                activityLogger.logUser(chatId, from, "GENERATE_ERROR", "error=" + e.getMessage());
                sendText(chatId, BotMessages.get(lang, "generate.error", e.getMessage()));
            }
        });
    }

    private void handleCallbackQuery(CallbackQuery callbackQuery) {
        MaybeInaccessibleMessage msg = callbackQuery.getMessage();
        if (msg == null) {
            answerCallback(callbackQuery.getId(), "");
            return;
        }

        long chatId = msg.getChatId();
        int messageId = msg.getMessageId();
        User from = callbackQuery.getFrom();
        String lang = resolveLanguage(chatId, from);

        if (!config.isChatAllowed(chatId)) {
            activityLogger.logUser(chatId, from, "ACCESS_DENIED", "callback=" + callbackQuery.getData());
            answerCallback(callbackQuery.getId(), BotMessages.get(lang, "cb.access_denied"));
            return;
        }

        String data = callbackQuery.getData();
        UserSession session = sessionStore.getOrCreate(chatId);

        if (data.startsWith("start_lang:")) {
            String chosen = BotMessages.normalizeLang(data.substring("start_lang:".length()));
            sessionStore.saveLanguage(chatId, chosen);
            activityLogger.logUser(chatId, from, "CMD_LANG", "to=" + chosen);
            answerCallback(callbackQuery.getId(), BotMessages.get(chosen, "cb.updated"));
            editMessage(
                    chatId,
                    messageId,
                    BotMessages.get(chosen, "start.welcome"),
                    buildLanguageKeyboard(chosen, "start_lang:"));
            return;
        }

        if (data.startsWith("set_lang:")) {
            String chosen = BotMessages.normalizeLang(data.substring("set_lang:".length()));
            sessionStore.saveLanguage(chatId, chosen);
            activityLogger.logUser(chatId, from, "CMD_LANG", "to=" + chosen);
            answerCallback(callbackQuery.getId(), BotMessages.get(chosen, "cb.updated"));
            editMessage(chatId, messageId, BotMessages.get(chosen, "lang.switched"), null);
            return;
        }

        switch (data) {
            case "use_saved_email" -> {
                String saved = sessionStore.getSavedEmail(chatId);
                if (saved == null || saved.isBlank() || session.getCachedPlayerData() == null) {
                    answerCallback(callbackQuery.getId(), BotMessages.get(lang, "cb.session_expired"));
                    return;
                }
                session.setEmail(saved);
                session.setState(State.CONFIG_PARAMS);
                activityLogger.logUser(chatId, from, "EMAIL_SET", "savedEmail=" + saved);
                answerCallback(callbackQuery.getId(), BotMessages.get(lang, "cb.email_selected"));
                editMessage(chatId, messageId, buildConfigText(session, lang), buildConfigKeyboard(session, lang));
            }
            case "toggle_unlocked" -> {
                session.setUnlockedOnly(!session.isUnlockedOnly());
                answerCallback(callbackQuery.getId(), BotMessages.get(lang, "cb.updated"));
                editMessage(chatId, messageId, buildConfigText(session, lang), buildConfigKeyboard(session, lang));
            }
            case "toggle_bosses" -> {
                session.setIncludeBosses(!session.isIncludeBosses());
                answerCallback(callbackQuery.getId(), BotMessages.get(lang, "cb.updated"));
                editMessage(chatId, messageId, buildConfigText(session, lang), buildConfigKeyboard(session, lang));
            }
            case "toggle_format" -> {
                session.setFileFormat("md".equals(session.getFileFormat()) ? "txt" : "md");
                answerCallback(callbackQuery.getId(), BotMessages.get(lang, "cb.updated"));
                editMessage(chatId, messageId, buildConfigText(session, lang), buildConfigKeyboard(session, lang));
            }
            case "toggle_chat" -> {
                session.setSendToChat(!session.isSendToChat());
                answerCallback(callbackQuery.getId(), BotMessages.get(lang, "cb.updated"));
                editMessage(chatId, messageId, buildConfigText(session, lang), buildConfigKeyboard(session, lang));
            }
            case "toggle_lang" -> {
                String nextLang = BotMessages.LANG_EN.equals(lang) ? BotMessages.LANG_RU : BotMessages.LANG_EN;
                sessionStore.saveLanguage(chatId, nextLang);
                activityLogger.logUser(chatId, from, "CMD_LANG", "to=" + nextLang);
                answerCallback(callbackQuery.getId(), BotMessages.get(nextLang, "cb.updated"));
                editMessage(chatId, messageId, buildConfigText(session, nextLang),
                        buildConfigKeyboard(session, nextLang));
            }
            case "cancel" -> {
                sessionStore.clear(chatId);
                activityLogger.logUser(chatId, from, "CMD_CANCEL", "via=button");
                answerCallback(callbackQuery.getId(), BotMessages.get(lang, "cb.cancelled"));
                editMessage(chatId, messageId, BotMessages.get(lang, "cb.cancelled_msg"), null);
            }
            case "run" -> {
                PlayerApiResponse playerData = session.getCachedPlayerData();
                String email = session.getEmail();
                if (playerData == null || email == null) {
                    answerCallback(callbackQuery.getId(), BotMessages.get(lang, "cb.session_expired"));
                    return;
                }
                boolean unlockedOnly = session.isUnlockedOnly();
                boolean includeBosses = session.isIncludeBosses();
                String format = session.getFileFormat();
                boolean sendToChat = session.isSendToChat();

                session.clearSensitive();
                activityLogger.logUser(
                        chatId,
                        from,
                        "GENERATE_START",
                        "mode=wizard email=" + email + " unlockedOnly=" + unlockedOnly + " bosses=" + includeBosses
                                + " format=" + format + " sendChat=" + sendToChat);
                answerCallback(callbackQuery.getId(), BotMessages.get(lang, "cb.starting"));
                editMessage(chatId, messageId, BotMessages.get(lang, "cb.generating_msg", email), null);

                workers.submit(() -> {
                    try {
                        executeGenerationAndDelivery(
                                chatId,
                                from,
                                playerData,
                                email,
                                unlockedOnly,
                                includeBosses,
                                format,
                                sendToChat,
                                lang);
                    } catch (Exception e) {
                        activityLogger.logUser(chatId, from, "GENERATE_ERROR", "error=" + e.getMessage());
                        sendText(chatId, BotMessages.get(lang, "generate.error", e.getMessage()));
                    }
                });
            }
            default -> answerCallback(callbackQuery.getId(), "");
        }
    }

    private void executeGenerationAndDelivery(
            long chatId,
            User from,
            PlayerApiResponse playerData,
            String email,
            boolean unlockedOnly,
            boolean includeBosses,
            String format,
            boolean sendToChat,
            String lang) throws Exception {
        LoadedGameData loaded = GameDataLoader.bindPlayerData(staticCatalog, playerData);
        String rosterMd = TacticusKnowledgeGenerator.generateMarkdown(loaded, unlockedOnly);

        String dateStamp = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE);
        String ext = "txt".equalsIgnoreCase(format) ? "txt" : "md";
        String mimeType = "txt".equals(ext) ? "text/plain; charset=UTF-8" : "text/markdown; charset=UTF-8";

        List<Attachment> attachments = new ArrayList<>();
        attachments.add(new Attachment(
                "tacticus_notebooklm_kb_" + dateStamp + "." + ext,
                rosterMd.getBytes(StandardCharsets.UTF_8),
                mimeType));

        if (includeBosses && cachedBossesMarkdown != null && !cachedBossesMarkdown.isBlank()) {
            attachments.add(new Attachment(
                    "tacticus_bosses_kb_" + dateStamp + "." + ext,
                    cachedBossesMarkdown.getBytes(StandardCharsets.UTF_8),
                    mimeType));
        }

        String playerName = loaded.playerDetails() != null ? loaded.playerDetails().name() : "Player";
        String rosterModeLabel = BotMessages.get(lang, unlockedOnly ? "config.roster.unlocked" : "config.roster.all");
        String bossesLabel = BotMessages.get(lang, includeBosses ? "config.bosses.yes" : "config.bosses.no");

        String subject = BotMessages.get(lang, "email.subject", dateStamp, playerName);
        String body = BotMessages.get(
                lang,
                "email.body",
                dateStamp,
                playerName,
                loaded.matchedPlayerUnits(),
                loaded.heroesById().size(),
                rosterModeLabel,
                bossesLabel);

        emailSender.sendReport(email, subject, body, attachments);

        if (sendToChat) {
            for (Attachment attachment : attachments) {
                sendDocument(chatId, attachment.fileName(), attachment.content());
            }
        }

        activityLogger.logUser(
                chatId,
                from,
                "GENERATE_SUCCESS",
                "player=" + playerName
                        + " units=" + loaded.matchedPlayerUnits() + "/" + loaded.heroesById().size()
                        + " files=" + attachments.size()
                        + " email=" + email
                        + " sendChat=" + sendToChat);

        String doneKey = sendToChat ? "delivery.done.with_chat" : "delivery.done";
        sendText(chatId, BotMessages.get(lang, doneKey, attachments.size(), dateStamp, email));
    }

    private static String sanitizeForLog(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        if (raw.toLowerCase().startsWith("/generate")) {
            return "/generate <redacted>";
        }
        if (!raw.startsWith("/") && !raw.contains(" ") && raw.length() >= 16) {
            return "<redacted_token>";
        }
        return raw.length() > 60 ? raw.substring(0, 60) + "..." : raw;
    }

    private InlineKeyboardMarkup buildLanguageKeyboard(String currentLang, String callbackPrefix) {
        boolean isEn = BotMessages.LANG_EN.equals(BotMessages.normalizeLang(currentLang));
        return InlineKeyboardMarkup.builder()
                .keyboardRow(new InlineKeyboardRow(
                        InlineKeyboardButton.builder()
                                .text((isEn ? "✅ " : "") + "🇬🇧 English")
                                .callbackData(callbackPrefix + "en")
                                .build(),
                        InlineKeyboardButton.builder()
                                .text((!isEn ? "✅ " : "") + "🇷🇺 Русский")
                                .callbackData(callbackPrefix + "ru")
                                .build()))
                .build();
    }

    private String buildConfigText(UserSession session, String lang) {
        PlayerDetails details = session.getCachedPlayerData() != null
                && session.getCachedPlayerData().player() != null
                        ? session.getCachedPlayerData().player().details()
                        : null;
        String playerLine = details != null
                ? details.name() + " (Power Level " + details.powerLevel() + ")"
                : BotMessages.get(lang, "config.confirmed_fallback");

        String rosterVal = BotMessages.get(lang,
                session.isUnlockedOnly() ? "config.roster.unlocked" : "config.roster.all");
        String bossesVal = BotMessages.get(lang, session.isIncludeBosses() ? "config.bosses.yes" : "config.bosses.no");
        String chatVal = BotMessages.get(lang, session.isSendToChat() ? "config.yes" : "config.no");

        return BotMessages.get(lang, "config.header") + "\n\n"
                + BotMessages.get(lang, "config.account", playerLine) + "\n"
                + BotMessages.get(lang, "config.email", session.getEmail()) + "\n"
                + BotMessages.get(lang, "config.roster", rosterVal) + "\n"
                + BotMessages.get(lang, "config.bosses", bossesVal) + "\n"
                + BotMessages.get(lang, "config.format", session.getFileFormat()) + "\n"
                + BotMessages.get(lang, "config.send_chat", chatVal);
    }

    private InlineKeyboardMarkup buildConfigKeyboard(UserSession session, String lang) {
        return InlineKeyboardMarkup.builder()
                .keyboardRow(new InlineKeyboardRow(
                        InlineKeyboardButton.builder()
                                .text((session.isUnlockedOnly() ? "✅ " : "🌐 ")
                                        + BotMessages.get(lang, session.isUnlockedOnly() ? "btn.unlocked" : "btn.all"))
                                .callbackData("toggle_unlocked")
                                .build()))
                .keyboardRow(new InlineKeyboardRow(
                        InlineKeyboardButton.builder()
                                .text((session.isIncludeBosses() ? "✅ " : "❌ ") + BotMessages.get(lang, "btn.bosses"))
                                .callbackData("toggle_bosses")
                                .build()))
                .keyboardRow(new InlineKeyboardRow(
                        InlineKeyboardButton.builder()
                                .text(BotMessages.get(lang, "btn.format", session.getFileFormat()))
                                .callbackData("toggle_format")
                                .build(),
                        InlineKeyboardButton.builder()
                                .text((session.isSendToChat() ? "✅ " : "❌ ") + BotMessages.get(lang, "btn.send_chat"))
                                .callbackData("toggle_chat")
                                .build()))
                .keyboardRow(new InlineKeyboardRow(
                        InlineKeyboardButton.builder()
                                .text("🌐 " + BotMessages.get(lang, "btn.lang"))
                                .callbackData("toggle_lang")
                                .build()))
                .keyboardRow(new InlineKeyboardRow(
                        InlineKeyboardButton.builder()
                                .text(BotMessages.get(lang, "btn.run"))
                                .callbackData("run")
                                .build()))
                .keyboardRow(new InlineKeyboardRow(
                        InlineKeyboardButton.builder()
                                .text(BotMessages.get(lang, "btn.cancel"))
                                .callbackData("cancel")
                                .build()))
                .build();
    }

    private void sendText(long chatId, String text) {
        try {
            telegramClient.execute(SendMessage.builder()
                    .chatId(String.valueOf(chatId))
                    .text(text)
                    .build());
        } catch (TelegramApiException e) {
            System.err.println("Failed to send message: " + e.getMessage());
        }
    }

    private void sendTextWithKeyboard(long chatId, String text, InlineKeyboardMarkup keyboard) {
        try {
            telegramClient.execute(SendMessage.builder()
                    .chatId(String.valueOf(chatId))
                    .text(text)
                    .replyMarkup(keyboard)
                    .build());
        } catch (TelegramApiException e) {
            System.err.println("Failed to send message with keyboard: " + e.getMessage());
        }
    }

    private void editMessage(long chatId, int messageId, String text, InlineKeyboardMarkup keyboard) {
        try {
            EditMessageText.EditMessageTextBuilder<?, ?> builder = EditMessageText.builder()
                    .chatId(String.valueOf(chatId))
                    .messageId(messageId)
                    .text(text);
            if (keyboard != null) {
                builder.replyMarkup(keyboard);
            }
            telegramClient.execute(builder.build());
        } catch (TelegramApiException e) {
            if (e.getMessage() == null || !e.getMessage().contains("message is not modified")) {
                System.err.println("Failed to edit message: " + e.getMessage());
            }
        }
    }

    private void sendDocument(long chatId, String fileName, byte[] content) {
        try {
            telegramClient.execute(SendDocument.builder()
                    .chatId(String.valueOf(chatId))
                    .document(new InputFile(new ByteArrayInputStream(content), fileName))
                    .build());
        } catch (TelegramApiException e) {
            System.err.println("Failed to send document: " + e.getMessage());
        }
    }

    private void deleteMessageQuietly(long chatId, int messageId) {
        try {
            telegramClient.execute(DeleteMessage.builder()
                    .chatId(String.valueOf(chatId))
                    .messageId(messageId)
                    .build());
        } catch (TelegramApiException ignored) {
        }
    }

    private void answerCallback(String callbackQueryId, String text) {
        try {
            telegramClient.execute(AnswerCallbackQuery.builder()
                    .callbackQueryId(callbackQueryId)
                    .text(text)
                    .build());
        } catch (TelegramApiException ignored) {
        }
    }

    @Override
    public void close() {
        workers.shutdownNow();
    }
}