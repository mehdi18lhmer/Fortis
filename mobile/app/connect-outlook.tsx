import { MicrosoftLogo } from "../src/components/MicrosoftLogo";
import { useIsFocused, useRouter } from "expo-router";
import * as Linking from "expo-linking";
import * as WebBrowser from "expo-web-browser";
import { useEffect, useRef, useState } from "react";
import { Alert, AppState, StyleSheet, View } from "react-native";
import type { ApiSession } from "../src/api/client";
import { useApiSession } from "../src/api/session";
import { useRemote } from "../src/api/useRemote";
import { Fori } from "../src/components/fori/Fori";
import { FormScreen, IconTile } from "../src/components/forms";
import { Icon } from "../src/components/Icon";
import { haptic } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { IconButton, LinkButton, PrimaryButton, ScreenHeader, SecondaryButton } from "../src/components/ui";
import {
  disconnect,
  liveOutlook,
  listConnections,
  outlookResult,
  scanOutlook,
  startOutlookConnection,
  type ApiConnection,
} from "../src/features/connections/api";
import {
  EMAIL_DISCOVERY_CONSENT_POLICY_VERSION,
  grantOutlookDiscoveryConsent,
  listConsents,
  revokeConsent,
} from "../src/features/consents/api";
import { t, useLanguage } from "../src/i18n";
import { colors } from "../src/theme";

