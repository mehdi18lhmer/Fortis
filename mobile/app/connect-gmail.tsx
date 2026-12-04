import * as Clipboard from "expo-clipboard";
import { useRouter } from "expo-router";
import { useRef, useState } from "react";
import { Alert, StyleSheet, View } from "react-native";
import { ApiError, type ApiSession } from "../src/api/client";
import { useApiSession } from "../src/api/session";
import { useRemote } from "../src/api/useRemote";
import { Fori } from "../src/components/fori/Fori";
import { FormScreen, IconTile } from "../src/components/forms";
import { GmailLogo } from "../src/components/GmailLogo";
import { Icon } from "../src/components/Icon";
import { haptic } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { IconButton, LinkButton, PrimaryButton, ScreenHeader, SecondaryButton } from "../src/components/ui";
import { useDisplayUser } from "../src/features/account/store";
import { GMAIL_CONSENT_POLICY_VERSION, grantGmailDiscoveryConsent, listConsents, revokeConsent } from "../src/features/consents/api";
import { useSubscriptions } from "../src/features/subscriptions/store";
import { t } from "../src/i18n";
import { colors } from "../src/theme";

function BillingDisclosure() {
  return (
    <View style={styles.card}>
      <T size={14} weight="semibold">{t("gmail.readTitle")}</T>
      {[t("gmail.read1"), t("gmail.read2"), t("gmail.read3")].map((item) => (
        <View key={item} style={styles.item}>
          <View style={styles.mark}>
            <Icon name="check" size={12} color={colors.primary} strokeWidth={2.6} />
          </View>
          <T size={14} color={colors.ink2} style={{ flex: 1 }}>{item}</T>
        </View>
      ))}
    </View>
  );
}

function GmailPermission({ session, signIn }: { session: ApiSession; signIn: () => void }) {
  const remote = useRemote((signal) => listConsents(session, signal), [session]);
  const updating = useRef(false);
  const [busy, setBusy] = useState(false);
  const [updateFailed, setUpdateFailed] = useState(false);

  async function update(change: () => Promise<unknown>) {
    if (updating.current) return;
    updating.current = true;
    setUpdateFailed(false);
    setBusy(true);
    try {
      await change();
      haptic("success");
    } catch {
      setUpdateFailed(true);
      haptic("error");
    } finally {
      // A server write can succeed even if its response is lost. Read back the current permission.
      remote.reload();
      updating.current = false;
      setBusy(false);
    }
  }

  if (remote.loading || remote.refreshing || busy) {
    return <T size={14} color={colors.ink2}>{t("gmail.checking")}</T>;
  }
  if (remote.error instanceof ApiError && remote.error.kind === "UNAUTHORIZED") {
    return (
      <View style={styles.actions}>
        <T size={14} color={colors.ink2}>{t("gmail.signInRequired")}</T>
        <PrimaryButton label={t("auth.logIn")} onPress={signIn} />
      </View>
    );
  }
  if (remote.error || !remote.data) {
    return (
      <View style={styles.actions}>
        <T size={14} color={colors.ink2}>{t("gmail.loadError")}</T>
        <SecondaryButton label={t("account.retry")} onPress={remote.reload} />
      </View>
    );
  }

  const active = remote.data.consents.find((consent) =>
    consent.active && consent.sourceType === "EMAIL_RECEIPT" && consent.purpose === "DISCOVERY",
  );
  const gmail = active?.scope.provider === "GMAIL" ? active : undefined;
  const hasCurrentTerms = remote.data.policyVersion === GMAIL_CONSENT_POLICY_VERSION;
  const canGrant = hasCurrentTerms && gmail?.policyVersion !== remote.data.policyVersion;

  return (
    <View style={styles.actions}>
      <T size={14} weight="semibold" accessibilityLiveRegion="polite">
        {t(gmail ? "gmail.permissionSaved" : "gmail.permissionInactive")}
      </T>
      {updateFailed ? <T size={14} color={colors.danger}>{t("gmail.updateError")}</T> : null}
      {hasCurrentTerms ? (
        <>
          <T size={14} color={colors.ink2}>{t("gmail.draftTerms")}</T>
          <BillingDisclosure />
        </>
      ) : <T size={14} color={colors.ink2}>{t("gmail.termsUnavailable")}</T>}
      {canGrant ? (
        <>
          {active ? <T size={14} color={colors.ink2}>{t("gmail.replacePermission")}</T> : null}
          <PrimaryButton label={t("gmail.allow")} onPress={() => void update(() => grantGmailDiscoveryConsent(session))} />
        </>
      ) : null}
      {gmail ? (
        <SecondaryButton label={t("gmail.revoke")} onPress={() => void update(() => revokeConsent(session, gmail.id))} />
      ) : null}
    </View>
  );
}

