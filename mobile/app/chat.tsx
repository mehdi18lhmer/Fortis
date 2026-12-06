// Chat with Fori (ARCHITECTURE.md §8.5, §12 item 11), opened from the centre button of the tab bar.
// Answers come from the backend's Chatbot Agent, which may only read the signed-in user's own Fortis
// facts (subscriptions, renewals, value check, suggestions, spending). Chat is never required to use Fortis.
import { useRouter } from "expo-router";
import { useEffect, useReducer, useRef, useState } from "react";
import { KeyboardAvoidingView, Platform, ScrollView, StyleSheet, TextInput, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { useApiSession } from "../src/api/session";
import { Fori } from "../src/components/fori/Fori";
import { Icon } from "../src/components/Icon";
import { haptic, Tap } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { IconButton, PrimaryButton, ScreenHeader, SkyBackground, TopScrim } from "../src/components/ui";
import { askFori } from "../src/features/chat/api";
import {
  MAX_MESSAGE_LENGTH, answerParts, canSend, chatErrorKey, chatReducer, foriPose, initialChat, type ChatItem,
} from "../src/features/chat/conversation";
import { t } from "../src/i18n";
import { colors } from "../src/theme";

const SUGGESTIONS = ["chat.suggestMonthly", "chat.suggestRenewals", "chat.suggestReview"] as const;

function Bubble({ item }: { item: ChatItem }) {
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
  return (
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
  );
}

export default function Chat() {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const { status, session } = useApiSession();
  const [state, dispatch] = useReducer(chatReducer, initialChat);
  const [text, setText] = useState("");
  const scroll = useRef<ScrollView>(null);
  const ids = useRef(0);
  // Drops an answer that arrives after the screen closed. Set again on every mount: React may run this
  // effect's cleanup and then the effect again (Fast Refresh, Strict Mode) while the screen stays open.
  const mounted = useRef(false);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  const close = () => (router.canGoBack() ? router.back() : router.replace("/home"));
  const nextId = (prefix: string) => `${prefix}-${++ids.current}`;

  const ask = async (question: string) => {
    if (!canSend(question, state.pending)) return;
    haptic("light");
    setText("");
    dispatch({ type: "send", id: nextId("q"), text: question });
    try {
      const reply = await askFori(session, { sessionId: state.sessionId, message: question.trim() });
      if (mounted.current) dispatch({ type: "reply", reply });
    } catch (error) {
      if (mounted.current) dispatch({ type: "fail", id: nextId("e"), key: chatErrorKey(error) });
    }
  };

  const header = <ScreenHeader title={t("chat.title")} left={<IconButton icon="close" label={t("common.close")} onPress={close} />} />;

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

  const pose = foriPose(state);
  const empty = state.items.length === 0;
  const sendable = canSend(text, state.pending);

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
            {empty ? (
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

          {empty ? (
            <View style={styles.suggestions}>
              {SUGGESTIONS.map((key) => (
                <Tap key={key} onPress={() => void ask(t(key))} haptics="selection" style={styles.suggestion} accessibilityRole="button">
                  <Icon name="sparkle" size={16} color={colors.primary} />
                  <T size={14} weight="medium" color={colors.primary} style={{ flex: 1 }}>{t(key)}</T>
                </Tap>
              ))}
            </View>
          ) : null}

          <View style={styles.thread}>
            {state.items.map((item) => <Bubble key={item.id} item={item} />)}
            {state.pending ? (
              <View style={[styles.bubble, styles.fori]} accessibilityLiveRegion="polite">
                <T size={14} color={colors.ink3}>{t("chat.thinking")}</T>
              </View>
            ) : null}
          </View>
        </ScrollView>

        <View style={[styles.composer, { paddingBottom: Math.max(insets.bottom, 12) }]}>
          <View style={styles.inputRow}>
            <TextInput
              value={text}
              onChangeText={setText}
              placeholder={t("chat.placeholder")}
              placeholderTextColor={colors.muted}
              style={styles.input}
              multiline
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
  thread: { gap: 10, marginTop: 18 },
  bubble: { maxWidth: "86%", paddingVertical: 10, paddingHorizontal: 14, borderRadius: 20 },
  user: { alignSelf: "flex-end", backgroundColor: colors.primary, borderBottomRightRadius: 6 },
  fori: { alignSelf: "flex-start", backgroundColor: colors.white, borderBottomLeftRadius: 6 },
  error: { alignSelf: "flex-start", backgroundColor: colors.dangerSoft, borderBottomLeftRadius: 6 },
  signedOut: { flex: 1, alignItems: "center", justifyContent: "center", paddingHorizontal: 28, paddingBottom: 80 },
  composer: { paddingHorizontal: 16, paddingTop: 10, backgroundColor: colors.canvas, borderTopWidth: 1, borderTopColor: colors.line },
  inputRow: { flexDirection: "row", alignItems: "flex-end", gap: 10 },
  input: {
    flex: 1, minHeight: 46, maxHeight: 140, paddingHorizontal: 16, paddingTop: 13, paddingBottom: 13,
    borderRadius: 23, backgroundColor: colors.white, color: colors.ink, fontSize: 15, fontFamily: "Inter_400Regular",
  },
  send: { width: 46, height: 46, borderRadius: 23, alignItems: "center", justifyContent: "center", backgroundColor: colors.primary },
  sendOff: { backgroundColor: colors.primaryPale },
});