function BillingDisclosure() {
  return (
    <View style={styles.disclosure}>
      <T size={14} weight="semibold">{t("outlook.readTitle")}</T>
      {[t("outlook.read1"), t("outlook.read2"), t("outlook.read3")].map((item) => (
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

const SCAN_WATCH_MS = 90_000;
const SCAN_POLL_MS = 3_000;

function lastScanLine(connection: ApiConnection): string {
  const scan = connection.lastScan;
  if (!scan) return t("outlook.scanNever");
  if (scan.status === "RUNNING") return t("outlook.scanStatusUnavailable");
  if (scan.status === "COMPLETED") {
    return t("outlook.scanDone", {
      when: new Date(scan.completedAt ?? scan.startedAt).toLocaleString(),
      emails: scan.messagesSeen,
      receipts: scan.receiptsFound,
    });
  }
  return t("outlook.scanFailed");
}

function OutlookAccount({ session, onMessage }: { session: ApiSession; onMessage: (message: string) => void }) {
  const router = useRouter();
  const remote = useRemote((signal) => listConnections(session, signal), [session]);
  const focused = useIsFocused();
  const [foreground, setForeground] = useState(AppState.currentState === "active");
  const [busy, setBusy] = useState(false);
  const actionInFlight = useRef(false);
  const [expired, setExpired] = useState(false);
  const live = liveOutlook(remote.data);
  const connected = live?.status === "ACTIVE";
  const pending = connected && remote.data?.outlookScanPending === true;
  const visible = focused && foreground;
  const canPoll = visible && pending && !expired && !remote.error && !remote.refreshing;

  useEffect(() => {
    const subscription = AppState.addEventListener("change", (state) => setForeground(state === "active"));
    return () => subscription.remove();
  }, []);

  useEffect(() => {
    if (visible) remote.reload();
  }, [visible, remote.reload]);

  useEffect(() => {
    if (!pending || expired) return;
    const timer = setTimeout(() => setExpired(true), SCAN_WATCH_MS);
    return () => clearTimeout(timer);
  }, [pending, expired]);

  useEffect(() => {
    if (!canPoll) return;
    const timer = setTimeout(remote.reload, SCAN_POLL_MS);
    return () => clearTimeout(timer);
  }, [canPoll, remote.reload]);

  function refreshStatus() {
    setExpired(false);
    remote.reload();
  }

  async function run(action: () => Promise<void>) {
    if (actionInFlight.current) return;
    actionInFlight.current = true;
    setBusy(true);
    try {
      await action();
    } catch {
      haptic("error");
      onMessage(t("outlook.actionError"));
    } finally {
      remote.reload();
      actionInFlight.current = false;
      setBusy(false);
    }
  }

  const connect = () =>
    run(async () => {
      const returnUri = Linking.createURL("connect-outlook", { scheme: "ma.fortis.app" });
      const { authorizationUrl } = await startOutlookConnection(session, returnUri);
      const result = await WebBrowser.openAuthSessionAsync(authorizationUrl, returnUri);
      if (result.type !== "success") {
        onMessage(t("outlook.browserClosed"));
        return;
      }
      const outcome = outlookResult(result.url);
      haptic(outcome === "connected" ? "success" : "error");
      onMessage(t(`outlook.result.${outcome}`));
    });

  const checkNow = () =>
    run(async () => {
      await scanOutlook(session);
      setExpired(false);
      haptic("success");
    });

  const disconnectAccount = (connection: ApiConnection) =>
    Alert.alert(t("outlook.disconnectTitle"), t("outlook.disconnectBody"), [
      { text: t("common.cancel"), style: "cancel" },
      {
        text: t("outlook.disconnect"),
        style: "destructive",
        onPress: () => void run(async () => {
          await disconnect(session, connection.id);
          setExpired(false);
          haptic("success");
        }),
      },
    ]);

  if (remote.loading) return <T size={14} color={colors.ink2}>{t("outlook.checking")}</T>;
  if (remote.error && !remote.data) {
    return (
      <View style={styles.actions}>
        <T size={14} color={colors.ink2}>{t("outlook.loadConnectionError")}</T>
        <SecondaryButton label={t("account.retry")} onPress={remote.reload} />
      </View>
    );
  }
  if (!remote.data?.outlookAvailable) {
    return <T size={14} color={colors.ink2}>{t("outlook.serverUnavailable")}</T>;
  }

  return (
    <View style={styles.actions}>
      {connected && live ? (
        <>
          <T size={14} weight="semibold">{t("outlook.connectedAs", { account: live.account ?? t("outlook.account") })}</T>
          <T size={14} color={colors.ink2} accessibilityLiveRegion="polite">
            {remote.error
              ? t("outlook.scanStatusUnavailable")
              : pending
                ? t(expired ? "outlook.scanStatusTimeout" : "outlook.scanRunning")
                : lastScanLine(live)}
          </T>
          {live.lastScan?.receiptsFound ? (
            <SecondaryButton label={t("outlook.review")} onPress={() => router.push("/discoveries")} />
          ) : null}
          {remote.error || (pending && expired) ? (
            <SecondaryButton label={t("outlook.refreshStatus")} onPress={refreshStatus} disabled={remote.refreshing} />
          ) : (
            <PrimaryButton
              label={t("outlook.checkNow")}
              onPress={checkNow}
              disabled={busy || pending || remote.refreshing}
            />
          )}
          <LinkButton label={t("outlook.disconnect")} onPress={() => disconnectAccount(live)} />
        </>
      ) : (
        <>
          {live?.status === "ERROR" ? <T size={14} color={colors.ink2}>{t("outlook.reconnectNeeded")}</T> : null}
          <PrimaryButton
            label={t(live?.status === "ERROR" ? "outlook.reconnect" : "outlook.connect")}
            onPress={connect}
            disabled={busy}
          />
        </>
      )}
    </View>
  );
}

function OutlookPermission({ session }: { session: ApiSession }) {
  const consents = useRemote((signal) => listConsents(session, signal), [session]);
  const connections = useRemote((signal) => listConnections(session, signal), [session]);
  const updating = useRef(false);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const [updateFailed, setUpdateFailed] = useState(false);

  const outlookConsent = consents.data?.consents.find((consent) =>
    consent.active && consent.sourceType === "EMAIL_RECEIPT" && consent.purpose === "DISCOVERY"
      && consent.scope.provider === "OUTLOOK",
  );
  const currentTerms = consents.data?.policyVersion === EMAIL_DISCOVERY_CONSENT_POLICY_VERSION;
  const canGrant = currentTerms && outlookConsent?.policyVersion !== consents.data?.policyVersion;

  async function update(change: () => Promise<void>) {
    if (updating.current) return;
    updating.current = true;
    setBusy(true);
    setUpdateFailed(false);
    try {
      await change();
      haptic("success");
    } catch {
      setUpdateFailed(true);
      haptic("error");
    } finally {
      consents.reload();
      connections.reload();
      updating.current = false;
      setBusy(false);
    }
  }

  if (consents.loading || consents.refreshing || connections.loading || busy) {
    return <T size={14} color={colors.ink2}>{t("outlook.checking")}</T>;
  }
  if (consents.error || !consents.data) {
    return (
      <View style={styles.actions}>
        <T size={14} color={colors.ink2}>{t("outlook.loadError")}</T>
        <SecondaryButton label={t("account.retry")} onPress={() => { consents.reload(); connections.reload(); }} />
      </View>
    );
  }

  const onConsentAndConnect = () =>
    void update(async () => {
      await grantOutlookDiscoveryConsent(session);
      setMessage(t("outlook.permissionSaved"));
      const returnUri = Linking.createURL("connect-outlook", { scheme: "ma.fortis.app" });
      const { authorizationUrl } = await startOutlookConnection(session, returnUri);
      const browser = await WebBrowser.openAuthSessionAsync(authorizationUrl, returnUri);
      if (browser.type === "success") {
        const outcome = outlookResult(browser.url);
        setMessage(t(`outlook.result.${outcome}`));
      } else {
        setMessage(t("outlook.browserClosed"));
      }
    });

  return (
    <View style={styles.actions}>
      {message ? <T size={14} weight="semibold" accessibilityLiveRegion="polite">{message}</T> : null}
      {updateFailed ? <T size={12} color={colors.danger}>{t("outlook.updateError")}</T> : null}
      {currentTerms ? (
        <>
          <T size={14} color={colors.ink2}>{t("outlook.draftTerms")}</T>
          <BillingDisclosure />
        </>
      ) : <T size={14} color={colors.ink2}>{t("outlook.termsUnavailable")}</T>}
      {outlookConsent ? (
        <>
          <T size={14} weight="semibold">{t("outlook.permissionSaved")}</T>
          {canGrant ? (
            <PrimaryButton label={t("outlook.updatePermission")} onPress={() => void update(async () => {
              await grantOutlookDiscoveryConsent(session);
            })} />
          ) : null}
          <OutlookAccount
            session={session}
            onMessage={setMessage}
          />
          <SecondaryButton
            label={t("outlook.revoke")}
            onPress={() => void update(async () => {
              const live = liveOutlook(await listConnections(session).catch(() => undefined));
              if (live) await disconnect(session, live.id);
              await revokeConsent(session, outlookConsent.id);
            })}
          />
        </>
      ) : canGrant ? (
        <>
          <T size={14} color={colors.ink2}>{t("outlook.permissionInactive")}</T>
          <PrimaryButton label={t("outlook.allowAndConnect")} onPress={onConsentAndConnect} />
        </>
      ) : (
        <T size={14} color={colors.ink2}>{t("outlook.permissionInactive")}</T>
      )}
    </View>
  );
}

export default function ConnectOutlook() {
  useLanguage();
  const router = useRouter();
  const { session, status } = useApiSession();
  const signIn = () => router.push({ pathname: "/sign-up", params: { mode: "login" } });

  return (
    <FormScreen>
      <ScreenHeader title={t("outlook.title")} left={
        <IconButton icon="arrowLeft" label={t("common.back")} onPress={() => router.back()} />
      } />
      <View style={styles.link}>
        <Fori pose="search" size={64} accessibilityLabel={t("outlook.foriA11y")} />
        <IconTile icon="mail" logo={<MicrosoftLogo size={32} />} size={60} radius={18} />
      </View>
      <T size={26} weight="bold" lh={1.18} tracking={-0.02} align="center" style={{ marginTop: 22 }}
        accessibilityRole="header">
        {t("outlook.heading")}
      </T>
      <T size={14} lh={1.5} color={colors.ink3} align="center" style={{ marginTop: 8, paddingHorizontal: 8 }}>
        {t("outlook.body")}
      </T>
      <View style={styles.cards}>
        {session ? (
          <OutlookPermission key={`${session.baseUrl}/${session.userId}`} session={session} />
        ) : status === "loading" ? (
          <T size={14} color={colors.ink2}>{t("outlook.checking")}</T>
        ) : (
          <View style={styles.actions}>
            <T size={14} color={colors.ink2}>{t("outlook.signInRequired")}</T>
            <PrimaryButton label={t("auth.logIn")} onPress={signIn} />
          </View>
        )}
      </View>
    </FormScreen>
  );
}

const styles = StyleSheet.create({
  link: { flexDirection: "row", alignItems: "center", justifyContent: "center", gap: 18, marginTop: 24 },
  cards: { gap: 16, marginTop: 22 },
  actions: { gap: 12 },
  disclosure: { backgroundColor: colors.white, borderRadius: 18, padding: 14, gap: 10 },
  item: { flexDirection: "row", alignItems: "flex-start", gap: 10 },
  mark: { width: 20, height: 20, borderRadius: 10, backgroundColor: colors.primaryPale, alignItems: "center", justifyContent: "center" },
});
