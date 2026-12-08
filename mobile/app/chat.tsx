// Chat with Fori (ARCHITECTURE.md §8.5, §12 item 11; ADR 0009), opened separately from Home.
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
import { ForiCallStage, ForiGlow, ForiWaiting, ForiWelcome, SoftBackground, TypingDots } from "../src/components/fori/experience";
import type { ApiChatAction } from "@fortis/contracts";
import { useRouter } from "expo-router";
import { useCallback, useEffect, useReducer, useRef, useState } from "react";
import { ActionSheetIOS, Alert, KeyboardAvoidingView, Platform, ScrollView, StyleSheet, TextInput, View, type ScrollViewInstance } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { ApiError } from "../src/api/client";
import { useApiSession } from "../src/api/session";
import { Bubble, TopBar, statusOf } from "../src/components/fori/chatParts";
import { Icon } from "../src/components/Icon";
import { haptic, Tap } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { PrimaryButton } from "../src/components/ui";
import { askFori, deleteChat, fetchLatestChat, startVoiceCall } from "../src/features/chat/api";
import {
  MAX_MESSAGE_LENGTH, canSend, chatErrorKey, chatReducer, foriPose, initialChat, type ChatState,
} from "../src/features/chat/conversation";
import {
  VoiceStartGate, VAPI_ASSISTANT_ID, VOICE_CONSENT, callErrorKey, callOverrides, createVoiceClient, hasVoiceConsent, voiceAvailable, type VoiceClient,
} from "../src/features/chat/voice";
import { grantConsent, listConsents } from "../src/features/consents/api";
import { fetchPriceCheck, requestPriceCheck } from "../src/features/price-check/api";
import { getLanguage, t, useTextDirection } from "../src/i18n";
import { colors } from "../src/theme";

const SUGGESTIONS = ["chat.suggestMonthly", "chat.suggestRenewals", "chat.suggestReview"] as const;

/** How often and how long the chat waits for a price check it started (the Research Agent takes ~10–120 s). */
const PRICE_POLL_MS = 4000;
const PRICE_WAIT_MS = 180_000;

const wait = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

/** A voice call with Fori: none, starting (consent, token, connecting), or on. */
type CallState = "idle" | "starting" | "live" | "ending";

