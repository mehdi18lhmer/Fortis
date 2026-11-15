// Connect sources (design screen 4). Also reachable from Profile → Data sources,
// in which case "Continue" returns there instead of going Home.
import * as Clipboard from "expo-clipboard";
import { useLocalSearchParams, useRouter } from "expo-router";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { Platform, ScrollView, StyleSheet, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Icon, type IconName } from "../src/components/Icon";
import { haptic } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { BOTTOM_BAR_SPACE, BottomBar, IconButton, LinkButton, PrimaryButton, ScreenHeader, SkyBackground, SmallButton, Toggle, TopScrim } from "../src/components/ui";
import { DEMO_USER } from "../src/features/subscriptions/mockData";
import { useSubscriptions } from "../src/features/subscriptions/store";
import { t } from "../src/i18n";
import { colors, PAGE_X, radius, shadow } from "../src/theme";

function SourceRow({ icon, title, body, action, disabled }: { icon: IconName; title: string; body: string; action: ReactNode; disabled?: boolean }) {
  return (
    <View style={[styles.row, disabled && styles.rowDisabled]}>
      <View style={[styles.rowIcon, disabled && { backgroundColor: colors.white }]}>
        <Icon name={icon} size={20} color={disabled ? colors.muted : colors.primary} />
      </View>
      <View style={styles.rowText}>
        <T size={15} weight="semibold">{title}</T>
        <T size={12} lh={1.4} color={colors.muted}>{body}</T>
      </View>
      {action}
    </View>
  );
}

export default function Connect() {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const { from } = useLocalSearchParams<{ from?: string }>();
  const fromProfile = from === "profile";
  const { state, setSource } = useSubscriptions();
  const { sources } = state;
  const [copied, setCopied] = useState(false);
  const copyTimer = useRef<ReturnType<typeof setTimeout>>(undefined);
  useEffect(() => () => clearTimeout(copyTimer.current), []);

  const canUseAppUsage = Platform.OS === "android";
  const anyOn = sources.forwarding || sources.gmail || sources.appUsage;

  const copyAddress = async () => {
    try {
      await Clipboard.setStringAsync(DEMO_USER.forwardingAddress);
    } catch {
      // Clipboard unavailable — the address is still shown below.
    }
    haptic("success");
    setSource("forwarding", true);
    setCopied(true);
    clearTimeout(copyTimer.current);
    copyTimer.current = setTimeout(() => setCopied(false), 2000);
  };

  const done = () => (fromProfile ? router.back() : router.replace("/home"));

  return (
    <View style={styles.screen}>
      <SkyBackground />
      <ScrollView contentContainerStyle={[styles.content, { paddingTop: insets.top + 12, paddingBottom: BOTTOM_BAR_SPACE + insets.bottom }]}>
        <ScreenHeader
          title={t("connect.title")}
          left={<IconButton icon="arrowLeft" label={t("common.back")} onPress={() => (router.canGoBack() ? router.back() : router.replace("/onboarding"))} />}
          right={
            fromProfile ? null : (
              <View style={styles.step}>
                <T size={12} weight="semibold">{t("connect.step", { n: 2, total: 2 })}</T>
              </View>
            )
          }
        />

        <View style={styles.intro}>
          <T size={26} weight="bold" lh={1.2} tracking={-0.02} accessibilityRole="header">{t("connect.heading")}</T>
          <T size={14} lh={1.5} color={colors.ink2}>{t("connect.body")}</T>
        </View>

        <View style={{ gap: 10 }}>
          <SourceRow
            icon="arrowRight"
            title={t("connect.forward.title")}
            body={sources.forwarding ? DEMO_USER.forwardingAddress : t("connect.forward.body")}
            action={<SmallButton label={copied ? t("common.copied") : t("common.copy")} icon={copied ? "check" : undefined} onPress={copyAddress} />}
          />
          <SourceRow
            icon="mail"
            title={t("connect.gmail.title")}
            body={t("connect.gmail.body")}
            action={
              sources.gmail ? (
                <SmallButton label={t("common.connected")} icon="check" variant="outline" onPress={() => setSource("gmail", false)} />
              ) : (
                <SmallButton label={t("common.connect")} variant="outline" onPress={() => setSource("gmail", true)} />
              )
            }
          />
          <SourceRow
            icon="file"
            title={t("connect.upload.title")}
            body={t("connect.upload.body")}
            action={<SmallButton label={t("common.upload")} variant="outline" onPress={() => router.push("/add-receipt?tab=upload")} />}
          />
          <SourceRow
            icon="phone"
            title={t("connect.usage.title")}
            body={t("connect.usage.body")}
            action={
              <Toggle
                value={sources.appUsage}
                disabled={!canUseAppUsage}
                label={t("connect.usage.a11y")}
                onValueChange={(on) => setSource("appUsage", on)}
              />
            }
          />
          <SourceRow
            icon="desktop"
            title={t("connect.desktop.title")}
            body={t("connect.desktop.body")}
            disabled
            action={
              <View style={styles.soon}>
                <T size={12} weight="semibold" color={colors.muted}>{t("common.soon")}</T>
              </View>
            }
          />
        </View>
      </ScrollView>
      <TopScrim />

      <BottomBar>
        <View style={{ flex: 1, gap: 4 }}>
          <PrimaryButton label={fromProfile ? t("common.done") : t("common.continue")} onPress={done} disabled={!fromProfile && !anyOn} />
          {fromProfile ? null : <LinkButton label={t("connect.skip")} onPress={() => router.replace("/home")} />}
        </View>
      </BottomBar>
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.canvas },
  content: { paddingHorizontal: PAGE_X, gap: 16 },
  step: { width: 44, height: 28, borderRadius: 14, backgroundColor: colors.white, alignItems: "center", justifyContent: "center" },
  intro: { gap: 6, paddingTop: 8, paddingHorizontal: 4, paddingBottom: 4 },
  row: {
    flexDirection: "row",
    alignItems: "center",
    gap: 12,
    padding: 14,
    backgroundColor: colors.white,
    borderRadius: radius.card,
    borderWidth: 1,
    borderColor: colors.line,
    boxShadow: shadow.card,
  },
  rowDisabled: { backgroundColor: colors.chipMuted, borderStyle: "dashed", borderColor: colors.border, boxShadow: undefined },
  rowIcon: { width: 44, height: 44, borderRadius: 22, backgroundColor: colors.primarySoft, alignItems: "center", justifyContent: "center" },
  rowText: { flex: 1, minWidth: 0, gap: 2 },
  soon: { backgroundColor: colors.white, paddingHorizontal: 10, paddingVertical: 6, borderRadius: 10 },
});
