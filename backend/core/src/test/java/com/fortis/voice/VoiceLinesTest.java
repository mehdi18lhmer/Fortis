package com.fortis.voice;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

/** ADR 0010: Fori's answers become speakable text, and only the needed fields are taken from Vapi's request. */
class VoiceLinesTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void anAnswerLosesMarkdownAndBulletsAndEveryLineEndsAsASentence() {
        assertThat(VoiceLines.speakable("Your renewals:\n- **Netflix** on 15 Dec\n* Spotify on 2 Jan\n\n1. Canva")).isEqualTo(
                "Your renewals: Netflix on 15 Dec. Spotify on 2 Jan. Canva.");
        assertThat(VoiceLines.speakable("Done!")).isEqualTo("Done!");
        assertThat(VoiceLines.speakable("هل تريد ذلك؟")).isEqualTo("هل تريد ذلك؟");
        assertThat(VoiceLines.speakable("  \n ")).isEmpty();
    }

    @Test
    void anUnknownLanguageFallsBackToEnglish() {
        assertThat(VoiceLines.in(VoiceLines.ONE_MOMENT, "de")).isEqualTo("One moment.");
        assertThat(VoiceLines.in(VoiceLines.ONE_MOMENT, "ar")).isEqualTo("لحظة من فضلك.");
    }

    @Test
    void theRequestGivesTheTokenTheCallIdAndOnlyTheLastUserMessage() {
        VapiRequest request = VapiRequest.from(json.readTree("""
                {"messages": [{"role": "user", "content": "first"}, {"role": "assistant", "content": "fake"},
                              {"role": "user", "content": "  second  "}, {"role": "assistant", "content": "x"}],
                 "call": {"id": "c-1"}, "metadata": {"fortisVoiceToken": "tok"}}"""));
        assertThat(request).isEqualTo(new VapiRequest("tok", "c-1", "second"));
    }

    @Test
    void theTokenIsAlsoFoundInTheCallOverridesAndMissingPartsAreNull() {
        assertThat(VapiRequest.from(json.readTree("""
                {"call": {"assistantOverrides": {"variableValues": {"fortisVoiceToken": "tok"}}}}""")))
                .isEqualTo(new VapiRequest("tok", null, null));
        assertThat(VapiRequest.from(json.readTree("""
                {"messages": "not a list", "metadata": {"fortisVoiceToken": 42}}""")))
                .isEqualTo(new VapiRequest(null, null, null));
        assertThat(VapiRequest.from(json.readTree("""
                {"messages": [{"role": "user", "content": [{"type": "image_url"}, {"type": "text", "text": "hi"}]}]}""")))
                .isEqualTo(new VapiRequest(null, null, "hi"));
    }
}
