// Chat with Fori (ARCHITECTURE.md §8.5, §12 item 11; ADR 0009), opened from the centre button of the tab bar.
// Answers come from the backend's Chatbot Agent, which may only read the signed-in user's own Fortis facts:
// subscriptions, renewals, the value check, verified official prices, receipts waiting for review,
// suggestions, spending and what the agents did lately. Chat is never required to use Fortis.
//
// ADR 0009:
//   - the conversation is kept: the latest one loads when the chat opens; "New chat" deletes it.
//   - buttons under an answer let the user ask another agent to work (a price check, the review screen).
//     The backend chooses them by fixed rules; only the user's tap starts anything.
//   - voice: the phone listens (on-device recognition only) and Fori reads answers out loud.
import type { ApiChatAction } from "@fortis/contracts";
import * as Speech from "expo-speech";
import { useRouter } from "expo-router";
import { useCallback, useEffect, useReducer, useRef, useState } from "react";
import { Alert, KeyboardAvoidingView, Platform, ScrollView, StyleSheet, TextInput, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { ApiError } from "../src/api/client";
import { useApiSession } from "../src/api/session";
import { Fori } from "../src/components/fori/Fori";
import { Icon } from "../src/components/Icon";
import { haptic, Tap } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { IconButton, PrimaryButton, ScreenHeader, SkyBackground, TopScrim } from "../src/components/ui";
import { askFori, deleteChat, fetchLatestChat } from "../src/features/chat/api";
import {
  MAX_MESSAGE_LENGTH, answerParts, canSend, chatErrorKey, chatReducer, foriPose, initialChat, type ChatItem, type ChatState,
} from "../src/features/chat/conversation";
import { listenOptions, recognizer, speakableText, speechLanguage, transcriptOf, voiceErrorKey } from "../src/features/chat/voice";
import { fetchPriceCheck, requestPriceCheck } from "../src/features/price-check/api";
import { getLanguage, t } from "../src/i18n";
import { colors } from "../src/theme";

const SUGGESTIONS = ["chat.suggestMonthly", "chat.suggestRenewals", "chat.suggestReview"] as const;

/** How often and how long the chat waits for a price check it started (the Research Agent takes ~10–120 s). */
const PRICE_POLL_MS = 4000;
const PRICE_WAIT_MS = 180_000;

const wait = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

function actionLabel(action: ApiChatAction): string {
  switch (action.type) {
    case "CHECK_OFFICIAL_PRICE":
      return action.label ? t("chat.actions.checkPrice", { provider: action.label }) : t("chat.actions.checkPriceGeneric");
    case "REVIEW_DISCOVERIES":
      return t("chat.actions.review", { count: action.count });
    case "ADD_RECEIPT":
      return t("chat.actions.addReceipt");
  }
}

const WORK_TEXT = { working: "chat.work.checking", done: "chat.work.done", failed: "chat.work.failed", rateLimited: "chat.work.rateLimited" } as const;

function Bubble({ item, speaking, onSpeak, onAction }: {
  item: ChatItem;
  speaking: boolean;
  onSpeak: (item: Extract<ChatItem, { role: "fori" }>) => void;
  onAction: (messageId: string, action: ApiChatAction) => void;
}) {
  if (item.role === "user") {
    return (
      <View style={[styles.bubble, styles.user]}>
        <T size={15} lh={1.45} color={colors.white}>{item.text}</T>
      </View>
    );
  }
  if (item.role === "error") {
    return (
      <View style={[styles.bubble, styles.error]} accessibilityRole="alert">
        <T size={14} lh={1.45} color={colors.danger}>{t(item.key)}</T>
      </View>
    );
  }
  if (item.role === "work") {
    const done = item.state === "done";
    return (
      <View style={styles.work} accessibilityLiveRegion="polite">
        <Icon name={done ? "check" : item.state === "working" ? "search" : "info"} size={16} color={done ? colors.primary : colors.ink3} />
        <T size={13} lh={1.4} color={colors.ink3} style={{ flex: 1 }}>{t(WORK_TEXT[item.state], { provider: item.provider })}</T>
      </View>
    );
  }
  return (
    <View style={styles.foriBlock}>
      <View style={[styles.bubble, styles.fori]}>
        <T size={15} lh={1.45} color={item.text === null ? colors.ink3 : colors.ink}>
          {item.text === null
            ? t("chat.fallback")
            : answerParts(item.text).map((part, i) => (part.bold ? <T key={i} size={15} lh={1.45} weight="semibold">{part.text}</T> : part.text))}
        </T>
        <View style={styles.bubbleFoot}>
          {item.tools.length > 0 ? (
            <T size={12} lh={1.4} color={colors.muted} style={{ flex: 1 }}>
              {t("chat.basedOn", { facts: item.tools.map((key) => t(key)).join(" · ") })}
            </T>
          ) : <View style={{ flex: 1 }} />}
          {item.text !== null ? (
            <Tap
              onPress={() => onSpeak(item)}
              haptics="selection"
              hitSlop={10}
              accessibilityRole="button"
              accessibilityLabel={speaking ? t("chat.voice.stop") : t("chat.voice.speak")}
              accessibilityState={{ selected: speaking }}
            >
              <Icon name={speaking ? "pause" : "speaker"} size={18} color={speaking ? colors.primary : colors.muted} />
            </Tap>
          ) : null}
        </View>
      </View>
      {item.actions.map((action) => (
        <Tap
          key={`${action.type}-${action.subscriptionId ?? ""}`}
          onPress={() => onAction(item.id, action)}
          haptics="selection"
          style={styles.action}
          accessibilityRole="button"
        >
          <Icon name={action.type === "CHECK_OFFICIAL_PRICE" ? "search" : action.type === "ADD_RECEIPT" ? "plus" : "checkDouble"} size={16} color={colors.primary} />
          <T size={14} weight="medium" color={colors.primary} style={{ flexShrink: 1 }}>{actionLabel(action)}</T>
        </Tap>
      ))}
    </View>
  );
}

export default function Chat() {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const { status, session } = useApiSession();
  const [state, dispatch] = useReducer(chatReducer, initialChat);
  const [text, setText] = useState("");
  const [speakingId, setSpeakingId] = useState<string | null>(null);
  const [listening, setListening] = useState(false);
  const scroll = useRef<ScrollView>(null);
  const ids = useRef(0);
  // The latest state for async work (a price check, a voice answer) that outlives the render it started in.
  const latest = useRef<ChatState>(state);
  useEffect(() => {
    latest.current = state;
  }, [state]);
  // Drops an answer that arrives after the screen closed. Set again on every mount: React may run this
  // effect's cleanup and then the effect again (Fast Refresh, Strict Mode) while the screen stays open.
  const mounted = useRef(false);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
      Speech.stop();
      recognizer()?.abort();
    };
  }, []);

  const nextId = useCallback((prefix: string) => `${prefix}-${++ids.current}`, []);
  const close = () => (router.canGoBack() ? router.back() : router.replace("/home"));

  // ---- the kept conversation ----
  useEffect(() => {
    if (status !== "signedIn") return;
    const controller = new AbortController();
    fetchLatestChat(session, controller.signal)
      .then((history) => dispatch({ type: "load", history }))
      .catch(() => {
        if (!controller.signal.aborted) dispatch({ type: "loadFailed", id: nextId("e") });
      });
    return () => controller.abort();
  }, [status, session, nextId]);

  // ---- Fori speaks ----
  const speak = useCallback((id: string, answer: string) => {
    Speech.stop();
    setSpeakingId(id);
    const done = () => {
      if (mounted.current) setSpeakingId((current) => (current === id ? null : current));
    };
    Speech.speak(speakableText(answer), { language: speechLanguage(getLanguage()), onDone: done, onStopped: done, onError: done });
  }, []);

  const toggleSpeak = (item: Extract<ChatItem, { role: "fori" }>) => {
    if (speakingId === item.id) {
      Speech.stop();
      setSpeakingId(null);
    } else if (item.text) {
      speak(item.id, item.text);
    }
  };

  // ---- asking ----
  // `afterWork`: asked by the app right after an agent finished; `latest` may not have caught up with
  // that yet, so only the reducer's own check (one question at a time) applies.
  const ask = useCallback(async (question: string, options: { spoken?: boolean; afterWork?: boolean } = {}) => {
    const now = latest.current;
    if (!canSend(question, !options.afterWork && (now.pending || now.working))) return;
    haptic("light");
    setText("");
    dispatch({ type: "send", id: nextId("q"), text: question });
    try {
      const reply = await askFori(session, { sessionId: latest.current.sessionId, message: question.trim() });
      if (!mounted.current) return;
      dispatch({ type: "reply", reply });
      // A question asked out loud gets its answer out loud: a voice conversation.
      if (options.spoken && !reply.fallback && reply.answer.trim()) speak(reply.messageId, reply.answer);
    } catch (error) {
      if (mounted.current) dispatch({ type: "fail", id: nextId("e"), key: chatErrorKey(error) });
    }
  }, [session, nextId, speak]);

  // ---- buttons: another agent works for the user ----
  const checkPrices = async (messageId: string, action: ApiChatAction) => {
    if (action.type !== "CHECK_OFFICIAL_PRICE") return;
    const provider = action.label ?? "";
    const id = nextId("w");
    dispatch({ type: "useAction", messageId, action });
    dispatch({ type: "workStart", id, provider });
    try {
      let check = await requestPriceCheck(session, action.subscriptionId);
      const until = Date.now() + PRICE_WAIT_MS;
      while (check.status === "CHECKING" && Date.now() < until) {
        await wait(PRICE_POLL_MS);
        if (!mounted.current) return;
        check = await fetchPriceCheck(session, action.subscriptionId);
      }
      if (!mounted.current) return;
      if (check.status === "CHECKING" || check.status === "FAILED") {
        dispatch({ type: "workEnd", id, state: "failed" });
        return;
      }
      dispatch({ type: "workEnd", id, state: "done" });
      // Fori explains what the Research Agent found, with the same rules as any answer.
      await ask(t("chat.work.followUp", { provider }), { afterWork: true });
    } catch (error) {
      if (mounted.current) {
        dispatch({ type: "workEnd", id, state: error instanceof ApiError && error.status === 429 ? "rateLimited" : "failed" });
      }
    }
  };

  const onAction = (messageId: string, action: ApiChatAction) => {
    switch (action.type) {
      case "CHECK_OFFICIAL_PRICE":
        void checkPrices(messageId, action);
        return;
      case "REVIEW_DISCOVERIES":
        router.push("/discoveries");
        return;
      case "ADD_RECEIPT":
        router.push("/add-receipt");
        return;
    }
  };

  // ---- New chat ----
  const newChat = () => {
    Alert.alert(t("chat.newChatTitle"), t("chat.newChatBody"), [
      { text: t("common.cancel"), style: "cancel" },
      {
        text: t("chat.newChatConfirm"),
        style: "destructive",
        onPress: async () => {
          Speech.stop();
          setSpeakingId(null);
          const sessionId = latest.current.sessionId;
          try {
            if (sessionId) await deleteChat(session, sessionId);
          } catch (error) {
            // Already gone (expired or deleted elsewhere) is fine; anything else: keep the chat and say so.
            if (!(error instanceof ApiError && error.kind === "NOT_FOUND")) {
              if (mounted.current) dispatch({ type: "notice", id: nextId("e"), key: chatErrorKey(error) });
              return;
            }
          }
          if (mounted.current) dispatch({ type: "reset" });
        },
      },
    ]);
  };

  // ---- the user speaks (on the phone only) ----
  const voice = recognizer();
  const heard = useRef("");
  const askRef = useRef(ask);
  useEffect(() => {
    askRef.current = ask;
  }, [ask]);
  useEffect(() => {
    if (!voice) return;
    const subs = [
      voice.addListener("result", (event) => {
        const words = transcriptOf(event);
        heard.current = words;
        if (mounted.current) setText(words);
      }),
      voice.addListener("error", (event) => {
        heard.current = "";
        if (!mounted.current) return;
        setListening(false);
        const key = voiceErrorKey(event.error);
        if (key) dispatch({ type: "notice", id: nextId("e"), key });
      }),
      voice.addListener("end", () => {
        if (!mounted.current) return;
        setListening(false);
        const words = heard.current;
        heard.current = "";
        if (words) void askRef.current(words, { spoken: true });
      }),
    ];
    return () => subs.forEach((s) => s.remove());
  }, [voice, nextId]);

  const toggleListening = async () => {
    if (!voice) return;
    if (listening) {
      voice.stop(); // "end" follows and sends what was heard
      return;
    }
    Speech.stop();
    setSpeakingId(null);
    const permission = await voice.requestPermissionsAsync();
    if (!mounted.current) return;
    if (!permission.granted) {
      dispatch({ type: "notice", id: nextId("e"), key: "chat.voice.denied" });
      return;
    }
    // Never let the phone send the voice to a server: without on-device recognition, voice stays off.
    if (!voice.supportsOnDeviceRecognition()) {
      dispatch({ type: "notice", id: nextId("e"), key: "chat.voice.notOnPhone" });
      return;
    }
    haptic("medium");
    heard.current = "";
    setText("");
    setListening(true);
    voice.start(listenOptions(getLanguage()));
  };

  const header = (
    <ScreenHeader
      title={t("chat.title")}
      left={<IconButton icon="close" label={t("common.close")} onPress={close} />}
      right={status === "signedIn" && state.items.length > 0 ? <IconButton icon="plus" label={t("chat.newChat")} onPress={newChat} /> : null}
    />
  );

  if (status === "loading") return <View style={styles.screen} />;

  if (status !== "signedIn") {
    return (
      <View style={[styles.screen, { paddingTop: insets.top + 12 }]}>
        <SkyBackground />
        <View style={styles.pad}>{header}</View>
        <View style={styles.signedOut}>
          <Fori pose="peek" size={110} accessibilityLabel={t("fori.a11y.peek")} />
          <T size={22} weight="bold" align="center" style={{ marginTop: 20 }} accessibilityRole="header">
            {t("chat.signInTitle")}
          </T>
          <T size={14} lh={1.5} color={colors.ink3} align="center" style={{ marginTop: 8 }}>
            {t("chat.signInBody")}
          </T>
          <PrimaryButton
            label={t("auth.logIn")}
            style={{ marginTop: 24, alignSelf: "stretch" }}
            onPress={() => router.push({ pathname: "/sign-up", params: { mode: "login" } })}
          />
        </View>
      </View>
    );
  }

  const pose = state.loaded ? foriPose(state) : "read";
  const empty = state.items.length === 0;
  const busy = state.pending || state.working;
  const sendable = canSend(text, busy) && !listening;

  return (
    <View style={styles.screen}>
      <SkyBackground height={260} />
      <KeyboardAvoidingView style={{ flex: 1 }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
        <ScrollView
          ref={scroll}
          style={{ flex: 1 }}
          contentContainerStyle={[styles.content, { paddingTop: insets.top + 12 }]}
          keyboardShouldPersistTaps="handled"
          keyboardDismissMode="interactive"
          onContentSizeChange={() => scroll.current?.scrollToEnd({ animated: true })}
        >
          {header}
          <View style={styles.hero}>
            <Fori pose={pose} size={empty ? 110 : 72} accessibilityLabel={t(`fori.a11y.${pose}`)} />
            {empty && state.loaded ? (
              <>
                <T size={22} weight="bold" align="center" style={{ marginTop: 18 }} accessibilityRole="header">
                  {t("chat.hello")}
                </T>
                <T size={14} lh={1.5} color={colors.ink3} align="center" style={{ marginTop: 6 }}>
                  {t("chat.intro")}
                </T>
              </>
            ) : null}
          </View>

          {empty && state.loaded ? (
            <View style={styles.suggestions}>
              {SUGGESTIONS.map((key) => (
                <Tap key={key} onPress={() => void ask(t(key))} haptics="selection" style={styles.suggestion} accessibilityRole="button">
                  <Icon name="sparkle" size={16} color={colors.primary} />
                  <T size={14} weight="medium" color={colors.primary} style={{ flex: 1 }}>{t(key)}</T>
                </Tap>
              ))}
            </View>
          ) : null}

          {!empty ? (
            <T size={12} lh={1.4} color={colors.muted} align="center" style={{ marginTop: 12 }}>{t("chat.keptNote")}</T>
          ) : null}

          <View style={styles.thread}>
            {state.items.map((item) => (
              <Bubble key={item.id} item={item} speaking={speakingId === item.id} onSpeak={toggleSpeak} onAction={onAction} />
            ))}
            {state.pending ? (
              <View style={[styles.bubble, styles.fori]} accessibilityLiveRegion="polite">
                <T size={14} color={colors.ink3}>{t("chat.thinking")}</T>
              </View>
            ) : null}
          </View>
        </ScrollView>

        <View style={[styles.composer, { paddingBottom: Math.max(insets.bottom, 12) }]}>
          <View style={styles.inputRow}>
            {voice ? (
              <Tap
                onPress={() => void toggleListening()}
                disabled={busy}
                haptics="none"
                pressScale={0.9}
                style={[styles.mic, listening && styles.micOn, busy && styles.sendOff]}
                accessibilityRole="button"
                accessibilityLabel={listening ? t("chat.voice.listening") : t("chat.voice.listen")}
                accessibilityState={{ selected: listening, disabled: busy }}
              >
                <Icon name="mic" size={20} color={listening ? colors.white : colors.primary} strokeWidth={2.2} />
              </Tap>
            ) : null}
            <TextInput
              value={text}
              onChangeText={setText}
              placeholder={listening ? t("chat.voice.listening") : t("chat.placeholder")}
              placeholderTextColor={colors.muted}
              style={styles.input}
              multiline
              editable={!listening}
              maxLength={MAX_MESSAGE_LENGTH}
              accessibilityLabel={t("chat.placeholder")}
            />
            <Tap
              onPress={() => void ask(text)}
              disabled={!sendable}
              haptics="none"
              pressScale={0.9}
              style={[styles.send, !sendable && styles.sendOff]}
              accessibilityLabel={t("chat.send")}
              accessibilityRole="button"
            >
              <Icon name="arrowUpRight" size={20} color={colors.white} strokeWidth={2.4} />
            </Tap>
          </View>
          <T size={11} lh={1.4} color={colors.muted} align="center" style={{ marginTop: 6 }}>
            {t("chat.disclaimer")}
          </T>
        </View>
      </KeyboardAvoidingView>
      <TopScrim />
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.canvas },
  pad: { paddingHorizontal: 20 },
  content: { paddingHorizontal: 20, paddingBottom: 16 },
  hero: { alignItems: "center", marginTop: 12 },
  suggestions: { gap: 10, marginTop: 24 },
  suggestion: {
    flexDirection: "row", alignItems: "center", gap: 10, paddingVertical: 14, paddingHorizontal: 16,
    borderRadius: 18, backgroundColor: colors.white, borderWidth: 1, borderColor: colors.primarySoft,
  },
  thread: { gap: 10, marginTop: 14 },
  bubble: { maxWidth: "86%", paddingVertical: 10, paddingHorizontal: 14, borderRadius: 20 },
  user: { alignSelf: "flex-end", backgroundColor: colors.primary, borderBottomRightRadius: 6 },
  foriBlock: { alignSelf: "flex-start", maxWidth: "86%", gap: 8 },
  fori: { alignSelf: "flex-start", maxWidth: "100%", backgroundColor: colors.white, borderBottomLeftRadius: 6 },
  bubbleFoot: { flexDirection: "row", alignItems: "flex-end", gap: 10, marginTop: 6 },
  action: {
    flexDirection: "row", alignItems: "center", gap: 8, alignSelf: "flex-start", paddingVertical: 10, paddingHorizontal: 14,
    borderRadius: 16, backgroundColor: colors.white, borderWidth: 1, borderColor: colors.primarySoft,
  },
  work: { flexDirection: "row", alignItems: "center", gap: 8, alignSelf: "stretch", paddingHorizontal: 6, paddingVertical: 4 },
  error: { alignSelf: "flex-start", backgroundColor: colors.dangerSoft, borderBottomLeftRadius: 6 },
  signedOut: { flex: 1, alignItems: "center", justifyContent: "center", paddingHorizontal: 28, paddingBottom: 80 },
  composer: { paddingHorizontal: 16, paddingTop: 10, backgroundColor: colors.canvas, borderTopWidth: 1, borderTopColor: colors.line },
  inputRow: { flexDirection: "row", alignItems: "flex-end", gap: 10 },
  input: {
    flex: 1, minHeight: 46, maxHeight: 140, paddingHorizontal: 16, paddingTop: 13, paddingBottom: 13,
    borderRadius: 23, backgroundColor: colors.white, color: colors.ink, fontSize: 15, fontFamily: "Inter_400Regular",
  },
  mic: {
    width: 46, height: 46, borderRadius: 23, alignItems: "center", justifyContent: "center",
    backgroundColor: colors.white, borderWidth: 1, borderColor: colors.primarySoft,
  },
  micOn: { backgroundColor: colors.danger, borderColor: colors.danger },
  send: { width: 46, height: 46, borderRadius: 23, alignItems: "center", justifyContent: "center", backgroundColor: colors.primary },
  sendOff: { backgroundColor: colors.primaryPale },
});
