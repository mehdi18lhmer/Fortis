package com.fortis.voice;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * What Fori says in a voice call besides its answers (ADR 0010): fixed lines in the call's language, and
 * an answer turned into text a voice can read.
 */
final class VoiceLines {

    private VoiceLines() {
    }

    /** Said at once while Fori works on the answer: Vapi needs words quickly, and silence sounds broken. */
    static final Map<String, String> ONE_MOMENT = Map.of(
            "en", "One moment.",
            "fr", "Un instant.",
            "ar", "لحظة من فضلك.");

    static final Map<String, String> NOT_HEARD = Map.of(
            "en", "Sorry, I didn't catch a question. Could you say it again?",
            "fr", "Désolé, je n'ai pas entendu de question. Pouvez-vous répéter ?",
            "ar", "عذرًا، لم أسمع سؤالًا. هل يمكنك أن تعيده؟");

    static final Map<String, String> TOO_MANY_QUESTIONS = Map.of(
            "en", "You've asked a lot of questions this hour. Please try again a bit later.",
            "fr", "Vous avez posé beaucoup de questions cette heure-ci. Réessayez un peu plus tard.",
            "ar", "لقد طرحت أسئلة كثيرة خلال هذه الساعة. حاول مرة أخرى بعد قليل.");

    /** Instead of the chat's English fallback text, in the call's language. */
    static final Map<String, String> CANNOT_ANSWER = Map.of(
            "en", "Sorry, I can't answer that right now. Your subscriptions are still up to date in the app.",
            "fr", "Désolé, je ne peux pas répondre pour l'instant. Vos abonnements restent à jour dans l'application.",
            "ar", "عذرًا، لا أستطيع الإجابة الآن. اشتراكاتك ما زالت محدّثة في التطبيق.");

    /** The call cannot be tied to a Fortis account (unknown, expired or other-call token). No language is known. */
    static final String NOT_CONNECTED =
            "Sorry, this call is not connected to your Fortis account. Please start the call again from the app.";

    static String in(Map<String, String> lines, String language) {
        return lines.getOrDefault(language, lines.get("en"));
    }

    private static final Pattern MARKUP = Pattern.compile("\\*\\*|__|`");
    private static final Pattern BULLET = Pattern.compile("^\\s*(?:[-*•]|\\d+[.)])\\s+");
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?؟:;…]$");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    /**
     * Fori's answer as one line a voice can read: no Markdown markers, no list bullets, and every line ends
     * as a sentence, so the voice pauses between "- Netflix 99 MAD" and "- Spotify 60 MAD".
     */
    static String speakable(String answer) {
        StringBuilder spoken = new StringBuilder();
        for (String line : MARKUP.matcher(answer).replaceAll("").split("\\R")) {
            String text = BULLET.matcher(line).replaceFirst("").strip();
            if (text.isEmpty()) {
                continue;
            }
            if (!spoken.isEmpty()) {
                spoken.append(' ');
            }
            spoken.append(text);
            if (!SENTENCE_END.matcher(text).find()) {
                spoken.append('.');
            }
        }
        return SPACES.matcher(spoken).replaceAll(" ").strip();
    }
}
