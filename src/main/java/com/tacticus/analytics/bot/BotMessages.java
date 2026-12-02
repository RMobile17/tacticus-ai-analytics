package com.tacticus.analytics.bot;

import java.util.Locale;
import java.util.ResourceBundle;

public final class BotMessages {

    public static final String LANG_EN = "en";
    public static final String LANG_RU = "ru";

    private static final ResourceBundle EN_BUNDLE = ResourceBundle.getBundle("messages", Locale.ENGLISH);
    private static final ResourceBundle RU_BUNDLE = ResourceBundle.getBundle("messages", Locale.forLanguageTag("ru"));

    private BotMessages() {
    }

    public static String normalizeLang(String raw) {
        if (raw != null && raw.trim().toLowerCase(Locale.ROOT).startsWith("ru")) {
            return LANG_RU;
        }
        return LANG_EN;
    }

    public static String get(String lang, String key, Object... args) {
        ResourceBundle bundle = LANG_RU.equals(normalizeLang(lang)) ? RU_BUNDLE : EN_BUNDLE;
        String value = bundle.getString(key);
        for (int i = 0; i < args.length; i++) {
            value = value.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return value;
    }
}