// The pieces of the Fori chat screen: the floating top bar (Fori, his name and what he is doing) and one message
// (your question, Fori's answer card with its buttons, an agent's work card, or an error).
// Kept apart from app/chat.tsx so the dev preview can show them with demo messages.
import type { ApiChatAction } from "@fortis/contracts";
import { LinearGradient } from "expo-linear-gradient";
import { StyleSheet, View } from "react-native";
import { Fori } from "./Fori";
import { TypingDots } from "./experience";
import { Icon, type IconName } from "../Icon";
import { Tap } from "../Tap";
import { T } from "../Text";
import { answerParts, type ChatItem, type ChatState } from "../../features/chat/conversation";
import { t } from "../../i18n";
import { colors } from "../../theme";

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

/** What Fori is doing, under his name at the top of the chat. */
export function statusOf(state: ChatState): { icon: IconName; key: string } {
  if (state.working) return { icon: "search", key: "chat.status.checking" };
  if (state.pending) return { icon: "sparkle", key: "chat.status.reading" };
  return { icon: "shield", key: "chat.status.ready" };
}

/** Floating top bar: menu, Fori's status, a new-chat shortcut, and direct close. */
export function TopBar({ status, onMenu, onNewChat, onClose, top, fade = true }: {
  status: { icon: IconName; key: string }; onMenu: () => void; onNewChat?: () => void; onClose: () => void; top: number;
  /** A white fade behind the bar, so messages scroll softly under it. */
  fade?: boolean;
}) {
  return <View style={[styles.topBar, { paddingTop: top }]} pointerEvents="box-none">
    {fade ? <LinearGradient colors={["#FFFFFF", "rgba(255,255,255,0.92)", "rgba(255,255,255,0)"]} locations={[0, 0.7, 1]}
      style={StyleSheet.absoluteFill} pointerEvents="none" /> : null}
    <View style={styles.topRow} pointerEvents="box-none">
      <Tap onPress={onMenu} style={styles.roundWhite} accessibilityRole="button" accessibilityLabel={t("chat.menu")}>
        <Icon name="menu" size={22} color={colors.ink} strokeWidth={2.2} />
      </Tap>
      <View style={styles.identity} pointerEvents="none">
        <View style={styles.avatar}><Fori pose="wave" size={52} accessibilityLabel={t("fori.a11y.wave")} /></View>
        <View style={styles.nameCard} accessible accessibilityLiveRegion="polite">
          <T size={15} weight="semibold" align="center">Fori</T>
          {status.key !== "chat.status.ready" ? <View style={styles.statusRow}>
            <Icon name={status.icon} size={13} color={colors.primary} strokeWidth={2.2} />
            <T size={12} color={colors.ink3} numberOfLines={1}>{t(status.key)}</T>
          </View> : null}
        </View>
      </View>
      <View style={styles.topActions}>
        {onNewChat ? <Tap onPress={onNewChat} style={styles.roundWhite} accessibilityRole="button" accessibilityLabel={t("chat.newChat")}>
          <Icon name="plus" size={22} color={colors.ink} />
        </Tap> : null}
        <Tap onPress={onClose} style={styles.roundWhite} accessibilityRole="button" accessibilityLabel={t("chat.menuClose")}>
          <Icon name="close" size={22} color={colors.ink} />
        </Tap>
      </View>
    </View>
  </View>;
}

