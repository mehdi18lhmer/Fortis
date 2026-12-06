import { ActivityIndicator, ScrollView, StyleSheet, View } from "react-native";
import { LinearGradient } from "expo-linear-gradient";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Fori } from "./Fori";
import { Icon } from "../Icon";
import { Tap } from "../Tap";
import { T } from "../Text";
import { PrimaryButton } from "../ui";
import { colors } from "../../theme";
import { t } from "../../i18n";

export function ForiWelcome({ onContinue, onClose }: { onContinue: () => void; onClose: () => void }) {
  const insets = useSafeAreaInsets();
  return <LinearGradient colors={[colors.white, colors.primarySoft, colors.primaryPale]} style={[styles.screen, { paddingTop: insets.top + 16, paddingBottom: insets.bottom + 24 }]}>
    <View style={styles.top}><T size={18} weight="bold" color={colors.primary}>fortis</T><RoundButton icon="close" label={t("common.close")} onPress={onClose} /></View>
    <ScrollView contentContainerStyle={styles.welcome}>
      <View style={styles.orbit}><Fori pose="wave" size={200} accessibilityLabel={t("fori.a11y.wave")} /></View>
      <T size={13} tracking={0.12} weight="semibold" color={colors.primary}>{t("experience.welcomeEyebrow")}</T>
      <T size={40} weight="bold" align="center" tracking={-0.04} style={{ marginTop: 16 }} accessibilityRole="header">{t("experience.welcomeTitle")}</T>
      <T size={17} lh={1.6} align="center" color={colors.ink3} style={{ marginTop: 18 }}>{t("experience.welcomeBody")}</T>
    </ScrollView>
    <PrimaryButton label={t("experience.letsChat")} onPress={onContinue} />
    <T size={12} align="center" color={colors.muted} style={{ marginTop: 14 }}>{t("experience.youDecide")}</T>
  </LinearGradient>;
}

export function ForiWaiting({ label = t("experience.waitTitle"), compact = false }: { label?: string; compact?: boolean }) {
  return <View style={compact ? styles.waitCompact : styles.wait} accessibilityLiveRegion="polite">
    <Fori pose="wait" size={compact ? 50 : 150} accessibilityLabel={t("fori.a11y.wait")} />
    <View style={compact ? { flex: 1, gap: 6 } : { gap: 12, alignItems: "center" }}>
      <T size={compact ? 14 : 24} weight="semibold" align={compact ? undefined : "center"}>{label}</T>
      {!compact ? <T size={15} color={colors.muted} align="center">{t("experience.waitBody")}</T> : null}
      <ActivityIndicator size="small" color={colors.primary} />
    </View>
  </View>;
}

export function RoundButton({ icon, label, onPress, selected = false, danger = false, disabled = false }: {
  icon: "close" | "mic" | "pause" | "file" | "captions" | "micOff" | "dots" | "shield" | "sparkle";
  label: string; onPress: () => void; selected?: boolean; danger?: boolean; disabled?: boolean;
}) {
  return <Tap onPress={onPress} disabled={disabled} accessibilityRole="button" accessibilityLabel={label} accessibilityState={{ selected, disabled }}
    style={[styles.round, selected && { backgroundColor: colors.primaryFill }, danger && { backgroundColor: colors.dangerSoft }]}>
    <Icon name={icon} size={23} color={danger ? colors.danger : colors.navy} />
  </Tap>;
}

export function ForiCallStage({ state, speaking, caption, onEnd, onPrivacy, onMute, muted, captions, onCaptions }: {
  state: string; speaking: boolean; caption: string; onEnd: () => void; onPrivacy: () => void;
  onMute?: () => void; muted: boolean; captions: boolean; onCaptions: () => void;
}) {
  const insets = useSafeAreaInsets();
  const label = state === "ending" ? t("chat.call.ending") : state === "starting" ? t("chat.call.connecting") : speaking ? t("chat.call.speaking") : t("chat.call.listening");
  return <LinearGradient colors={[colors.white, colors.primarySoft, colors.primaryFill]} style={[styles.call, { paddingTop: insets.top + 18, paddingBottom: insets.bottom + 28 }]}>
    <View style={styles.top}><T size={17} weight="semibold">Fori</T><View style={styles.live}><View style={styles.dot} /><T size={12} color={colors.primary}>{t("experience.voiceCall")}</T></View></View>
    <View style={styles.callCenter}>
      <View style={[styles.callOrbit, speaking && { borderColor: colors.primaryMuted }]}><Fori pose={speaking ? "point" : "read"} size={210} accessibilityLabel={label} /></View>
      <T size={24} weight="semibold" align="center" style={{ marginTop: 32 }} accessibilityLiveRegion="polite">{label}</T>
      {captions ? <ScrollView style={styles.caption} contentContainerStyle={{ paddingBottom: 8 }}><T size={16} lh={1.6} align="center" color={colors.ink3}>{caption || t("experience.captionHint")}</T></ScrollView> : null}
    </View>
    <T size={12} color={colors.muted} align="center" style={{ marginBottom: 24 }}>{t("experience.voicePrivacy")}</T>
    <View style={styles.controls}>
      <RoundButton icon="shield" label={t("experience.privacyTitle")} onPress={onPrivacy} />
      <RoundButton icon="captions" label={t("experience.captions")} selected={captions} onPress={onCaptions} />
      <RoundButton icon={muted ? "micOff" : "mic"} label={muted ? t("experience.unmute") : t("experience.mute")} selected={muted} disabled={!onMute} onPress={() => onMute?.()} />
      <RoundButton icon="close" label={t("chat.call.end")} danger disabled={state === "ending"} onPress={onEnd} />
    </View>
  </LinearGradient>;
}

const styles = StyleSheet.create({
  screen: { flex: 1, paddingHorizontal: 24 }, top: { flexDirection: "row", alignItems: "center", justifyContent: "space-between" },
  welcome: { flexGrow: 1, justifyContent: "center", alignItems: "center", paddingVertical: 32, paddingHorizontal: 6 },
  orbit: { width: 250, height: 250, borderRadius: 125, alignItems: "center", justifyContent: "center", backgroundColor: "#FFFFFF99", marginBottom: 32 },
  wait: { flex: 1, justifyContent: "center", alignItems: "center", gap: 24, padding: 28, backgroundColor: colors.white },
  waitCompact: { flexDirection: "row", alignItems: "center", gap: 14, padding: 16, borderRadius: 24, backgroundColor: colors.primarySoft, alignSelf: "flex-start", maxWidth: "90%" },
  round: { width: 54, height: 54, borderRadius: 27, backgroundColor: colors.white, justifyContent: "center", alignItems: "center" },
  call: { position: "absolute", top: 0, bottom: 0, left: 0, right: 0, zIndex: 10, paddingHorizontal: 24 }, callCenter: { flex: 1, justifyContent: "center", alignItems: "center" },
  callOrbit: { width: 280, height: 280, borderRadius: 140, backgroundColor: "#FFFFFFBB", borderWidth: 10, borderColor: "#FFFFFF66", justifyContent: "center", alignItems: "center" },
  caption: { marginTop: 20, maxHeight: 120, flexGrow: 0, width: "100%", maxWidth: 340 }, controls: { flexDirection: "row", justifyContent: "center", gap: 16 },
  live: { flexDirection: "row", alignItems: "center", gap: 7 }, dot: { width: 7, height: 7, borderRadius: 4, backgroundColor: colors.primary },
});
