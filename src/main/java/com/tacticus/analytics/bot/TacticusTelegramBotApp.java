package com.tacticus.analytics.bot;

import com.tacticus.analytics.TacticusBossKnowledgeGenerator;
import com.tacticus.analytics.common.DataPaths;
import com.tacticus.analytics.common.GameDataLoader;
import com.tacticus.analytics.common.GameDataLoader.StaticGameCatalog;
import org.telegram.telegrambots.client.okhttp.OkHttpTelegramClient;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.meta.generics.TelegramClient;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;

public class TacticusTelegramBotApp {

    public static void main(String[] args) throws Exception {
        BotConfig config = BotConfig.load();
        DataPaths paths = DataPaths.resolve();

        System.out.println("Preloading static Tacticus game catalog...");
        StaticGameCatalog staticCatalog = GameDataLoader.loadStaticCatalog(paths);

        System.out.println("Prebuilding Guild Raid bosses knowledge base...");
        String cachedBossesMarkdown = TacticusBossKnowledgeGenerator.generateMarkdown(paths);

        EmailSenderService emailSender = new EmailSenderService(config);
        Path emailsStorePath = paths.dataDir().resolve("bot_emails.properties");
        TelegramClient telegramClient = new OkHttpTelegramClient(config.botToken());

        CountDownLatch shutdownLatch = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(shutdownLatch::countDown, "bot-shutdown-hook"));

        try (SessionStore sessionStore = new SessionStore(emailsStorePath, config.sessionTtlMinutes());
                TacticusBotHandler handler = new TacticusBotHandler(
                        telegramClient, config, staticCatalog, cachedBossesMarkdown, emailSender, sessionStore);
                TelegramBotsLongPollingApplication botsApplication = new TelegramBotsLongPollingApplication()) {

            botsApplication.registerBot(config.botToken(), handler);
            System.out.println("Tacticus Telegram Bot started. Press Ctrl+C to stop.");
            shutdownLatch.await();
        }
    }
}