export function Bubble({ item, onAction }: {
  item: ChatItem;
  onAction: (messageId: string, action: ApiChatAction) => void;
}) {
  if (item.role === "user") {
    return (
      <View style={[styles.bubble, styles.user]}>
        <T size={15} lh={1.45} color={colors.ink}>{item.text}</T>
      </View>
    );
  }
  if (item.role === "error") {
    return (
      <View style={[styles.card, styles.error]} accessibilityRole="alert">
        <T size={14} lh={1.45} color={colors.danger}>{t(item.key)}</T>
      </View>
    );
  }
  if (item.role === "work") {
    const done = item.state === "done";
    return (
      <View style={styles.card} accessibilityLiveRegion="polite">
        <View style={styles.agentRow}>
          <View style={styles.agentIcon}>
            <Icon name={done ? "check" : item.state === "working" ? "search" : "info"} size={18} color={done || item.state === "working" ? colors.primary : colors.ink3} strokeWidth={2.2} />
          </View>
          <View style={{ flex: 1 }}>
            <T size={15} weight="semibold">{t("chat.work.agent")}</T>
            <T size={13} lh={1.4} color={colors.muted} numberOfLines={2}>{t(WORK_TEXT[item.state], { provider: item.provider })}</T>
          </View>
        </View>
        {item.state === "working" ? <View style={{ marginTop: 12 }}><TypingDots bare /></View> : null}
      </View>
    );
  }
  return (
    <View style={styles.card}>
      <T size={15} lh={1.5} color={item.text === null ? colors.ink3 : colors.ink}>
        {item.text === null
          ? t("chat.fallback")
          : answerParts(item.text).map((part, i) => (part.bold ? <T key={i} size={15} lh={1.5} weight="semibold">{part.text}</T> : part.text))}
      </T>
      {item.tools.length > 0 ? (
        <T size={12} lh={1.4} color={colors.muted} style={{ marginTop: 8 }}>
          {t("chat.basedOn", { facts: item.tools.map((key) => t(key)).join(" · ") })}
        </T>
      ) : null}
      {item.actions.map((action) => (
        <Tap
          key={`${action.type}-${action.subscriptionId ?? ""}`}
          onPress={() => onAction(item.id, action)}
          haptics="selection"
          style={styles.action}
          accessibilityRole="button"
        >
          <Icon name={action.type === "CHECK_OFFICIAL_PRICE" ? "search" : action.type === "ADD_RECEIPT" ? "plus" : "checkDouble"} size={16} color={colors.ink} />
          <T size={14} weight="medium" color={colors.ink} style={{ flexShrink: 1 }} numberOfLines={2}>{actionLabel(action)}</T>
        </Tap>
      ))}
    </View>
  );
}

const styles = StyleSheet.create({
  topBar: { position: "absolute", top: 0, left: 0, right: 0, paddingBottom: 18, paddingHorizontal: 16 },
  topRow: { flexDirection: "row", alignItems: "flex-start", justifyContent: "space-between" },
  roundWhite: {
    width: 48, height: 48, borderRadius: 24, alignItems: "center", justifyContent: "center", backgroundColor: colors.white,
    boxShadow: "0px 4px 16px rgba(17, 24, 39, 0.10)",
  },
  topActions: { flexDirection: "row", gap: 8 },
  identity: { position: "absolute", left: 0, right: 0, alignItems: "center" },
  avatar: {
    width: 80.6, height: 80.6, borderRadius: 40.3, alignItems: "center", justifyContent: "center", backgroundColor: colors.primarySoft,
    borderWidth: 3, borderColor: colors.white, boxShadow: "0px 4px 14px rgba(31, 63, 122, 0.16)", zIndex: 1,
  },
  nameCard: {
    marginTop: -10, paddingTop: 12, paddingBottom: 8, paddingHorizontal: 16, borderRadius: 16, backgroundColor: colors.white,
    alignItems: "center", maxWidth: 220, boxShadow: "0px 4px 16px rgba(17, 24, 39, 0.10)",
  },
  statusRow: { flexDirection: "row", alignItems: "center", gap: 5, marginTop: 2 },
  bubble: { maxWidth: "82%", paddingVertical: 11, paddingHorizontal: 16, borderRadius: 22 },
  user: { alignSelf: "flex-end", backgroundColor: "#C4DBFF" },
  card: { alignSelf: "stretch", padding: 16, borderRadius: 26, backgroundColor: "#F1F3F6" },
  agentRow: { flexDirection: "row", alignItems: "center", gap: 12 },
  agentIcon: { width: 38, height: 38, borderRadius: 19, alignItems: "center", justifyContent: "center", backgroundColor: colors.white },
  action: {
    flexDirection: "row", alignItems: "center", justifyContent: "center", gap: 8, marginTop: 12, minHeight: 46, paddingVertical: 10, paddingHorizontal: 16,
    borderRadius: 23, backgroundColor: colors.white,
  },
  error: { backgroundColor: colors.dangerSoft },
});
