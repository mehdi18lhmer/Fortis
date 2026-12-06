// Connect sources (design screen 4). Three ways in (features/account/flow.ts):
//   • creating an account: Setup 5 of 5, Continue leads to "You're all set";
//   • right after logging in (?from=signin): Continue or Skip lead to Home;
//   • Profile → Data sources (?from=profile): Done returns there.
import * as Clipboard from "expo-clipboard";
import { useLocalSearchParams, useRouter } from "expo-router";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { Alert, Platform, ScrollView, StyleSheet, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { SetupHeader } from "../src/components/setup";
import { Icon, type IconName } from "../src/components/Icon";
import { GmailLogo } from "../src/components/GmailLogo";
import { haptic } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { BOTTOM_BAR_SPACE, BottomBar, IconButton, LinkButton, PrimaryButton, ScreenHeader, SkyBackground, SmallButton, Toggle, TopScrim } from "../src/components/ui";
import { afterConnect } from "../src/features/account/flow";
import { useDisplayUser } from "../src/features/account/store";
import { useSubscriptions } from "../src/features/subscriptions/store";
import { t } from "../src/i18n";
import { colors, PAGE_X, radius, shadow } from "../src/theme";

function SourceRow({ icon, logo, title, body, action, disabled }: { icon: IconName; logo?: ReactNode; title: string; body: string; action: ReactNode; disabled?: boolean }) {
  return (
    <View style={[styles.row, disabled && styles.rowDisabled]}>
      <View style={[styles.rowIcon, disabled || logo ? { backgroundColor: colors.white } : null, logo ? styles.rowLogo : null]}>
        {logo ?? <Icon name={icon} size={20} color={disabled ? colors.muted : colors.primary} />}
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
  const fromSignIn = from === "signin";
  const { state, setSource } = useSubscriptions();
  const { forwardingAddress } = useDisplayUser();
  const { sources } = state;
  const [copied, setCopied] = useState(false);
  const copyTimer = useRef<ReturnType<typeof setTimeout>>(undefined);
  useEffect(() => () => clearTimeout(copyTimer.current), []);

  const canUseAppUsage = Platform.OS === "android";
  const anyOn = sources.forwarding || sources.gmail || sources.appUsage;

  const copyAddress = async () => {
    if (!forwardingAddress) {
      Alert.alert(t("common.unavailableTitle"), t("receipt.forwardUnavailable"));
      return;
    }
    try {
      await Clipboard.setStringAsync(forwardingAddress);
    } catch {
      // Clipboard unavailable — the address is still shown below.
    }
    haptic("success");
    setSource("forwarding", true);
    setCopied(true);
    clearTimeout(copyTimer.current);
    copyTimer.current = setTimeout(() => setCopied(false), 2000);
  };

  const done = () => {
    const next = afterConnect(from);
    if (next === "back") router.back();
    else router.replace(next);
  };
  const back = () => (router.canGoBack() ? router.back() : router.replace("/onboarding"));

  return (
    <View style={styles.screen}>
      <SkyBackground />
      <ScrollView contentContainerStyle={[styles.content, { paddingTop: insets.top + 12, paddingBottom: BOTTOM_BAR_SPACE + insets.bottom }]}>
        {fromProfile ? (
          <ScreenHeader title={t("connect.title")} left={<IconButton icon="arrowLeft" label={t("common.back")} onPress={back} />} />
        ) : fromSignIn ? (
          // Just logged in: no setup steps, and no way back to the log-in screen.
          <ScreenHeader title={t("connect.title")} />
        ) : (
          <SetupHeader step={5} onBack={back} />
        )}

        <View style={styles.intro}>
          <T size={26} weight="bold" lh={1.2} tracking={-0.02} accessibilityRole="header">{t("connect.heading")}</T>
          <T size={14} lh={1.5} color={colors.ink2}>{t("connect.body")}</T>
        </View>

        <View style={{ gap: 10 }}>
          <SourceRow
            icon="arrowRight"
            title={t("connect.forward.title")}
            body={sources.forwarding && forwardingAddress ? forwardingAddress : t("connect.forward.body")}
            action={<SmallButton label={copied ? t("common.copied") : t("common.copy")} icon={copied ? "check" : undefined} onPress={copyAddress} />}
          />
          <SourceRow
            icon="mail"
            logo={<GmailLogo size={22} />}
            title={t("connect.gmail.title")}
            body={t("connect.gmail.body")}
            action={<SmallButton label={t("gmail.manage")} variant="outline" onPress={() => router.push("/connect-gmail")} />}
          />
          <SourceRow
            icon="mail"
            title={t("connect.outlook.title")}
            body={t("connect.outlook.body")}
            action={<SmallButton label={t("outlook.manage")} variant="outline" onPress={() => router.push("/connect-outlook")} />}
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
                // Turning it on goes through the explanation screen; turning it off is immediate.
                onValueChange={(on) => (on ? router.push("/app-usage") : setSource("appUsage", false))}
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
  rowLogo: { borderWidth: 1, borderColor: colors.line },
  rowText: { flex: 1, minWidth: 0, gap: 2 },
  soon: { backgroundColor: colors.white, paddingHorizontal: 10, paddingVertical: 6, borderRadius: 10 },
});
