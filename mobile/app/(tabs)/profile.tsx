// Profile & privacy (design screen 11).
import Constants from "expo-constants";
import { LinearGradient } from "expo-linear-gradient";
import { useRouter } from "expo-router";
import { useRef, useState, type ReactNode } from "react";
import { Alert, ScrollView, Share, StyleSheet, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Icon } from "../../src/components/Icon";
import { Logo } from "../../src/components/Logo";
import { useTabBarSpace } from "../../src/components/TabBar";
import { haptic, Tap } from "../../src/components/Tap";
import { T } from "../../src/components/Text";
import { Card, IconButton, ScreenHeader, SkyBackground, StatusPill, Tag, Toggle, TopScrim } from "../../src/components/ui";
import { useAccount, useDisplayUser } from "../../src/features/account/store";
import { totalMonthly } from "../../src/features/subscriptions/selectors";
import { useSubscriptions } from "../../src/features/subscriptions/store";
import { t } from "../../src/i18n";
import { formatMoney } from "../../src/lib/format";
import { colors, gradients, PAGE_X, shadow } from "../../src/theme";

function Row({ label, children, last, onPress, danger, disabled }: { label: string; children: ReactNode; last?: boolean; onPress?: () => void; danger?: boolean; disabled?: boolean }) {
  const content = (
    <>
      <T size={14} weight="medium" color={danger ? colors.danger : colors.ink} style={{ flex: 1 }}>
        {label}
      </T>
      {children}
    </>
  );
  const style = [styles.row, !last && styles.rowDivider];
  return onPress ? (
    <Tap onPress={onPress} disabled={disabled} pressScale={0.99} haptics="selection" style={style} accessibilityLabel={label}>
      {content}
    </Tap>
  ) : (
    <View style={style}>{content}</View>
  );
}

export default function Profile() {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const tabSpace = useTabBarSpace();
  const { state, setPaused, deleteAll } = useSubscriptions();
  const user = useDisplayUser();
  const { account, signOut } = useAccount();
  const leaving = useRef(false);
  const [signingOut, setSigningOut] = useState(false);
  const { subscriptions, alerts, sources, monitoringPaused } = state;
  const manageSources = () => router.push("/connect?from=profile");

  const downloadData = async () => {
    const data = { exportedAt: new Date().toISOString(), user: { name: user.name, contact: user.contact }, subscriptions, alerts, sources };
    try {
      await Share.share({ title: t("profile.exportTitle"), message: JSON.stringify(data, null, 2) });
    } catch {
      Alert.alert(t("profile.exportFailed"));
    }
  };

  const leaveAccount = async (removeLocalData: boolean) => {
    if (leaving.current) return;
    leaving.current = true;
    setSigningOut(true);
    try {
      await signOut();
      if (removeLocalData) deleteAll();
      haptic("success");
      router.replace("/onboarding");
    } catch {
      haptic("error");
      Alert.alert(t("auth.storageErrorTitle"), t("auth.signOutError"));
    } finally {
      leaving.current = false;
      setSigningOut(false);
    }
  };

  const confirmDelete = () =>
    Alert.alert(t("profile.deleteTitle"), t("profile.deleteBody"), [
      { text: t("common.cancel"), style: "cancel" },
      {
        text: t("profile.deleteConfirm"),
        style: "destructive",
        onPress: () => void leaveAccount(true),
      },
    ]);

  return (
    <View style={styles.screen}>
      <SkyBackground />
      <ScrollView contentContainerStyle={[styles.content, { paddingTop: insets.top + 12, paddingBottom: tabSpace }]} showsVerticalScrollIndicator={false}>
        <ScreenHeader
          title={t("profile.title")}
          right={<IconButton icon="bell" label={t("alerts.title")} badge={alerts.some((a) => !a.read) ? colors.primary : undefined} onPress={() => router.push("/alerts")} />}
        />

        <View style={styles.identity}>
          <LinearGradient colors={gradients.avatar} style={styles.avatar}>
            <Icon name="user" size={34} color={colors.white} />
          </LinearGradient>
          <T size={18} weight="semibold" style={{ marginTop: 6 }}>{user.name}</T>
          <T size={13} color={colors.muted}>{user.contact}</T>
          <View style={styles.tags}>
            <Tag label={t("profile.subsCount", { count: subscriptions.length })} />
            <Tag label={t("profile.perMonth", { amount: formatMoney({ amount: totalMonthly(subscriptions), currency: "MAD" }) })} />
          </View>
        </View>

        <Card padding={0} style={styles.group}>
          <T size={16} weight="semibold" style={styles.groupTitle} accessibilityRole="header">{t("profile.dataSources")}</T>
          <Row label={t("profile.forwarding")} onPress={manageSources}>
            <StatusPill label={sources.forwarding ? t("common.on") : t("common.off")} on={sources.forwarding} />
          </Row>
          <Row label={t("connect.gmail.title")} onPress={manageSources}>
            <StatusPill label={sources.gmail ? t("common.connected") : t("common.off")} on={sources.gmail} />
          </Row>
          <Row label={t("connect.usage.title")} onPress={manageSources}>
            <StatusPill label={sources.appUsage ? t("common.on") : t("common.off")} on={sources.appUsage} />
          </Row>
          <Row label={t("connect.desktop.title")} last>
            <StatusPill label={t("common.soon")} on={false} />
          </Row>
        </Card>

        <Card padding={0} style={styles.group}>
          <T size={16} weight="semibold" style={styles.groupTitle} accessibilityRole="header">{t("profile.privacy")}</T>
          <Row label={t("profile.pause")}>
            <Toggle value={monitoringPaused} onValueChange={setPaused} label={t("profile.pause")} />
          </Row>
          <Row label={t("profile.download")} onPress={downloadData}>
            <Icon name="download" size={18} color={colors.muted} />
          </Row>
          <Row label={t("profile.delete")} onPress={confirmDelete} disabled={signingOut} danger last>
            <Icon name="trash" size={18} color={colors.danger} />
          </Row>
        </Card>

        {account ? (
          <Card padding={0} style={styles.group}>
            <Row label={t(signingOut ? "auth.signingOut" : "auth.signOut")}
              disabled={signingOut} onPress={() => void leaveAccount(false)} last>
              <Icon name="chevronRight" size={18} color={colors.muted} />
            </Row>
          </Card>
        ) : null}

        <View style={styles.brand}>
          <Logo size={18} />
          <T size={12} color={colors.muted}>{t("profile.version", { version: Constants.expoConfig?.version ?? "" })}</T>
        </View>
      </ScrollView>
      <TopScrim />
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.canvas },
  content: { paddingHorizontal: PAGE_X, gap: 14 },
  identity: { alignItems: "center", gap: 4 },
  avatar: { width: 76, height: 76, borderRadius: 38, borderWidth: 3, borderColor: colors.white, alignItems: "center", justifyContent: "center", boxShadow: shadow.float },
  tags: { flexDirection: "row", flexWrap: "wrap", justifyContent: "center", gap: 6, marginTop: 6 },
  group: { paddingVertical: 6, paddingHorizontal: 16 },
  groupTitle: { paddingTop: 10, paddingBottom: 2 },
  row: { flexDirection: "row", alignItems: "center", justifyContent: "space-between", minHeight: 46, gap: 12 },
  rowDivider: { borderBottomWidth: 1, borderBottomColor: colors.line },
  brand: { alignItems: "center", gap: 6, paddingTop: 10, paddingBottom: 4 },
});
