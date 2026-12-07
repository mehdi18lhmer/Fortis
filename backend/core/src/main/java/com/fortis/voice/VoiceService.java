package com.fortis.voice;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fortis.chat.ChatRateLimitedException;
import com.fortis.chat.ChatReply;
import com.fortis.chat.ChatRequest;
import com.fortis.chat.ChatService;
import com.fortis.chat.ChatSessionNotFoundException;
import com.fortis.consent.ConsentGate;

/**
 * Talking to Fori in a Vapi voice call (ADR 0010). Vapi only turns speech into text and back. Every
 * spoken question is answered by the SAME {@link ChatService#ask} as a typed one: same read-only tools,
 * same user scoping, same refusals and fallback, same hourly limit, same kept conversation.
 *
 * 1. {@link #start}: the logged-in app asks for a call. Needs the VOICE / CHAT consent. Returns a random
 *    one-call token; only its SHA-256 hash is stored.
 * 2. {@link #prepare}: Vapi sends a question with that token. Find the user, tie the token to Vapi's call id
 *    on the first question. Quick: no AI call here.
 * 3. {@link #answer}: ask Fori, outside any transaction, and return the text to speak.
 */
@Service
public class VoiceService {

    static final String CONSENT_SOURCE = "VOICE";
    static final String CONSENT_PURPOSE = "CHAT";
    /** Same bound as a typed question (ChatRequest). */
    static final int MAX_QUESTION_CHARS = 2000;
    private static final Pattern VAPI_CALL_ID = Pattern.compile("^[A-Za-z0-9_-]{1,100}$");
    private static final Pattern TOKEN_FORMAT = Pattern.compile("^[A-Za-z0-9_-]{43}$");

    private static final Logger log = LoggerFactory.getLogger(VoiceService.class);

    private final VoiceRepository calls;
    private final ChatService chat;
    private final ConsentGate consents;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final boolean enabled;
    private final byte[] vapiSecret;
    private final Duration callTtl;
    private final int maxCallsPerHour;

    public VoiceService(VoiceRepository calls, ChatService chat, ConsentGate consents, TransactionTemplate tx, Clock clock,
            @Value("${fortis.voice.enabled:false}") boolean enabled,
            @Value("${fortis.voice.vapi-secret:}") String vapiSecret,
            @Value("${fortis.voice.call-ttl:PT15M}") Duration callTtl,
            @Value("${fortis.voice.max-calls-per-hour:10}") int maxCallsPerHour) {
        this.calls = calls;
        this.chat = chat;
        this.consents = consents;
        this.tx = tx;
        this.clock = clock;
        this.enabled = enabled;
        this.vapiSecret = vapiSecret == null ? new byte[0] : vapiSecret.strip().getBytes(StandardCharsets.UTF_8);
        this.callTtl = callTtl;
        this.maxCallsPerHour = maxCallsPerHour;
    }

    /** On only with the flag AND a Vapi secret: without the secret no Vapi request could ever be accepted. */
    boolean available() {
        return enabled && vapiSecret.length > 0;
    }

    /**
     * POST /v1/voice/calls.
     *
     * @throws VoiceExceptions.VoiceUnavailable           if voice is off or not configured (503)
     * @throws com.fortis.consent.ConsentRequiredException without the VOICE / CHAT consent (403)
     * @throws ChatSessionNotFoundException                if sessionId is not this user's or expired (404)
     * @throws VoiceExceptions.VoiceRateLimited            after too many calls this hour (429)
     */
    public VoiceCallStarted start(UUID userId, VoiceCallRequest request) {
        if (!available()) {
            throw new VoiceExceptions.VoiceUnavailable();
        }
        return tx.execute(status -> {
            calls.lockUser(userId);
            // Checked on every call, inside the transaction: a revoked consent stops new calls at once (§19.1).
            consents.requireActive(userId, CONSENT_SOURCE, CONSENT_PURPOSE);
            Instant now = clock.instant();
            if (calls.callsSince(userId, now.minus(Duration.ofHours(1))) >= maxCallsPerHour) {
                throw new VoiceExceptions.VoiceRateLimited();
            }
            if (request.sessionId() != null && !calls.ownsLiveChat(userId, request.sessionId(), now)) {
                throw new ChatSessionNotFoundException();
            }
            byte[] secret = new byte[32];
            random.nextBytes(secret);
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
            Instant expiresAt = now.plus(callTtl);
            calls.insert(userId, sha256(token), request.sessionId(), request.language(), now, expiresAt);
            return new VoiceCallStarted(token, expiresAt);
        });
    }

    /** True if the Authorization header is "Bearer <the Vapi custom-llm secret>". Constant-time. */
    boolean isVapi(String authorization) {
        if (!available() || authorization == null || !authorization.startsWith("Bearer ")) {
            return false;
        }
        byte[] given = authorization.substring("Bearer ".length()).strip().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(sha256(given), sha256(vapiSecret));
    }

