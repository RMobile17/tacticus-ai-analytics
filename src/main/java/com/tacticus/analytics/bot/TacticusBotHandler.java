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
import org.telegram.telegrambots.meta.api.objects.message.MaybeInaccessibleMessage;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.TelegramClient;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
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
    private final ExecutorService workers;

    public TacticusBotHandler(
            TelegramClient telegramClient,
            BotConfig config,
            StaticGameCatalog staticCatalog,
            String cachedBossesMarkdown,
            EmailSenderService emailSender,
            SessionStore sessionStore) {
        this.telegramClient = telegramClient;
        this.config = config;
        this.staticCatalog = staticCatalog;
        this.cachedBossesMarkdown = cachedBossesMarkdown;
        this.emailSender = emailSender;
        this.sessionStore = sessionStore;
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

    private void handleTextMessage(Message message) {
        long chatId = message.getChatId();
        if (!config.isChatAllowed(chatId)) {
            sendText(chatId, "Доступ к этому боту ограничен.");
            return;
        }

        String text = message.getText().trim();
        int messageId = message.getMessageId();

        if (text.equalsIgnoreCase("/start")) {
            UserSession session = sessionStore.getOrCreate(chatId);
            session.clearSensitive();
            session.setState(State.WAIT_KEY);
            sendText(chatId,
                    "Привет! Я собираю базу знаний Warhammer 40,000: Tacticus для Google NotebookLM и отправляю её на Email.\n\n"
                            + "Шаг 1/3: отправь свой Tacticus API-ключ (scope: Player).\n"
                            + "Сообщение с ключом будет сразу удалено из чата, а сам ключ не сохраняется на диск.\n\n"
                            + "Быстрый запуск одной строкой:\n"
                            + "/generate <api_key> <email> [--unlocked-only|--all] [--with-bosses] [--format=md|txt] [--send-chat]\n\n"
                            + "Для отмены используй /cancel, справка — /help.");
            return;
        }

        if (text.equalsIgnoreCase("/help")) {
            sendText(chatId,
                    "Режимы работы:\n\n"
                            + "1) Пошаговый мастер — команда /start\n"
                            + "2) Быстрая генерация одной строкой:\n"
                            + "/generate <api_key> <email> [параметры]\n\n"
                            + "Доступные параметры:\n"
                            + "--unlocked-only  только открытые юниты (по умолчанию)\n"
                            + "--all            все персонажи и Машины Войны\n"
                            + "--with-bosses    добавить файл рейдовых боссов (tacticus_bosses_kb)\n"
                            + "--no-bosses      без файла боссов (по умолчанию)\n"
                            + "--format=md      расширение .md (по умолчанию)\n"
                            + "--format=txt     расширение .txt\n"
                            + "--send-chat      продублировать файлы прямо в чат Telegram\n\n"
                            + "Команда /cancel очищает текущую сессию и удаляет ключ из памяти.");
            return;
        }

        if (text.equalsIgnoreCase("/cancel")) {
            sessionStore.clear(chatId);
            sendText(chatId, "Сессия сброшена, ключ удалён из памяти. Для нового запуска нажми /start.");
            return;
        }

        if (text.toLowerCase().startsWith("/generate")) {
            deleteMessageQuietly(chatId, messageId);
            handleQuickGenerate(chatId, text);
            return;
        }

        UserSession session = sessionStore.getOrCreate(chatId);
        State state = session.getState();

        if (state == State.WAIT_KEY) {
            deleteMessageQuietly(chatId, messageId);
            handleApiKeyInput(chatId, session, text);
        } else if (state == State.WAIT_EMAIL) {
            handleEmailInput(chatId, session, text);
        } else if (state == State.CONFIG_PARAMS) {
            sendText(chatId, "Выбери параметры кнопками выше или нажми /cancel для отмены.");
        } else {
            sendText(chatId, "Нажми /start, чтобы начать, или /help для списка команд.");
        }
    }

    private void handleApiKeyInput(long chatId, UserSession session, String apiKey) {
        if (apiKey.contains(" ") || apiKey.length() < 10) {
            sendText(chatId,
                    "Похоже на некорректный API-ключ. Отправь ключ одной строкой без пробелов или нажми /cancel.");
            return;
        }

        sendText(chatId, "Ключ получен (сообщение удалено). Проверяю доступ к Tacticus API...");

        workers.submit(() -> {
            try {
                PlayerApiResponse playerData = TacticusApiDownloader.fetchPlayerData(apiKey);
                session.setApiKey(apiKey);
                session.setCachedPlayerData(playerData);
                session.setState(State.WAIT_EMAIL);

                PlayerDetails details = playerData.player().details();
                String playerInfo = details != null
                        ? details.name() + " (Power Level " + details.powerLevel() + ")"
                        : "профиль подтверждён";

                String savedEmail = sessionStore.getSavedEmail(chatId);
                String prompt = "Ключ подтверждён: " + playerInfo + ".\n\nШаг 2/3: введи Email для отправки файла.";
                if (savedEmail != null && !savedEmail.isBlank()) {
                    InlineKeyboardMarkup markup = InlineKeyboardMarkup.builder()
                            .keyboardRow(new InlineKeyboardRow(
                                    InlineKeyboardButton.builder()
                                            .text("Использовать " + savedEmail)
                                            .callbackData("use_saved_email")
                                            .build()))
                            .build();
                    sendTextWithKeyboard(chatId, prompt, markup);
                } else {
                    sendText(chatId, prompt);
                }
            } catch (ApiRequestException e) {
                sendText(chatId,
                        "Ошибка проверки ключа: " + e.getMessage() + "\nОтправь корректный ключ или нажми /cancel.");
            } catch (Exception e) {
                sendText(chatId, "Не удалось связаться с Tacticus API: " + e.getMessage());
            }
        });
    }

    private void handleEmailInput(long chatId, UserSession session, String email) {
        if (!EMAIL_PATTERN.matcher(email).matches()) {
            sendText(chatId,
                    "Некорректный формат Email. Попробуй снова (например, name@example.com) или нажми /cancel.");
            return;
        }
        session.setEmail(email);
        sessionStore.saveEmail(chatId, email);
        session.setState(State.CONFIG_PARAMS);
        sendTextWithKeyboard(chatId, buildConfigText(session), buildConfigKeyboard(session));
    }

    private void handleQuickGenerate(long chatId, String commandText) {
        String[] tokens = commandText.trim().split("\\s+");
        if (tokens.length < 3) {
            sendText(chatId,
                    "Формат команды:\n/generate <api_key> <email> [--unlocked-only|--all] [--with-bosses] [--format=md|txt] [--send-chat]");
            return;
        }

        String apiKey = tokens[1];
        String email = tokens[2];
        if (!EMAIL_PATTERN.matcher(email).matches()) {
            sendText(chatId, "Некорректный Email в команде: " + email);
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
                            sendText(chatId, "Неизвестный формат: " + value + ". Доступны md или txt.");
                            return;
                        }
                    } else {
                        sendText(chatId, "Неизвестный параметр: " + tokens[i] + ". Справка: /help");
                        return;
                    }
                }
            }
        }

        sessionStore.saveEmail(chatId, email);
        sendText(chatId, "Команда принята (сообщение с ключом удалено). Загружаю данные и формирую базу знаний...");

        final boolean finalUnlockedOnly = unlockedOnly;
        final boolean finalIncludeBosses = includeBosses;
        final String finalFormat = format;
        final boolean finalSendToChat = sendToChat;

        workers.submit(() -> {
            try {
                PlayerApiResponse playerData = TacticusApiDownloader.fetchPlayerData(apiKey);
                executeGenerationAndDelivery(
                        chatId,
                        playerData,
                        email,
                        finalUnlockedOnly,
                        finalIncludeBosses,
                        finalFormat,
                        finalSendToChat);
            } catch (ApiRequestException e) {
                sendText(chatId, "Ошибка Tacticus API: " + e.getMessage());
            } catch (Exception e) {
                sendText(chatId, "Ошибка при генерации или отправке: " + e.getMessage());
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
        if (!config.isChatAllowed(chatId)) {
            answerCallback(callbackQuery.getId(), "Доступ ограничен");
            return;
        }

        String data = callbackQuery.getData();
        UserSession session = sessionStore.getOrCreate(chatId);

        switch (data) {
            case "use_saved_email" -> {
                String saved = sessionStore.getSavedEmail(chatId);
                if (saved == null || saved.isBlank() || session.getCachedPlayerData() == null) {
                    answerCallback(callbackQuery.getId(), "Сессия истекла, нажми /start");
                    return;
                }
                session.setEmail(saved);
                session.setState(State.CONFIG_PARAMS);
                answerCallback(callbackQuery.getId(), "Email выбран");
                editMessage(chatId, messageId, buildConfigText(session), buildConfigKeyboard(session));
            }
            case "toggle_unlocked" -> {
                session.setUnlockedOnly(!session.isUnlockedOnly());
                answerCallback(callbackQuery.getId(), "Обновлено");
                editMessage(chatId, messageId, buildConfigText(session), buildConfigKeyboard(session));
            }
            case "toggle_bosses" -> {
                session.setIncludeBosses(!session.isIncludeBosses());
                answerCallback(callbackQuery.getId(), "Обновлено");
                editMessage(chatId, messageId, buildConfigText(session), buildConfigKeyboard(session));
            }
            case "toggle_format" -> {
                session.setFileFormat("md".equals(session.getFileFormat()) ? "txt" : "md");
                answerCallback(callbackQuery.getId(), "Обновлено");
                editMessage(chatId, messageId, buildConfigText(session), buildConfigKeyboard(session));
            }
            case "toggle_chat" -> {
                session.setSendToChat(!session.isSendToChat());
                answerCallback(callbackQuery.getId(), "Обновлено");
                editMessage(chatId, messageId, buildConfigText(session), buildConfigKeyboard(session));
            }
            case "cancel" -> {
                sessionStore.clear(chatId);
                answerCallback(callbackQuery.getId(), "Отменено");
                editMessage(chatId, messageId,
                        "Операция отменена, ключ удалён из памяти. Для нового запуска нажми /start.", null);
            }
            case "run" -> {
                PlayerApiResponse playerData = session.getCachedPlayerData();
                String email = session.getEmail();
                if (playerData == null || email == null) {
                    answerCallback(callbackQuery.getId(), "Сессия истекла, нажми /start");
                    return;
                }
                boolean unlockedOnly = session.isUnlockedOnly();
                boolean includeBosses = session.isIncludeBosses();
                String format = session.getFileFormat();
                boolean sendToChat = session.isSendToChat();

                session.clearSensitive();
                answerCallback(callbackQuery.getId(), "Запускаю генерацию...");
                editMessage(chatId, messageId, "Генерирую базу знаний и отправляю на " + email + "...", null);

                workers.submit(() -> {
                    try {
                        executeGenerationAndDelivery(
                                chatId,
                                playerData,
                                email,
                                unlockedOnly,
                                includeBosses,
                                format,
                                sendToChat);
                    } catch (Exception e) {
                        sendText(chatId, "Ошибка при генерации или отправке: " + e.getMessage());
                    }
                });
            }
            default -> answerCallback(callbackQuery.getId(), "");
        }
    }

    private void executeGenerationAndDelivery(
            long chatId,
            PlayerApiResponse playerData,
            String email,
            boolean unlockedOnly,
            boolean includeBosses,
            String format,
            boolean sendToChat) throws Exception {
        LoadedGameData loaded = GameDataLoader.bindPlayerData(staticCatalog, playerData);
        String rosterMd = TacticusKnowledgeGenerator.generateMarkdown(loaded, unlockedOnly);

        String ext = "txt".equalsIgnoreCase(format) ? "txt" : "md";
        String mimeType = "txt".equals(ext) ? "text/plain; charset=UTF-8" : "text/markdown; charset=UTF-8";

        List<Attachment> attachments = new ArrayList<>();
        attachments.add(new Attachment(
                "tacticus_notebooklm_kb." + ext,
                rosterMd.getBytes(StandardCharsets.UTF_8),
                mimeType));

        if (includeBosses && cachedBossesMarkdown != null && !cachedBossesMarkdown.isBlank()) {
            attachments.add(new Attachment(
                    "tacticus_bosses_kb." + ext,
                    cachedBossesMarkdown.getBytes(StandardCharsets.UTF_8),
                    mimeType));
        }

        String playerName = loaded.playerDetails() != null ? loaded.playerDetails().name() : "Player";
        String subject = "Tacticus Knowledge Base — " + playerName;
        String body = "Ваш актуальный файл базы знаний Warhammer 40,000: Tacticus для Google NotebookLM во вложении.\n\n"
                + "Профиль: " + playerName + "\n"
                + "Открыто юнитов: " + loaded.matchedPlayerUnits() + " / " + loaded.heroesById().size() + "\n"
                + "Режим выгрузки: " + (unlockedOnly ? "только открытые юниты" : "все юниты") + "\n"
                + "База боссов: " + (includeBosses ? "включена" : "не включена") + "\n";

        emailSender.sendReport(email, subject, body, attachments);

        if (sendToChat) {
            for (Attachment attachment : attachments) {
                sendDocument(chatId, attachment.fileName(), attachment.content());
            }
        }

        sendText(chatId,
                "Готово! Файлы (" + attachments.size() + " шт.) отправлены на " + email
                        + (sendToChat ? " и продублированы в чат." : ".")
                        + "\nAPI-ключ удалён из памяти.");
    }

    private String buildConfigText(UserSession session) {
        PlayerDetails details = session.getCachedPlayerData() != null
                && session.getCachedPlayerData().player() != null
                        ? session.getCachedPlayerData().player().details()
                        : null;
        String playerLine = details != null
                ? details.name() + " (Power Level " + details.powerLevel() + ")"
                : "Подтверждён";

        return "Шаг 3/3: настрой параметры и нажми «Сформировать и отправить».\n\n"
                + "Аккаунт: " + playerLine + "\n"
                + "Email: " + session.getEmail() + "\n"
                + "Ростер: " + (session.isUnlockedOnly() ? "Только открытые юниты" : "Все юниты в игре") + "\n"
                + "Рейдовые боссы: " + (session.isIncludeBosses() ? "Да (2-й файл)" : "Нет") + "\n"
                + "Формат файлов: ." + session.getFileFormat() + "\n"
                + "Дублировать в Telegram: " + (session.isSendToChat() ? "Да" : "Нет");
    }

    private InlineKeyboardMarkup buildConfigKeyboard(UserSession session) {
        return InlineKeyboardMarkup.builder()
                .keyboardRow(new InlineKeyboardRow(
                        InlineKeyboardButton.builder()
                                .text((session.isUnlockedOnly() ? "✅ " : "🌐 ")
                                        + (session.isUnlockedOnly() ? "Только открытые" : "Все юниты"))
                                .callbackData("toggle_unlocked")
                                .build()))
                .keyboardRow(new InlineKeyboardRow(
                        InlineKeyboardButton.builder()
                                .text((session.isIncludeBosses() ? "✅ " : "❌ ") + "Рейдовые боссы")
                                .callbackData("toggle_bosses")
                                .build()))
                .keyboardRow(new InlineKeyboardRow(
                        InlineKeyboardButton.builder()
                                .text("Формат: ." + session.getFileFormat())
                                .callbackData("toggle_format")
                                .build(),
                        InlineKeyboardButton.builder()
                                .text((session.isSendToChat() ? "✅ " : "❌ ") + "В чат")
                                .callbackData("toggle_chat")
                                .build()))
                .keyboardRow(new InlineKeyboardRow(
                        InlineKeyboardButton.builder()
                                .text("🚀 Сформировать и отправить")
                                .callbackData("run")
                                .build()))
                .keyboardRow(new InlineKeyboardRow(
                        InlineKeyboardButton.builder()
                                .text("❌ Отмена")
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