export default function Chat() {
  const textDirection = useTextDirection();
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
  const scroll = useRef<ScrollViewInstance>(null);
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
        void Promise.resolve(client.stop()).catch(() => undefined);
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

  /** The menu behind the top-left button: rate, privacy, close. */
  const openMenu = () => {
    const options = [
      { label: t("experience.rateChat"), run: () => router.push("/fori-rating") },
      { label: t("experience.privacyLink"), run: () => router.push("/privacy") },
      { label: t("chat.menuClose"), run: close },
    ];
    if (Platform.OS === "ios") {
      ActionSheetIOS.showActionSheetWithOptions(
        { options: [...options.map(o => o.label), t("common.cancel")], cancelButtonIndex: options.length },
        index => options[index]?.run(),
      );
      return;
    }
    // Android alerts show at most three buttons; the system back button already closes the chat.
    Alert.alert(t("chat.menu"), undefined, [
      ...options.slice(0, 2).map(o => ({ text: o.label, onPress: o.run })),
      { text: t("common.cancel"), style: "cancel" as const },
    ], { cancelable: true });
  };

  if (status === "loading" || showWelcome === null) return <View style={styles.screen}>
    <ForiWaiting />
    <Tap onPress={close} style={[styles.loadingClose, { top: insets.top + 8 }]} accessibilityRole="button" accessibilityLabel={t("chat.menuClose")}>
      <Icon name="close" size={22} />
    </Tap>
  </View>;
  if (showWelcome) return <ForiWelcome onContinue={enterChat} onClose={close} />;

  if (status !== "signedIn") {
    return (
      <View style={styles.screen}>
        <SoftBackground />
        <TopBar status={statusOf(state)} onMenu={openMenu} onClose={close} top={insets.top + 8} fade={false} />
        <View style={styles.signedOut}>
          <ForiGlow pose="peek" size={110} />
          <T size={24} weight="semibold" align="center" style={{ marginTop: 8 }} accessibilityRole="header">
            {t("chat.signInTitle")}
          </T>
          <T size={15} lh={1.5} color={colors.ink3} align="center" style={{ marginTop: 8 }}>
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
  const empty = state.items.length === 0;
  const busy = state.pending || state.working;
  const sendable = canSend(text, busy) && !inCall;
  const headerSpace = insets.top + 128;

  if (inCall) return <ForiCallStage state={call} speaking={foriSpeaking} caption={caption} captions={captions}
        onCaptions={() => setCaptions(value => !value)} muted={muted}
        onMute={canMute ? () => { voice.current?.setMuted?.(!muted); setMuted(value => !value); } : undefined}
        onPrivacy={() => router.push("/privacy")} onEnd={endCall} onClose={close} />;

  return (
    <View style={styles.screen}>
      <KeyboardAvoidingView style={{ flex: 1 }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
        <ScrollView
          ref={scroll}
          style={{ flex: 1 }}
          contentContainerStyle={[styles.content, { paddingTop: headerSpace }, empty && { flexGrow: 1 }]}
          keyboardShouldPersistTaps="handled"
          keyboardDismissMode="interactive"
          onContentSizeChange={() => scroll.current?.scrollToEnd({ animated: true })}
        >
          {empty && state.loaded ? (
            <View style={styles.hero}>
              <ForiGlow pose={foriPose(state)} size={96} />
              <T size={24} weight="semibold" align="center" accessibilityRole="header">{t("chat.hello")}</T>
              <T size={15} lh={1.5} color={colors.ink3} align="center" style={{ marginTop: 6 }}>{t("chat.intro")}</T>
              {canCall ? (
                <Tap onPress={() => void startCall()} haptics="medium" style={styles.talk} accessibilityRole="button"
                  accessibilityLabel={t("experience.talkVoice")} accessibilityHint={t("experience.talkVoiceHint")}>
                  <View style={styles.talkIcon}><Icon name="mic" size={20} color={colors.white} /></View>
                  <View style={{ flex: 1 }}>
                    <T size={16} weight="semibold" color={colors.white}>{t("experience.talkVoice")}</T>
                    <T size={13} color="rgba(255,255,255,0.8)" style={{ marginTop: 2 }}>{t("experience.talkVoiceHint")}</T>
                  </View>
                  <Icon name="arrowUpRight" size={18} color={colors.white} />
                </Tap>
              ) : null}
              <View style={styles.suggestions}>
                {SUGGESTIONS.map((key) => (
                  <Tap key={key} onPress={() => void ask(t(key))} haptics="selection" style={styles.suggestion} accessibilityRole="button">
                    <T size={14} weight="medium" color={colors.ink} style={{ flex: 1 }}>{t(key)}</T>
                    <Icon name="arrowUpRight" size={16} color={colors.primary} />
                  </Tap>
                ))}
              </View>
            </View>
          ) : null}

          {!empty ? (
            <T size={12} lh={1.4} color={colors.muted} align="center" style={{ marginBottom: 12 }}>{t("chat.keptNote")}</T>
          ) : null}

          <View style={styles.thread}>
            {state.items.map((item) => (
              <Bubble key={item.id} item={item} onAction={onAction} />
            ))}
            {state.pending || !state.loaded ? <TypingDots label={t("chat.thinking")} /> : null}
          </View>
        </ScrollView>

        <View style={[styles.composerWrap, { paddingBottom: Math.max(insets.bottom, 10) }]}>
          <View style={styles.composer}>
            <Tap onPress={() => router.push("/add-receipt")} haptics="selection" pressScale={0.9} style={styles.composerIcon}
              accessibilityRole="button" accessibilityLabel={t("chat.actions.addReceipt")}>
              <Icon name="plus" size={22} color={colors.ink} strokeWidth={2} />
            </Tap>
            <TextInput
              value={text}
              onChangeText={setText}
              placeholder={t("chat.placeholder")}
              placeholderTextColor={colors.muted}
              style={[styles.input, textDirection]}
              multiline
              maxLength={MAX_MESSAGE_LENGTH}
              accessibilityLabel={t("chat.placeholder")}
            />
            {canCall ? (
              <Tap
                onPress={() => void startCall()}
                disabled={busy}
                haptics="none"
                pressScale={0.9}
                style={[styles.composerIcon, busy && { opacity: 0.4 }]}
                accessibilityRole="button"
                accessibilityLabel={t("chat.call.start")}
                accessibilityState={{ disabled: busy }}
              >
                <Icon name="mic" size={21} color={colors.ink} strokeWidth={2} />
              </Tap>
            ) : null}
            <Tap
              onPress={() => void ask(text)}
              disabled={!sendable}
              haptics="none"
              pressScale={0.9}
              style={[styles.send, !sendable && styles.sendOff]}
              accessibilityLabel={t("chat.send")}
              accessibilityRole="button"
              accessibilityState={{ disabled: !sendable }}
            >
              <Icon name="arrowUp" size={19} color={colors.white} strokeWidth={2.6} />
            </Tap>
          </View>
          <T size={11} lh={1.4} color={colors.muted} align="center" style={{ marginTop: 6 }}>
            {t("chat.disclaimer")}
          </T>
        </View>
      </KeyboardAvoidingView>
      <TopBar status={statusOf(state)} onMenu={openMenu} onNewChat={!empty ? newChat : undefined} onClose={close} top={insets.top + 8} />
    </View>
  );
}

const styles = StyleSheet.create({
  loadingClose: { position: "absolute", right: 16, width: 48, height: 48, borderRadius: 24, alignItems: "center", justifyContent: "center", backgroundColor: colors.white },
  screen: { flex: 1, backgroundColor: colors.white },
  content: { paddingHorizontal: 16, paddingBottom: 16 },
  hero: { flex: 1, alignItems: "center", justifyContent: "center", paddingBottom: 8 },
  suggestions: { gap: 10, marginTop: 22, alignSelf: "stretch" },
  talk: {
    alignSelf: "stretch", flexDirection: "row", alignItems: "center", gap: 14, marginTop: 22, paddingVertical: 14, paddingHorizontal: 16,
    borderRadius: 26, backgroundColor: colors.primary, boxShadow: "0px 10px 24px rgba(37, 89, 238, 0.28)",
  },
  talkIcon: { width: 42, height: 42, borderRadius: 21, alignItems: "center", justifyContent: "center", backgroundColor: "rgba(255,255,255,0.2)" },
  suggestion: {
    flexDirection: "row", alignItems: "center", gap: 10, paddingVertical: 15, paddingHorizontal: 18,
    borderRadius: 22, backgroundColor: "#F1F3F6",
  },
  thread: { gap: 12 },
  signedOut: { flex: 1, alignItems: "center", justifyContent: "center", paddingHorizontal: 28, paddingTop: 80 },
  composerWrap: { paddingHorizontal: 14, paddingTop: 8, backgroundColor: colors.white },
  composer: {
    flexDirection: "row", alignItems: "flex-end", gap: 4, padding: 6, borderRadius: 28, backgroundColor: colors.white,
    borderWidth: 1, borderColor: colors.line, boxShadow: "0px 6px 20px rgba(17, 24, 39, 0.08)",
  },
  composerIcon: { width: 42, height: 42, borderRadius: 21, alignItems: "center", justifyContent: "center" },
  input: {
    flex: 1, minHeight: 42, maxHeight: 140, paddingHorizontal: 6, paddingTop: 11, paddingBottom: 11,
    color: colors.ink, fontSize: 16, fontFamily: "Inter_400Regular",
  },
  send: { width: 42, height: 42, borderRadius: 21, alignItems: "center", justifyContent: "center", backgroundColor: colors.primary },
  sendOff: { backgroundColor: colors.primaryPale },
});
