// Chat with Fori (ARCHITECTURE.md §8.5, §12 item 11; ADR 0009), opened from the centre button of the tab bar.
// Answers come from the backend's Chatbot Agent, which may only read the signed-in user's own Fortis facts:
// subscriptions, renewals, the value check, verified official prices, receipts waiting for review,
// suggestions, spending and what the agents did lately. Chat is never required to use Fortis.
//
// ADR 0009:
//   - the conversation is kept: the latest one loads when the chat opens; "New chat" deletes it.
//   - buttons under an answer let the user ask another agent to work (a price check, the review screen).
//     The backend chooses them by fixed rules; only the user's tap starts anything.
//
// ADR 0010: voice is a Vapi call. Vapi hears the user and speaks Fori's answers; the answers come from the same
// chat as typed questions and stay in this conversation. The first call asks for the voice consent.
import AsyncStorage from "@react-native-async-storage/async-storage";
import { ForiWelcome, ForiWaiting, ForiCallStage } from "../src/components/fori/experience";
import type { ApiChatAction } from "@fortis/contracts";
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
import { askFori, deleteChat, fetchLatestChat, startVoiceCall } from "../src/features/chat/api";
import {
  MAX_MESSAGE_LENGTH, answerParts, canSend, chatErrorKey, chatReducer, foriPose, initialChat, type ChatItem, type ChatState,
} from "../src/features/chat/conversation";
import {
  VoiceStartGate, VAPI_ASSISTANT_ID, VOICE_CONSENT, callErrorKey, callOverrides, createVoiceClient, hasVoiceConsent, voiceAvailable, type VoiceClient,
} from "../src/features/chat/voice";
import { grantConsent, listConsents } from "../src/features/consents/api";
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

/** A voice call with Fori: none, starting (consent, token, connecting), or on. */
type CallState = "idle" | "starting" | "live" | "ending";

const WORK_TEXT = { working: "chat.work.checking", done: "chat.work.done", failed: "chat.work.failed", rateLimited: "chat.work.rateLimited" } as const;