    /** What to do with one Vapi request: speak a fixed line at once, or ask Fori. */
    sealed interface Prepared permits Say, Ask {
    }

    /** Speak this and stop: nothing was asked or saved. */
    record Say(String text) implements Prepared {
    }

    /** Ask Fori this question for this user, in this conversation (null = start one). */
    record Ask(UUID callId, UUID userId, UUID chatSessionId, String language, String question) implements Prepared {
    }

    /** Step 2: finds the user behind the token. Quick, no AI call. */
    Prepared prepare(VapiRequest request) {
        if (request.voiceToken() == null || !TOKEN_FORMAT.matcher(request.voiceToken()).matches()) {
            log.warn("voice: request without a valid voice token");
            return new Say(VoiceLines.NOT_CONNECTED);
        }
        String vapiCallId = request.vapiCallId() != null && VAPI_CALL_ID.matcher(request.vapiCallId()).matches()
                ? request.vapiCallId() : null;
        if (vapiCallId == null) return new Say(VoiceLines.NOT_CONNECTED);
        Optional<Prepared> prepared = tx.execute(status -> {
            Optional<VoiceRepository.Call> found = calls.lockByTokenHash(sha256(request.voiceToken()));
            if (found.isEmpty()) {
                log.warn("voice: unknown voice token");
                return Optional.<Prepared>empty();
            }
            VoiceRepository.Call call = found.get();
            if (!consents.isActive(call.userId(), CONSENT_SOURCE, CONSENT_PURPOSE)) {
                return Optional.<Prepared>empty();
            }
            if (!clock.instant().isBefore(call.expiresAt())) {
                log.warn("voice: expired voice token");
                return Optional.<Prepared>empty();
            }
            if (call.vapiCallId() != null && !call.vapiCallId().equals(vapiCallId)) {
                // The token was already used by another Vapi call: someone copied it.
                log.warn("voice: voice token used by another call");
                return Optional.<Prepared>empty();
            }
            if (call.vapiCallId() == null && vapiCallId != null) {
                calls.bindVapiCall(call.id(), vapiCallId);
            }
            String question = request.question();
            if (question == null) {
                return Optional.<Prepared>of(new Say(VoiceLines.in(VoiceLines.NOT_HEARD, call.language())));
            }
            if (question.length() > MAX_QUESTION_CHARS) {
                question = question.substring(0, MAX_QUESTION_CHARS);
            }
            return Optional.<Prepared>of(new Ask(call.id(), call.userId(), call.chatSessionId(), call.language(), question));
        });
        return prepared.orElseGet(() -> new Say(VoiceLines.NOT_CONNECTED));
    }

    /** Step 3: Fori answers, through the same chat as a typed question. Returns the text to speak. */
    String answer(Ask ask) {
        // Streaming starts after prepare's transaction ends; consent may have been revoked meanwhile.
        if (!Boolean.TRUE.equals(tx.execute(status ->
                consents.isActive(ask.userId(), CONSENT_SOURCE, CONSENT_PURPOSE)))) {
            return VoiceLines.NOT_CONNECTED;
        }
        ChatReply reply;
        try {
            reply = askChat(ask, ask.chatSessionId());
        } catch (ChatSessionNotFoundException e) {
            // The conversation was deleted ("New chat") or expired during the call: start a new one.
            reply = askChat(ask, null);
        } catch (ChatRateLimitedException e) {
            return VoiceLines.in(VoiceLines.TOO_MANY_QUESTIONS, ask.language());
        }
        // Revocation while the model was working must withhold the private spoken answer.
        if (!Boolean.TRUE.equals(tx.execute(status ->
                consents.isActive(ask.userId(), CONSENT_SOURCE, CONSENT_PURPOSE)))) {
            return VoiceLines.NOT_CONNECTED;
        }
        UUID sessionId = reply.sessionId();
        tx.executeWithoutResult(status -> calls.recordQuestion(ask.callId(), ask.userId(), sessionId));
        if (reply.fallback()) {
            return VoiceLines.in(VoiceLines.CANNOT_ANSWER, ask.language());
        }
        String spoken = VoiceLines.speakable(reply.answer());
        return spoken.isEmpty() ? VoiceLines.in(VoiceLines.CANNOT_ANSWER, ask.language()) : spoken;
    }

    private ChatReply askChat(Ask ask, UUID chatSessionId) {
        return chat.ask(ask.userId(), new ChatRequest(chatSessionId, ask.question()));
    }

    String oneMoment(Ask ask) {
        return VoiceLines.in(VoiceLines.ONE_MOMENT, ask.language());
    }

    static byte[] sha256(String token) {
        return sha256(token.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
