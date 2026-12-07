package com.fortis.subscriptions;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Which services do the same job, for "possible duplicate" checks (ARCHITECTURE.md §1: "possible duplicate
 * plans"; §20: "version the mapping"). A fixed, reviewed list, never guessed by a model: a service that is not
 * listed has no category, and then Fortis says nothing about it.
 *
 * <p>Only services whose MAIN job is clearly the same are grouped. Bundles that only partly overlap (YouTube
 * Premium = ad-free video + music, Amazon Prime = shipping + video, Microsoft 365 = Office + storage) are left
 * out on purpose: calling them duplicates would be wrong more often than right.
 *
 * <p>Keys are the merchant name in lower case with only letters and digits ("Disney+" → "disneyplus", "Apple
 * Music" → "applemusic"), the same rule as the Research Agent's provider key. A longer name also matches when
 * it starts with a key of at least 5 characters ("spotifypremium" → "spotify").
 */
public final class ServiceCategories {

    /** Stored with every overlap notification, so a later change of the list can be traced. */
    public static final String VERSION = "service-categories-v1";

    public static final String MUSIC_STREAMING = "MUSIC_STREAMING";
    public static final String VIDEO_STREAMING = "VIDEO_STREAMING";
    public static final String CLOUD_STORAGE = "CLOUD_STORAGE";
    public static final String AI_ASSISTANT = "AI_ASSISTANT";

    private static final Map<String, String> BY_KEY = Map.ofEntries(
            Map.entry("spotify", MUSIC_STREAMING),
            Map.entry("applemusic", MUSIC_STREAMING),
            Map.entry("deezer", MUSIC_STREAMING),
            Map.entry("anghami", MUSIC_STREAMING),
            Map.entry("youtubemusic", MUSIC_STREAMING),
            Map.entry("amazonmusic", MUSIC_STREAMING),
            Map.entry("tidal", MUSIC_STREAMING),
            Map.entry("soundcloud", MUSIC_STREAMING),

            Map.entry("netflix", VIDEO_STREAMING),
            Map.entry("disneyplus", VIDEO_STREAMING),
            Map.entry("primevideo", VIDEO_STREAMING),
            Map.entry("amazonprimevideo", VIDEO_STREAMING),
            Map.entry("shahid", VIDEO_STREAMING),
            Map.entry("osnplus", VIDEO_STREAMING),
            Map.entry("starzplay", VIDEO_STREAMING),
            Map.entry("appletv", VIDEO_STREAMING),
            Map.entry("hbomax", VIDEO_STREAMING),
            Map.entry("paramountplus", VIDEO_STREAMING),

            Map.entry("icloud", CLOUD_STORAGE),
            Map.entry("googleone", CLOUD_STORAGE),
            Map.entry("dropbox", CLOUD_STORAGE),
            Map.entry("onedrive", CLOUD_STORAGE),

            Map.entry("chatgpt", AI_ASSISTANT),
            Map.entry("claude", AI_ASSISTANT),
            Map.entry("geminiadvanced", AI_ASSISTANT),
            Map.entry("googlegemini", AI_ASSISTANT),
            Map.entry("perplexity", AI_ASSISTANT),
            Map.entry("copilotpro", AI_ASSISTANT));

    /** Short English description of each job, for notifications and the chat. */
    private static final Map<String, String> JOB = Map.of(
            MUSIC_STREAMING, "music streaming",
            VIDEO_STREAMING, "video streaming",
            CLOUD_STORAGE, "cloud storage",
            AI_ASSISTANT, "an AI assistant");

    private static final int MIN_PREFIX = 5;

    private ServiceCategories() {
    }

    /** The service's key: lower case, letters and digits only. "Disney+" → "disneyplus". */
    public static String key(String merchant) {
        if (merchant == null) {
            return "";
        }
        return merchant.toLowerCase(Locale.ROOT).replace("+", "plus").replaceAll("[^a-z0-9]", "");
    }

    /** The category of a merchant name, or empty when the list does not know it. */
    public static Optional<String> categoryOf(String merchant) {
        String key = key(merchant);
        if (key.isEmpty()) {
            return Optional.empty();
        }
        String exact = BY_KEY.get(key);
        if (exact != null) {
            return Optional.of(exact);
        }
        // Longest matching key first, so "amazonprimevideo…" never falls back to a shorter key.
        return BY_KEY.entrySet().stream()
                .filter(e -> e.getKey().length() >= MIN_PREFIX && key.startsWith(e.getKey()))
                .max((a, b) -> Integer.compare(a.getKey().length(), b.getKey().length()))
                .map(Map.Entry::getValue);
    }

    /** "music streaming", "video streaming", ... */
    public static String job(String category) {
        return JOB.getOrDefault(category, category.toLowerCase(Locale.ROOT).replace('_', ' '));
    }
}