function Bubble({ item, onAction }: {
  item: ChatItem;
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
        {item.tools.length > 0 ? (
          <T size={12} lh={1.4} color={colors.muted} style={{ marginTop: 6 }}>
            {t("chat.basedOn", { facts: item.tools.map((key) => t(key)).join(" · ") })}
          </T>
        ) : null}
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
  const [showWelcome, setShowWelcome] = useState<boolean | null>(null);
  const [caption, setCaption] = useState("");
  const [captions, setCaptions] = useState(true);
  const [muted, setMuted] = useState(false);
  const [canMute, setCanMute] = useState(false);
  useEffect(() => {
    let active = true;
    AsyncStorage.getItem("fortis:fori-welcome:v1").then(value => { if (active) setShowWelcome(value !== "seen"); })
      .catch(() => { if (active) setShowWelcome(true); });
    return () => { active = false; };
  }, []);
  const enterChat = () => {
    setShowWelcome(false);
    void AsyncStorage.setItem("fortis:fori-welcome:v1", "seen").catch(() => undefined);
  };
  const [call, setCall] = useState<CallState>("idle");
  const [foriSpeaking, setForiSpeaking] = useState(false);
  const voice = useRef<VoiceClient | null>(null);
  // Keep cancelled SDK starts isolated until they settle; stale events cannot reach a new call.
  const callAttempt = useRef(new VoiceStartGate());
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
    const gate = callAttempt.current;
    return () => {
      mounted.current = false;
      gate.cancel();
      const client = voice.current;
      voice.current = null;
      if (client) {
        client.removeAllListeners();
        void client.stop();
      }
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

  // ---- asking ----
  // `afterWork`: asked by the app right after an agent finished; `latest` may not have caught up with
  // that yet, so only the reducer's own check (one question at a time) applies.
  const ask = useCallback(async (question: string, options: { afterWork?: boolean } = {}) => {
    const now = latest.current;
    if (!canSend(question, !options.afterWork && (now.pending || now.working))) return;
    haptic("light");
    setText("");
    dispatch({ type: "send", id: nextId("q"), text: question });
    try {
      const reply = await askFori(session, { sessionId: latest.current.sessionId, message: question.trim() });
      if (!mounted.current) return;
      dispatch({ type: "reply", reply });
    } catch (error) {
      if (mounted.current) dispatch({ type: "fail", id: nextId("e"), key: chatErrorKey(error) });
    }
  }, [session, nextId]);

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

  // ---- a voice call with Fori (ADR 0010) ----
  const canCall = voiceAvailable();

  /** After a call, the backend has the spoken questions and answers: show its conversation. */
  const reloadAfterCall = useCallback(() => {
    fetchLatestChat(session)
      .then((history) => {
        if (mounted.current) dispatch({ type: "reload", history });
      })
      .catch(() => {
        if (mounted.current) dispatch({ type: "notice", id: nextId("e"), key: "chat.errorHistory" });
      });
  }, [session, nextId]);

  const client = useCallback((attempt: number): VoiceClient | null => {
    // Each attempt owns its client. Late events and cleanup can never affect a newer call.
    voice.current?.removeAllListeners();
    voice.current = null;
    const created = createVoiceClient();
    if (!created) return null;
    setCanMute(typeof created.setMuted === "function");
    const current = () => mounted.current && voice.current === created && callAttempt.current.isCurrent(attempt);
    created.on("call-start", () => {
      if (current()) setCall("live");
    });
    created.on("message", message => {
      if (current() && message.type === "transcript" && typeof message.transcript === "string") setCaption(message.transcript);
    });
    created.on("speech-start", () => {
      if (current()) setForiSpeaking(true);
    });
    created.on("speech-end", () => {
      if (current()) setForiSpeaking(false);
    });
    created.on("call-end", () => {
      if (!current()) return;
      created.removeAllListeners();
      voice.current = null;
      callAttempt.current.cancel();
      setCall("idle");
      setForiSpeaking(false);
      reloadAfterCall();
    });
    created.on("error", (error) => {
      if (!current()) return;
      callAttempt.current.cancel();
      // The SDK reports a failed start here (it does not throw), and may stay "started" after one, so the next
      // call gets a fresh client.
      created.removeAllListeners();
      if (voice.current === created) voice.current = null;
      void Promise.resolve(created.stop()).catch(() => undefined);
      if (!mounted.current) return;
      setCall("idle");
      setForiSpeaking(false);
      dispatch({ type: "notice", id: nextId("e"), key: callErrorKey(error) });
    });
    voice.current = created;
    return created;
  }, [nextId, reloadAfterCall]);

  /** The voice consent, asked in plain words the first time. Resolves true once it is stored. */
  const voiceConsent = async (): Promise<boolean> => {
    if (!session) return false;
    if (hasVoiceConsent(await listConsents(session))) return true;
    const agreed = await new Promise<boolean>((resolve) => {
      Alert.alert(t("chat.call.consentTitle"), t("chat.call.consentBody"), [
        { text: t("common.cancel"), style: "cancel", onPress: () => resolve(false) },
        { text: t("chat.call.consentAgree"), onPress: () => resolve(true) },
      ], { cancelable: true, onDismiss: () => resolve(false) });
    });
    if (!agreed) return false;
    await grantConsent(session, VOICE_CONSENT);
    return true;
  };

  const startCall = async () => {
    if (call !== "idle" || state.pending || state.working) return;
    const attempt = callAttempt.current.begin();
    if (attempt === null) return;
    const vapi = client(attempt);
    if (!vapi) { callAttempt.current.finish(attempt); return; }
    haptic("medium");
    setMuted(false);
    setCaption("");
    setCall("starting");
    const stopped = () => !mounted.current || !callAttempt.current.isCurrent(attempt);
    try {
      if (!(await voiceConsent())) {
        if (mounted.current) setCall("idle");
        return;
      }
      if (stopped()) return;
      const language = getLanguage();
      const { voiceToken } = await startVoiceCall(session, { sessionId: latest.current.sessionId, language });
      if (stopped()) return;
      await vapi.start(VAPI_ASSISTANT_ID, callOverrides(voiceToken, language, t("chat.call.firstMessage")));
      if (stopped()) await vapi.stop();
    } catch (error) {
      if (stopped()) return;
      callAttempt.current.cancel();
      await Promise.resolve(vapi.stop()).catch(() => undefined);
      if (mounted.current) dispatch({ type: "notice", id: nextId("e"), key: callErrorKey(error) });
    } finally {
      callAttempt.current.finish(attempt);
      if (stopped()) {
        vapi.removeAllListeners();
        if (voice.current === vapi) voice.current = null;
        if (mounted.current) setCall("idle");
      }
    }
  };

  const endCall = () => {
    if (call === "ending") return;
    haptic("light");
    const wasStarting = call === "starting";
    callAttempt.current.cancel();
    const vapi = voice.current;
    voice.current = null;
    vapi?.removeAllListeners();
    setForiSpeaking(false);
    setCanMute(false);
    setCall("ending");
    // A pending start keeps the gate locked until its own finally block runs.
    void Promise.resolve(vapi?.stop()).catch(() => undefined).finally(() => {
      if (!wasStarting && mounted.current) {
        setCall("idle");
        reloadAfterCall();
      }
    });
  };

  const header = (
    <ScreenHeader
      title={t("chat.title")}
      left={<IconButton icon="close" label={t("common.close")} onPress={close} />}
      right={call === "idle" ? <View style={{ flexDirection: "row", gap: 6 }}>
        <IconButton icon="sparkle" label={t("experience.rateChat")} onPress={() => router.push("/fori-rating")} />
        <IconButton icon="shield" label={t("experience.privacyTitle")} onPress={() => router.push("/privacy")} />
        {status === "signedIn" && state.items.length > 0 ? <IconButton icon="plus" label={t("chat.newChat")} onPress={newChat} /> : null}
      </View> : null}
    />
  );

  if (status === "loading" || showWelcome === null) return <ForiWaiting />;
  if (showWelcome) return <ForiWelcome onContinue={enterChat} onClose={close} />;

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

  const inCall = call !== "idle";
  const pose = inCall ? (foriSpeaking ? "point" : "read") : state.loaded ? foriPose(state) : "read";
  const empty = state.items.length === 0;
  const busy = state.pending || state.working;
  const sendable = canSend(text, busy) && !inCall;

  if (inCall) return <ForiCallStage state={call} speaking={foriSpeaking} caption={caption} captions={captions}
        onCaptions={() => setCaptions(value => !value)} muted={muted}
        onMute={canMute ? () => { voice.current?.setMuted?.(!muted); setMuted(value => !value); } : undefined}
        onPrivacy={() => router.push("/privacy")} onEnd={endCall} />;

  return (
    <View style={styles.screen}>
      <View style={{ height: 180, backgroundColor: colors.primarySoft, position: "absolute", top: 0, left: 0, right: 0 }} />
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
              <Bubble key={item.id} item={item} onAction={onAction} />
            ))}
            {state.pending ? (
              <ForiWaiting compact label={t("chat.thinking")} />
            ) : null}
          </View>
        </ScrollView>

        <View style={[styles.composer, { paddingBottom: Math.max(insets.bottom, 12) }]}>
          {inCall ? (
            <View style={styles.callBar} accessibilityLiveRegion="polite">
              <View style={styles.callDot} />
              <T size={14} weight="medium" color={colors.ink} style={{ flex: 1 }}>
                {call === "ending" ? t("chat.call.ending") : call === "starting" ? t("chat.call.connecting") : foriSpeaking ? t("chat.call.speaking") : t("chat.call.listening")}
              </T>
              <Tap onPress={endCall} disabled={call === "ending"} haptics="none" style={styles.endCall} accessibilityRole="button" accessibilityLabel={t("chat.call.end")}>
                <T size={14} weight="semibold" color={colors.white}>{t("chat.call.end")}</T>
              </Tap>
            </View>
          ) : null}
          <View style={styles.inputRow}>
            {canCall ? (
              <Tap
                onPress={() => void startCall()}
                disabled={busy || inCall}
                haptics="none"
                pressScale={0.9}
                style={[styles.mic, (busy || inCall) && styles.sendOff]}
                accessibilityRole="button"
                accessibilityLabel={t("chat.call.start")}
                accessibilityState={{ disabled: busy || inCall }}
              >
                <Icon name="call" size={20} color={colors.primary} strokeWidth={2.2} />
              </Tap>
            ) : null}
            <TextInput
              value={text}
              onChangeText={setText}
              placeholder={inCall ? t("chat.call.typingOff") : t("chat.placeholder")}
              placeholderTextColor={colors.muted}
              style={styles.input}
              multiline
              editable={!inCall}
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
          <View style={styles.dock} accessibilityRole="tablist">
            <Tap onPress={() => scroll.current?.scrollTo({ y: 0, animated: true })} accessibilityRole="tab" accessibilityLabel={t("chat.title")} accessibilityState={{ selected: true }} style={styles.dockSelected}><Icon name="chat" size={23} color={colors.primary} /></Tap>
            {([
              ["subs", "tabs.subs", "/subscriptions"], ["bulb", "tabs.insights", "/insights"],
              ["bell", "alerts.title", "/alerts"], ["user", "tabs.profile", "/profile"],
            ] as const).map(([icon, label, route]) => <Tap key={route} disabled={inCall} onPress={() => router.replace(route)} accessibilityRole="tab" accessibilityLabel={t(label)} style={styles.dockItem}><Icon name={icon} size={23} color={colors.ink2} /></Tap>)}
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
  screen: { flex: 1, backgroundColor: colors.white },
  pad: { paddingHorizontal: 20 },
  content: { paddingHorizontal: 20, paddingBottom: 16 },
  hero: { alignItems: "center", marginTop: 16, paddingBottom: 10 },
  suggestions: { gap: 10, marginTop: 24 },
  suggestion: {
    flexDirection: "row", alignItems: "center", gap: 10, paddingVertical: 14, paddingHorizontal: 16,
    borderRadius: 18, backgroundColor: colors.white, borderWidth: 1, borderColor: colors.primarySoft,
  },
  thread: { gap: 10, marginTop: 14 },
  bubble: { maxWidth: "86%", paddingVertical: 10, paddingHorizontal: 14, borderRadius: 20 },
  user: { alignSelf: "flex-end", backgroundColor: colors.primary, borderBottomRightRadius: 6 },
  foriBlock: { alignSelf: "flex-start", maxWidth: "86%", gap: 8 },
  fori: { alignSelf: "flex-start", maxWidth: "100%", backgroundColor: colors.chipMuted, borderBottomLeftRadius: 6 },
  action: {
    flexDirection: "row", alignItems: "center", gap: 8, alignSelf: "flex-start", paddingVertical: 10, paddingHorizontal: 14,
    borderRadius: 16, backgroundColor: colors.white, borderWidth: 1, borderColor: colors.primarySoft,
  },
  work: { flexDirection: "row", alignItems: "center", gap: 8, alignSelf: "stretch", paddingHorizontal: 6, paddingVertical: 4 },
  error: { alignSelf: "flex-start", backgroundColor: colors.dangerSoft, borderBottomLeftRadius: 6 },
  signedOut: { flex: 1, alignItems: "center", justifyContent: "center", paddingHorizontal: 28, paddingBottom: 80 },
  dock: { flexDirection: "row", justifyContent: "space-between", alignItems: "center", padding: 6, borderRadius: 30, borderWidth: 1, borderColor: colors.line, backgroundColor: colors.white, marginTop: 12 },
  dockItem: { width: 48, height: 44, alignItems: "center", justifyContent: "center" },
  dockSelected: { width: 62, height: 44, borderRadius: 24, backgroundColor: colors.primarySoft, alignItems: "center", justifyContent: "center" },
  composer: { paddingHorizontal: 16, paddingTop: 10, backgroundColor: colors.white, borderTopWidth: 1, borderTopColor: colors.line },
  inputRow: { flexDirection: "row", alignItems: "flex-end", gap: 10 },
  input: {
    flex: 1, minHeight: 46, maxHeight: 140, paddingHorizontal: 16, paddingTop: 13, paddingBottom: 13,
    borderRadius: 23, backgroundColor: colors.white, color: colors.ink, fontSize: 15, fontFamily: "Inter_400Regular",
  },
  mic: {
    width: 46, height: 46, borderRadius: 23, alignItems: "center", justifyContent: "center",
    backgroundColor: colors.white, borderWidth: 1, borderColor: colors.primarySoft,
  },
  callBar: {
    flexDirection: "row", alignItems: "center", gap: 10, marginBottom: 10, paddingVertical: 8, paddingLeft: 14, paddingRight: 8,
    borderRadius: 20, backgroundColor: colors.white, borderWidth: 1, borderColor: colors.primarySoft,
  },
  callDot: { width: 10, height: 10, borderRadius: 5, backgroundColor: colors.primary },
  endCall: { paddingVertical: 8, paddingHorizontal: 16, borderRadius: 16, backgroundColor: colors.danger },
  send: { width: 46, height: 46, borderRadius: 23, alignItems: "center", justifyContent: "center", backgroundColor: colors.primary },
  sendOff: { backgroundColor: colors.primaryPale },
});