export default function ConnectGmail() {
  const router = useRouter();
  const { setSource } = useSubscriptions();
  const { forwardingAddress } = useDisplayUser();

  const { session, status } = useApiSession();
  const signIn = () => router.push({ pathname: "/sign-up", params: { mode: "login", from: "gmail" } });

  const useForwarding = async () => {
    if (!forwardingAddress) {
      Alert.alert(t("common.unavailableTitle"), t("receipt.forwardUnavailable"));
      return;
    }
    try {
      await Clipboard.setStringAsync(forwardingAddress);
    } catch {
      // Clipboard unavailable — Connect sources still shows the address.
    }
    haptic("success");
    setSource("forwarding", true);
    router.back();
  };

  return (
    <FormScreen
      footer={<LinkButton label={t("gmail.forwarding")} onPress={useForwarding} />}
    >
      <ScreenHeader title={t("gmail.title")} left={<IconButton icon="arrowLeft" label={t("common.back")} onPress={() => router.back()} />} />

      <View style={styles.link}>
        <Fori pose="search" size={64} accessibilityLabel={t("gmail.foriA11y")} />
        <View style={styles.dots} accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
          {Array.from({ length: 5 }, (_, i) => (
            <View key={i} style={styles.dot} />
          ))}
        </View>
        <View accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
          <IconTile icon="mail" logo={<GmailLogo size={32} />} size={60} radius={18} />
        </View>
      </View>

      <T size={26} weight="bold" lh={1.18} tracking={-0.02} align="center" style={{ marginTop: 22 }} accessibilityRole="header">
        {t("gmail.heading")}
      </T>
      <T size={14} lh={1.5} color={colors.ink3} align="center" style={{ marginTop: 8, paddingHorizontal: 8 }}>
        {t("gmail.body")}
      </T>

      <View style={styles.cards}>
        {session ? (
          <GmailPermission key={`${session.baseUrl}/${session.userId}`} session={session} signIn={signIn} />
        ) : status === "loading" ? (
          <T size={14} color={colors.ink2}>{t("gmail.checking")}</T>
        ) : (
          <View style={styles.actions}>
            <T size={14} color={colors.ink2}>{t("gmail.signInRequired")}</T>
            <PrimaryButton label={t("auth.logIn")} onPress={signIn} />
          </View>
        )}
      </View>
    </FormScreen>
  );
}

const styles = StyleSheet.create({
  link: { flexDirection: "row", alignItems: "center", justifyContent: "center", gap: 14, marginTop: 24 },
  dots: { flexDirection: "row", gap: 4 },
  dot: { width: 6, height: 6, borderRadius: 3, backgroundColor: colors.primaryPale },
  cards: { gap: 16, marginTop: 22 },
  actions: { gap: 12 },
  card: {
    backgroundColor: colors.white,
    borderRadius: 24,
    paddingVertical: 16,
    paddingHorizontal: 16,
    gap: 12,
    borderWidth: 1,
    borderColor: colors.line,
    boxShadow: "0px 2px 8px rgba(17, 24, 39, 0.03)",
  },
  item: { flexDirection: "row", alignItems: "center", gap: 10 },
  mark: { width: 24, height: 24, borderRadius: 12, alignItems: "center", justifyContent: "center", backgroundColor: colors.primarySoft },
});
