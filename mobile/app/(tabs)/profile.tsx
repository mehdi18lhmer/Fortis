// Profile & privacy (design screen 11).
import Constants from "expo-constants";
import { LinearGradient } from "expo-linear-gradient";
import { useFocusEffect, useRouter } from "expo-router";
import { useCallback, useRef, useState, type ReactNode } from "react";
import { ActivityIndicator, Alert, ScrollView, Share, StyleSheet, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Icon } from "../../src/components/Icon";
import { Logo } from "../../src/components/Logo";
import { useTabBarSpace } from "../../src/components/TabBar";
import { haptic, Tap } from "../../src/components/Tap";
import { T } from "../../src/components/Text";
import { Card, IconButton, PrimaryButton, ScreenHeader, SecondaryButton, SkyBackground, StatusPill, Tag, Toggle, TopScrim } from "../../src/components/ui";
import { useAccount, useDisplayUser } from "../../src/features/account/store";
import { totalMonthly } from "../../src/features/subscriptions/selectors";
import { useSubscriptions } from "../../src/features/subscriptions/store";
import { useApiSession } from "../../src/api/session";
import { useRemote } from "../../src/api/useRemote";
import { accountHomeSummary, localToday, minorToDecimal } from "../../src/features/account-subscriptions/accountHome";
import { deleteMyData, exportMyData, fetchSubscriptions } from "../../src/features/account-subscriptions/api";
import { formatDecimal } from "../../src/features/account-subscriptions/labels";
import { VOICE_CONSENT } from "../../src/features/chat/voice";
import { grantConsent, listConsents, revokeConsent } from "../../src/features/consents/api";
import { getLocale, t, useLanguage } from "../../src/i18n";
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
  const language = useLanguage();
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const tabSpace = useTabBarSpace();
  const { state, setPaused, deleteAll } = useSubscriptions();
  const user = useDisplayUser();
  const { signOut } = useAccount();
  // Any sign-in (Google, password or the developer login) can be signed out of: the app opens Home
  // whenever a session is stored (features/account/flow.ts), so this is the only way back to log in.
  const { status, session, retryStorage } = useApiSession();
  const signedIn = status === "signedIn";
  const signedOut = status === "signedOut";
  // Signed in: the numbers, the export and the deletion are about the Fortis ACCOUNT (backend), not
  // only what this phone stores.
  const remote = useRemote((signal) => fetchSubscriptions(session, signal), [session], signedIn);
  const reloadAccount = remote.reload;
  useFocusEffect(useCallback(() => (signedIn ? reloadAccount() : undefined), [signedIn, reloadAccount]));
  const account = signedIn && remote.data ? accountHomeSummary(remote.data, localToday()) : null;
  const [busy, setBusy] = useState(false);
  const leaving = useRef(false);
  const [signingOut, setSigningOut] = useState(false);
  const { subscriptions, alerts, sources, monitoringPaused } = state;
  const manageSources = () => router.push("/connect?from=profile");

  // Voice calls with Fori (ADR 0010): the consent to send the voice to Vapi, shown and withdrawn here.
  const consents = useRemote(
    (signal) => (session ? listConsents(session, signal) : Promise.reject(new Error("signed out"))), [session], signedIn && session != null);
  const voiceConsent = consents.data?.consents.find((c) => c.active && c.sourceType === "VOICE" && c.purpose === "CHAT");
  const [voiceBusy, setVoiceBusy] = useState(false);
  const setVoice = async (on: boolean) => {
    if (!session || voiceBusy) return;
    setVoiceBusy(true);
    try {
      if (on) await grantConsent(session, VOICE_CONSENT);
      else if (voiceConsent) await revokeConsent(session, voiceConsent.id);
      consents.reload();
    } catch {
      Alert.alert(t("profile.voiceFailed"));
    } finally {
      setVoiceBusy(false);
    }
  };
  const toggleVoice = (on: boolean) => {
    if (!on) return void setVoice(false);
    Alert.alert(t("chat.call.consentTitle"), t("chat.call.consentBody"), [
      { text: t("common.cancel"), style: "cancel" },
      { text: t("chat.call.consentAgree"), onPress: () => void setVoice(true) },
    ]);
  };

  const downloadData = async () => {
    try {
      const data = signedIn
        ? await exportMyData(session)
        : { exportedAt: new Date().toISOString(), user: { name: user.name, contact: user.contact }, subscriptions, alerts, sources };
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

  // Signed in: erase the account on the backend first; only then sign out and clear this phone.
  const deleteAccount = async () => {
    if (busy) return;
    setBusy(true);
    try {
      await deleteMyData(session);
    } catch {
      setBusy(false);
      Alert.alert(t("profile.deleteFailed"));
      return;
    }
    setBusy(false);
    Alert.alert(t("profile.deletedTitle"), t("profile.deletedBody"));
    await leaveAccount(true);
  };

  const confirmDelete = () =>
    Alert.alert(t("profile.deleteTitle"), t(signedIn ? "profile.deleteBodyAccount" : "profile.deleteBody"), [
      { text: t("common.cancel"), style: "cancel" },
      {
        text: t("profile.deleteConfirm"),
        style: "destructive",
        onPress: () => void (signedIn ? deleteAccount() : leaveAccount(true)),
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
          {status === "loading" ? <View style={styles.accountStatus}>
            <ActivityIndicator color={colors.primary} />
            <T size={14} color={colors.muted}>{t("common.loading")}</T>
          </View> : status === "storageError" ? <View style={styles.accountStatus}>
            <T size={18} weight="semibold" align="center">{t("auth.storageErrorTitle")}</T>
            <T size={14} color={colors.ink3} lh={1.5} align="center">{t("auth.storageReadError")}</T>
            <PrimaryButton label={t("account.retry")} onPress={retryStorage} />
          </View> : signedOut ? <View style={styles.accountStatus}>
            <T size={20} weight="semibold" align="center">{t("profile.notSignedIn")}</T>
            <T size={14} color={colors.ink3} lh={1.5} align="center">{t("profile.guestBody")}</T>
            <View style={styles.accountActions}>
              <PrimaryButton label={t("auth.logIn")} onPress={() => router.push("/sign-up?mode=login&from=profile")} />
              <SecondaryButton label={t("auth.create")} onPress={() => router.push("/sign-up?mode=signup&from=profile")} />
            </View>
          </View> : <>
            <T size={18} weight="semibold" style={{ marginTop: 6 }}>{user.name || user.contact || t(session?.kind === "oidc" ? "profile.accountName" : "profile.devAccount")}</T>
            {user.contact ? <T size={13} color={colors.muted}>{user.contact}</T> : null}
          </>}
          {signedIn || (signedOut && subscriptions.length > 0) ? <>
            {signedOut ? <T size={12} color={colors.muted}>{t("profile.onDevice")}</T> : null}
            <View style={styles.tags}>
            {signedIn ? (
              account ? (
                <>
                  <Tag label={t("profile.subsCount", { count: account.activeCount })} />
                  {account.total ? (
                    <Tag label={t("profile.perMonth", { amount: formatDecimal(minorToDecimal(account.total.minor), account.total.currency, getLocale()) })} />
                  ) : null}
                </>
              ) : null
            ) : (
              <>
                <Tag label={t("profile.subsCount", { count: subscriptions.length })} />
                <Tag label={t("profile.perMonth", { amount: formatMoney({ amount: totalMonthly(subscriptions), currency: "MAD" }) })} />
              </>
            )}
            </View>
          </> : null}
        </View>

        <Card padding={0} style={styles.group}>
          <Row label={t("profile.language")} onPress={() => router.push("/language")} last>
            <T size={14} color={colors.muted}>{t(`language.names.${language}`)}</T>
            <Icon name="chevronRight" size={18} color={colors.muted} />
          </Row>
        </Card>

        {signedIn ? <Card padding={0} style={styles.group}>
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
        </Card> : null}

        <Card padding={0} style={styles.group}>
          <T size={16} weight="semibold" style={styles.groupTitle} accessibilityRole="header">{t("profile.privacy")}</T>
          <Row label={t("profile.pause")}>
            <Toggle value={monitoringPaused} onValueChange={setPaused} label={t("profile.pause")} />
          </Row>
          {signedIn ? (
            <Row label={t("profile.voice")}>
              <Toggle value={voiceConsent != null} onValueChange={toggleVoice} label={t("profile.voice")} disabled={voiceBusy || !consents.data} />
            </Row>
          ) : null}
          <Row label={t("experience.privacyLink")} onPress={() => router.push("/privacy")}><Icon name="shield" size={18} color={colors.muted} /></Row>
          <Row label={t("experience.rateChat")} onPress={() => router.push("/fori-rating")}><Icon name="sparkle" size={18} color={colors.muted} /></Row>
          {signedIn || signedOut ? <Row label={t("profile.download")} onPress={downloadData}>
            <Icon name="download" size={18} color={colors.muted} />
          </Row> : null}
          {signedIn || signedOut ? <Row label={t("profile.delete")} onPress={confirmDelete} disabled={busy || signingOut} danger last>
            <Icon name="trash" size={18} color={colors.danger} />
          </Row> : null}
        </Card>

        {status === "signedIn" ? (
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
  accountStatus: { alignSelf: "stretch", alignItems: "stretch", gap: 10, marginTop: 12, paddingHorizontal: 8 },
  accountActions: { gap: 10, marginTop: 8 },
  avatar: { width: 76, height: 76, borderRadius: 38, borderWidth: 3, borderColor: colors.white, alignItems: "center", justifyContent: "center", boxShadow: shadow.float },
  tags: { flexDirection: "row", flexWrap: "wrap", justifyContent: "center", gap: 6, marginTop: 6 },
  group: { paddingVertical: 6, paddingHorizontal: 16 },
  groupTitle: { paddingTop: 10, paddingBottom: 2 },
  row: { flexDirection: "row", alignItems: "center", justifyContent: "space-between", minHeight: 46, gap: 12 },
  rowDivider: { borderBottomWidth: 1, borderBottomColor: colors.line },
  brand: { alignItems: "center", gap: 6, paddingTop: 10, paddingBottom: 4 },
});
