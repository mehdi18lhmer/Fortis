// Alerts (design screen 10): renewals, found subscriptions, questions, saved receipts.
import type { ApiSubscription, Subscription, SubscriptionAlert } from "@fortis/contracts";
import Constants from "expo-constants";
import { useRouter } from "expo-router";
import * as Notifications from "expo-notifications";
import { useMemo, useState, type ReactNode } from "react";
import { ActivityIndicator, Alert, LayoutAnimation, Platform, ScrollView, StyleSheet, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { useApiSession } from "../../src/api/session";
import { useRemote } from "../../src/api/useRemote";
import { useTabBarSpace } from "../../src/components/TabBar";
import { Icon } from "../../src/components/Icon";
import { haptic, Tap } from "../../src/components/Tap";
import { T } from "../../src/components/Text";
import { Card, EmptyState, FilterChips, Toggle, TopScrim } from "../../src/components/ui";
import { fetchSubscriptions } from "../../src/features/account-subscriptions/api";
import { formatDecimal } from "../../src/features/account-subscriptions/labels";
import {
  disablePush,
  fetchNotifications,
  fetchPushStatus,
  fetchReminderPreferences,
  markAllNotificationsRead,
  markNotificationRead,
  registerPushToken,
  updateReminderPreferences,
  type ApiNotification,
} from "../../src/features/notifications/api";
import { notificationIcon, usesRenewalCopy } from "../../src/features/notifications/present";
import { grantPushNotificationConsent, listConsents } from "../../src/features/consents/api";
import { useSubscriptions } from "../../src/features/subscriptions/store";
import { getLocale, t, useLanguage } from "../../src/i18n";
import { cycleLabel, daysUntil, formatDay, formatMoney, formatWhen } from "../../src/lib/format";
import { colors, PAGE_X, radius } from "../../src/theme";
import { groupByNotificationDate } from "../../src/features/notifications/groupByDate";
import { NotificationRow } from "../../src/features/notifications/NotificationRow";

type Filter = "all" | "RENEWAL" | "TRIAL" | "FOUND" | "NEEDS_INFO";

const REMINDER_OPTIONS = [1, 3, 7];

function NotificationSection({ title, children }: { title: string; children: ReactNode }) {
  return <View style={styles.section}>
    <T size={18} weight="semibold" accessibilityRole="header">{title}</T>
    <View>{children}</View>
  </View>;
}

function remoteTitle(notification: ApiNotification): string {
  if (notification.type === "TRIAL") return t("alerts.trialTitle");
  if (notification.type === "RENEWAL") return t("alerts.remoteRenewalTitle");
  return notification.title || t("alerts.title");
}

function remoteCopy(notification: ApiNotification, subscriptions: ApiSubscription[] | undefined) {
  if (!usesRenewalCopy(notification.type)) {
    return { title: notification.title || t("alerts.title"), body: notification.body || t("alerts.notificationBody") };
  }
  const subscription = subscriptions?.find((item) => item.id === notification.subscriptionId);
  if (!subscription?.nextRenewal) {
    return { title: remoteTitle(notification), body: t("alerts.notificationBody") };
  }
  const date = formatDay(subscription.nextRenewal);
  if (notification.type === "TRIAL") {
    return {
      title: t("alerts.trialTitle"),
      body: t("alerts.trialBody", { name: subscription.merchant, date }),
    };
  }
  const amount = subscription.price.amount && subscription.price.currency
    ? formatDecimal(subscription.price.amount, subscription.price.currency, getLocale())
    : t("alerts.unknownAmount");
  return {
    title: t("renewal.phrase", {
      name: subscription.merchant,
      when: formatWhen(daysUntil(subscription.nextRenewal)),
    }),
    body: t("alerts.renewalBody", { amount, date }),
  };
}

function copyFor(alert: SubscriptionAlert, sub: Subscription): { title: string; body: string } {
  const amount = formatMoney(sub.price);
  const cycle = cycleLabel(sub.cycle).toLowerCase();
  switch (alert.kind) {
    case "RENEWAL":
      return {
        title: t("renewal.phrase", { name: sub.merchant, when: formatWhen(daysUntil(sub.nextRenewalAt)) }),
        body: t("alerts.renewalBody", { amount, date: formatDay(sub.nextRenewalAt) }),
      };
    case "FOUND":
      return { title: t("alerts.foundTitle"), body: t("alerts.foundBody", { name: sub.name, amount, cycle }) };
    case "NEEDS_INFO":
      return { title: t("insights.planQuestion", { name: sub.merchant }), body: t("alerts.needsInfoBody") };
    case "SAVED":
      return { title: t("alerts.savedTitle", { name: sub.merchant }), body: t("alerts.savedBody", { amount, cycle, date: formatDay(sub.nextRenewalAt) }) };
  }
}

export default function Alerts() {
  useLanguage();
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const dockSpace = useTabBarSpace();
  const { status, session } = useApiSession();
  const signedIn = status === "signedIn" && session !== null;
  const { state, markRead, markAllRead, setReminderDays } = useSubscriptions();
  const inbox = useRemote((signal) => fetchNotifications(session!, signal), [session], signedIn);
  const subscriptions = useRemote((signal) => fetchSubscriptions(session!, signal), [session], signedIn);
  const push = useRemote((signal) => fetchPushStatus(session!, signal), [session], signedIn);
  const preferences = useRemote((signal) => fetchReminderPreferences(session!, signal), [session], signedIn);
  const [filter, setFilter] = useState<Filter>("all");
  const [pushBusy, setPushBusy] = useState(false);
  const [settingsOpen, setSettingsOpen] = useState(false);
  const reminderDays = signedIn
    ? preferences.data?.renewalLeadDays ?? state.reminderDays
    : state.reminderDays;

  const items = useMemo(
    () =>
      state.alerts
        .map((alert) => ({ alert, sub: state.subscriptions.find((s) => s.id === alert.subscriptionId) }))
        .filter((item): item is { alert: SubscriptionAlert; sub: Subscription } => Boolean(item.sub))
        .filter(({ alert }) => filter === "all" || alert.kind === filter),
    [filter, state.alerts, state.subscriptions],
  );
  const remoteNotifications = (inbox.data?.notifications ?? []).filter((notification) =>
    filter === "all" || notification.type === filter);
  const localGroups = groupByNotificationDate(items, item => item.alert.createdAt);
  const remoteGroups = groupByNotificationDate(remoteNotifications, notification => notification.createdAt);
  const hasUnread = signedIn
    ? (inbox.data?.notifications ?? []).some((notification) => notification.readAt === null)
    : state.alerts.some((a) => !a.read);

  const open = (alert: SubscriptionAlert) => {
    markRead(alert.id);
    router.push(alert.kind === "NEEDS_INFO" ? `/choose-plan/${alert.subscriptionId}` : `/subscription/${alert.subscriptionId}`);
  };

  const markAll = async () => {
    haptic("success");
    LayoutAnimation.configureNext(LayoutAnimation.Presets.easeInEaseOut);
    if (signedIn && session) {
      try {
        await markAllNotificationsRead(session);
        inbox.reload();
      } catch {
        Alert.alert(t("common.unavailableTitle"), t("alerts.actionFailed"));
      }
    } else {
      markAllRead();
    }
  };

  const cycleReminder = async () => {
    const index = REMINDER_OPTIONS.indexOf(reminderDays);
    const next = REMINDER_OPTIONS[(index + 1) % REMINDER_OPTIONS.length]!;
    if (!signedIn || !session) {
      setReminderDays(next);
      return;
    }
    try {
      await updateReminderPreferences(session, next);
      preferences.reload();
    } catch {
      Alert.alert(t("common.unavailableTitle"), t("alerts.preferenceFailed"));
    }
  };

  const registerPush = async (policyVersion: string | null) => {
    if (!session || pushBusy) return;
    const projectId = process.env.EXPO_PUBLIC_EAS_PROJECT_ID?.trim()
      || Constants.easConfig?.projectId
      || Constants.expoConfig?.extra?.eas?.projectId;
    if (!projectId) {
      Alert.alert(t("alerts.pushUnavailableTitle"), t("alerts.pushProjectMissing"));
      return;
    }
    if (Platform.OS !== "ios" && Platform.OS !== "android") {
      Alert.alert(t("alerts.pushUnavailableTitle"), t("alerts.pushUnsupported"));
      return;
    }

    setPushBusy(true);
    try {
      if (Platform.OS === "android") {
        await Notifications.setNotificationChannelAsync("reminders", {
          name: t("alerts.pushChannel"),
          importance: Notifications.AndroidImportance.HIGH,
          sound: "default",
        });
      }
      const current = await Notifications.getPermissionsAsync();
      const permission = current.granted ? current : await Notifications.requestPermissionsAsync();
      if (!permission.granted) {
        Alert.alert(t("alerts.pushUnavailableTitle"), t("alerts.pushPermissionDenied"));
        return;
      }
      if (policyVersion) await grantPushNotificationConsent(session, policyVersion);
      const token = await Notifications.getExpoPushTokenAsync({ projectId });
      await registerPushToken(session, token.data, Platform.OS === "ios" ? "IOS" : "ANDROID");
      push.reload();
    } catch {
      Alert.alert(t("alerts.pushUnavailableTitle"), t("alerts.pushFailed"));
    } finally {
      setPushBusy(false);
    }
  };

  const togglePush = async (enabled: boolean) => {
    if (!session || pushBusy) return;
    if (enabled) {
      try {
        const consentList = await listConsents(session);
        const hasConsent = consentList.consents.some((consent) =>
          consent.active
          && consent.sourceType === "PUSH_NOTIFICATION"
          && consent.purpose === "NOTIFICATIONS"
          && consent.scope.provider === "EXPO");
        if (hasConsent) {
          await registerPush(null);
        } else {
          Alert.alert(t("alerts.pushConsentTitle"), t("alerts.pushConsentBody"), [
            { text: t("common.cancel"), style: "cancel" },
            { text: t("alerts.pushEnable"), onPress: () => void registerPush(consentList.policyVersion) },
          ]);
        }
      } catch {
        Alert.alert(t("alerts.pushUnavailableTitle"), t("alerts.pushFailed"));
      }
      return;
    }

    setPushBusy(true);
    try {
      await disablePush(session);
      push.reload();
    } catch {
      Alert.alert(t("alerts.pushUnavailableTitle"), t("alerts.pushFailed"));
    } finally {
      setPushBusy(false);
    }
  };

  const openRemote = async (notification: ApiNotification) => {
    if (!session) return;
    try {
      if (notification.readAt === null) await markNotificationRead(session, notification.id);
      inbox.reload();
      if (notification.subscriptionId) {
        router.push(`/account-subscription/${notification.subscriptionId}`);
      }
    } catch {
      Alert.alert(t("common.unavailableTitle"), t("alerts.actionFailed"));
    }
  };

  const renderItem = ({ alert, sub }: { alert: SubscriptionAlert; sub: Subscription }) => {
    const { title, body } = copyFor(alert, sub);
    return <NotificationRow key={alert.id} title={title} body={body} createdAt={alert.createdAt}
      merchant={sub.merchant} unread={!alert.read} onPress={() => open(alert)} />;
  };

  const renderRemoteItem = (notification: ApiNotification) => {
    const { title, body } = remoteCopy(notification, subscriptions.data);
    const subscription = subscriptions.data?.find(item => item.id === notification.subscriptionId);
    // Only renewal/trial reminders are about one subscription; other notices (an overlap concerns several)
    // show their type's icon instead of one merchant's logo.
    const merchant = usesRenewalCopy(notification.type) ? subscription?.merchant : undefined;
    return <NotificationRow key={notification.id} title={title} body={body} createdAt={notification.createdAt}
      merchant={merchant} icon={notificationIcon(notification.type)} unread={notification.readAt === null}
      onPress={() => void openRemote(notification)} />;
  };

  return (
    <View style={styles.screen}>
      <ScrollView contentContainerStyle={[styles.content, { paddingTop: insets.top + 12, paddingBottom: dockSpace }]} showsVerticalScrollIndicator={false}>
        <View style={styles.toolbar}>
          <Tap accessibilityRole="button" accessibilityLabel={t("common.back")} style={styles.toolbarButton}
            onPress={() => (router.canGoBack() ? router.back() : router.replace("/home"))}>
            <Icon name="arrowLeft" size={26} color={colors.ink} />
          </Tap>
          <Tap accessibilityRole="button" accessibilityLabel={t("alerts.settings")} accessibilityState={{ expanded: settingsOpen }}
            style={[styles.toolbarButton, settingsOpen && styles.toolbarButtonOn]}
            onPress={() => setSettingsOpen(open => !open)}>
            <Icon name="settings" size={26} color={settingsOpen ? colors.primary : colors.ink} />
          </Tap>
        </View>

        <T size={36} weight="bold" tracking={-0.035} accessibilityRole="header" style={styles.title}>{t("alerts.notificationsTitle")}</T>
        {hasUnread ? <Tap onPress={() => void markAll()} style={styles.markAll} accessibilityLabel={t("alerts.markAll")}>
          <Icon name="checkDouble" size={17} color={colors.primary} />
          <T size={13} weight="semibold" color={colors.primary}>{t("alerts.markAll")}</T>
        </Tap> : null}

        {settingsOpen ? <View style={styles.settingsPanel}>
          <T size={17} weight="semibold" accessibilityRole="header">{t("alerts.settings")}</T>
          <FilterChips<Filter>
            value={filter}
            onChange={(f) => {
              LayoutAnimation.configureNext(LayoutAnimation.Presets.easeInEaseOut);
              setFilter(f);
            }}
            options={[
              { key: "all", label: t("alerts.filterAll") },
              { key: "RENEWAL", label: t("alerts.filterRenewals") },
              { key: "TRIAL", label: t("alerts.filterTrials") },
              { key: "FOUND", label: t("alerts.filterFound") },
              { key: "NEEDS_INFO", label: t("alerts.filterNeedsInfo") },
            ]}
          />
          <View style={styles.reminders}>
            <T size={14} weight="medium" style={{ flex: 1 }}>{t("alerts.reminders")}</T>
            <Tap onPress={() => void cycleReminder()} disabled={signedIn && preferences.loading} haptics="selection"
              style={styles.reminderButton} accessibilityLabel={`${t("alerts.reminders")}: ${t("alerts.daysBefore", { count: reminderDays })}`} accessibilityHint={t("alerts.remindersHint")}>
              <T size={13} weight="semibold" color={colors.primary}>{t("alerts.daysBefore", { count: reminderDays })}</T>
              <Icon name="chevronRight" size={14} color={colors.primary} />
            </Tap>
          </View>
          {signedIn ? <View style={styles.pushPreference}>
            <View style={{ flex: 1, gap: 3 }}>
              <T size={14} weight="medium">{t("alerts.pushTitle")}</T>
              <T size={12} lh={1.4} color={colors.muted}>{t("alerts.pushBody")}</T>
            </View>
            <Toggle value={push.data?.enabled ?? false} disabled={push.loading || pushBusy}
              label={t("alerts.pushTitle")} onValueChange={(enabled) => void togglePush(enabled)} />
          </View> : null}
        </View> : null}

        {status === "loading" ? <View style={styles.loading}><ActivityIndicator color={colors.primary} accessibilityLabel={t("common.loading")} /></View>
          : signedIn ? <>
            {inbox.loading && !inbox.data ? <View style={styles.loading}><ActivityIndicator color={colors.primary} accessibilityLabel={t("common.loading")} /></View> : null}
            {inbox.error ? <Card style={styles.stateCard}>
              <T size={14} color={colors.danger}>{t("alerts.loadFailed")}</T>
              <Tap onPress={inbox.reload} style={styles.retry}><T size={14} weight="semibold" color={colors.primary}>{t("common.retry")}</T></Tap>
            </Card> : null}
            {remoteNotifications.length === 0 && !inbox.loading && inbox.data ? <EmptyState icon="bell" title={t("alerts.empty")} /> : null}
            {remoteGroups.today.length > 0 ? <NotificationSection title={t("time.todayCap")}>{remoteGroups.today.map(renderRemoteItem)}</NotificationSection> : null}
            {remoteGroups.recent.length > 0 ? <NotificationSection title={t("alerts.mostRecent")}>{remoteGroups.recent.map(renderRemoteItem)}</NotificationSection> : null}
          </> : <>
            {items.length === 0 ? <EmptyState icon="bell" title={t("alerts.empty")} /> : null}
            {localGroups.today.length > 0 ? <NotificationSection title={t("time.todayCap")}>{localGroups.today.map(renderItem)}</NotificationSection> : null}
            {localGroups.recent.length > 0 ? <NotificationSection title={t("alerts.mostRecent")}>{localGroups.recent.map(renderItem)}</NotificationSection> : null}
          </>}
      </ScrollView>
      <TopScrim rgb="255,255,255" />
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.white },
  content: { paddingHorizontal: PAGE_X },
  toolbar: { flexDirection: "row", alignItems: "center", justifyContent: "space-between" },
  toolbarButton: { width: 44, height: 44, borderRadius: 22, alignItems: "center", justifyContent: "center" },
  toolbarButtonOn: { backgroundColor: colors.primarySoft },
  title: { marginTop: 24, marginBottom: 24 },
  markAll: { flexDirection: "row", alignItems: "center", gap: 6, alignSelf: "flex-end", paddingVertical: 8 },
  section: { marginTop: 24 },
  settingsPanel: { padding: 16, gap: 16, borderRadius: 20, borderWidth: 1, borderColor: colors.line, marginBottom: 8 },
  reminders: { flexDirection: "row", alignItems: "center", gap: 10 },
  pushPreference: { flexDirection: "row", alignItems: "center", gap: 12, paddingTop: 16, borderTopWidth: 1, borderTopColor: colors.line },
  reminderButton: { flexDirection: "row", alignItems: "center", gap: 6, minHeight: 40, paddingHorizontal: 12,
    borderRadius: radius.md, backgroundColor: colors.primarySoft },
  stateCard: { gap: 8, borderRadius: 16, boxShadow: "none", marginTop: 24 },
  loading: { paddingVertical: 40, alignItems: "center" },
  retry: { alignSelf: "flex-start", paddingVertical: 8 },
});
