// Alerts (design screen 10): renewals, found subscriptions, questions, saved receipts.
import type { ApiSubscription, Subscription, SubscriptionAlert } from "@fortis/contracts";
import Constants from "expo-constants";
import { LinearGradient } from "expo-linear-gradient";
import { useRouter } from "expo-router";
import * as Notifications from "expo-notifications";
import { useMemo, useState } from "react";
import { Alert, LayoutAnimation, Platform, ScrollView, StyleSheet, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { useApiSession } from "../../src/api/session";
import { useRemote } from "../../src/api/useRemote";
import { useTabBarSpace } from "../../src/components/TabBar";
import { Icon, type IconName } from "../../src/components/Icon";
import { haptic, Tap } from "../../src/components/Tap";
import { T } from "../../src/components/Text";
import { Card, EmptyState, FilterChips, IconButton, ScreenHeader, SectionHeader, SkyBackground, Toggle, TopScrim } from "../../src/components/ui";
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
import { cycleLabel, daysUntil, formatAgo, formatDay, formatMoney, formatWhen } from "../../src/lib/format";
import { colors, gradients, PAGE_X, radius, shadow } from "../../src/theme";

type Filter = "all" | "RENEWAL" | "TRIAL" | "FOUND" | "NEEDS_INFO";

const REMINDER_OPTIONS = [1, 3, 7];

const ICONS: Record<SubscriptionAlert["kind"], IconName> = {
  RENEWAL: "calendar",
  FOUND: "search",
  NEEDS_INFO: "info",
  SAVED: "check",
};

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
  const reminderDays = signedIn
    ? preferences.data?.renewalLeadDays ?? state.reminderDays
    : state.reminderDays;

  const items = useMemo(
    () =>
      state.alerts
        .map((alert) => ({ alert, sub: state.subscriptions.find((s) => s.id === alert.subscriptionId) }))
        .filter((item): item is { alert: SubscriptionAlert; sub: Subscription } => Boolean(item.sub))
        .filter(({ alert }) => filter === "all" || alert.kind === filter)
        .sort((a, b) => b.alert.createdAt.localeCompare(a.alert.createdAt)),
    [filter, state.alerts, state.subscriptions],
  );
  const fresh = items.filter((i) => !i.alert.read);
  const earlier = items.filter((i) => i.alert.read);
  const remoteNotifications = (inbox.data?.notifications ?? []).filter((notification) =>
    filter === "all" || notification.type === filter);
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

  const renderItem = ({ alert, sub }: { alert: SubscriptionAlert; sub: Subscription }, highlight: boolean) => {
    const { title, body } = copyFor(alert, sub);
    const icon = ICONS[alert.kind];
    return (
      <Tap key={alert.id} onPress={() => open(alert)} pressScale={0.98} haptics="selection" style={styles.item} accessibilityRole="link" accessibilityLabel={`${title}. ${body}`}>
        {highlight && alert.kind === "RENEWAL" ? (
          <LinearGradient colors={gradients.primary} style={styles.itemIcon}>
            <Icon name={icon} size={20} color={colors.white} />
          </LinearGradient>
        ) : (
          <View style={[styles.itemIcon, { backgroundColor: colors.primarySoft }]}>
            <Icon name={icon} size={20} color={colors.primary} />
          </View>
        )}
        <View style={{ flex: 1, gap: 3 }}>
          <View style={styles.itemHead}>
            <T size={15} weight="semibold" style={{ flex: 1 }}>{title}</T>
            {!alert.read ? <View style={styles.unread} accessibilityLabel={t("alerts.unread")} /> : null}
          </View>
          <T size={13} lh={1.4} color={colors.ink3}>{body}</T>
          <View style={styles.time}>
            <Icon name="clock" size={14} color={colors.muted} />
            <T size={12} color={colors.muted}>{formatAgo(alert.createdAt)}</T>
          </View>
        </View>
      </Tap>
    );
  };

  const renderRemoteItem = (notification: ApiNotification, highlight: boolean) => {
    const { title, body } = remoteCopy(notification, subscriptions.data);
    const icon: IconName = notificationIcon(notification.type);
    return (
      <Tap
        key={notification.id}
        onPress={() => void openRemote(notification)}
        pressScale={0.98}
        haptics="selection"
        style={styles.item}
        accessibilityRole="link"
        accessibilityLabel={`${title}. ${body}`}
      >
        {highlight && notification.type !== "OTHER" ? (
          <LinearGradient colors={gradients.primary} style={styles.itemIcon}>
            <Icon name={icon} size={20} color={colors.white} />
          </LinearGradient>
        ) : (
          <View style={[styles.itemIcon, { backgroundColor: colors.primarySoft }]}>
            <Icon name={icon} size={20} color={colors.primary} />
          </View>
        )}
        <View style={{ flex: 1, gap: 3 }}>
          <View style={styles.itemHead}>
            <T size={15} weight="semibold" style={{ flex: 1 }}>{title}</T>
            {notification.readAt === null ? <View style={styles.unread} accessibilityLabel={t("alerts.unread")} /> : null}
          </View>
          <T size={13} lh={1.4} color={colors.ink3}>{body}</T>
          <View style={styles.time}>
            <Icon name="clock" size={14} color={colors.muted} />
            <T size={12} color={colors.muted}>{formatAgo(notification.createdAt)}</T>
          </View>
        </View>
      </Tap>
    );
  };

  return (
    <View style={styles.screen}>
      <SkyBackground />
      <ScrollView contentContainerStyle={[styles.content, { paddingTop: insets.top + 12, paddingBottom: dockSpace }]} showsVerticalScrollIndicator={false}>
        <ScreenHeader
          title={t("alerts.title")}
          left={<IconButton icon="arrowLeft" label={t("common.back")} onPress={() => (router.canGoBack() ? router.back() : router.replace("/home"))} />}
          right={
            hasUnread ? (
              <IconButton
                icon="checkDouble"
                label={t("alerts.markAll")}
                onPress={() => void markAll()}
              />
            ) : null
          }
        />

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

        {signedIn ? (
          <>
            {inbox.loading && !inbox.data ? <Card><T size={13} color={colors.muted}>{t("common.loading")}</T></Card> : null}
            {inbox.error ? (
              <Card style={{ gap: 8 }}>
                <T size={13} color={colors.danger}>{t("alerts.loadFailed")}</T>
                <Tap onPress={inbox.reload} style={styles.retry}><T size={13} weight="semibold" color={colors.primary}>{t("common.retry")}</T></Tap>
              </Card>
            ) : null}
            {remoteNotifications.length === 0 && !inbox.loading && inbox.data ? (
              <Card><EmptyState icon="bell" title={t("alerts.empty")} /></Card>
            ) : null}
            {remoteNotifications.some((notification) => notification.readAt === null) ? (
              <>
                <SectionHeader title={t("alerts.new")} />
                <View style={styles.list}>
                  {remoteNotifications.filter((notification) => notification.readAt === null).map((notification) => renderRemoteItem(notification, true))}
                </View>
              </>
            ) : null}
            {remoteNotifications.some((notification) => notification.readAt !== null) ? (
              <>
                <SectionHeader title={t("alerts.earlier")} />
                <View style={styles.list}>
                  {remoteNotifications.filter((notification) => notification.readAt !== null).map((notification) => renderRemoteItem(notification, false))}
                </View>
              </>
            ) : null}
          </>
        ) : (
          <>
            {items.length === 0 ? <Card><EmptyState icon="bell" title={t("alerts.empty")} /></Card> : null}
            {fresh.length > 0 ? (
              <>
                <SectionHeader title={t("alerts.new")} />
                <View style={styles.list}>{fresh.map((item) => renderItem(item, true))}</View>
              </>
            ) : null}
            {earlier.length > 0 ? (
              <>
                <SectionHeader title={t("alerts.earlier")} />
                <View style={styles.list}>{earlier.map((item) => renderItem(item, false))}</View>
              </>
            ) : null}
          </>
        )}

        <View style={styles.reminders}>
          <T size={14} weight="medium" style={{ flex: 1 }}>{t("alerts.reminders")}</T>
          <Tap onPress={() => void cycleReminder()} disabled={signedIn && preferences.loading} haptics="selection" style={styles.reminderButton} accessibilityLabel={`${t("alerts.reminders")}: ${t("alerts.daysBefore", { count: reminderDays })}`} accessibilityHint={t("alerts.remindersHint")}>
            <T size={13} weight="semibold" color={colors.white}>{t("alerts.daysBefore", { count: reminderDays })}</T>
            <Icon name="chevronRight" size={14} color={colors.white} />
          </Tap>
        </View>

        {signedIn ? (
          <View style={styles.pushPreference}>
            <View style={{ flex: 1, gap: 3 }}>
              <T size={14} weight="medium">{t("alerts.pushTitle")}</T>
              <T size={12} lh={1.4} color={colors.muted}>{t("alerts.pushBody")}</T>
            </View>
            <Toggle
              value={push.data?.enabled ?? false}
              disabled={push.loading || pushBusy}
              label={t("alerts.pushTitle")}
              onValueChange={(enabled) => void togglePush(enabled)}
            />
          </View>
        ) : null}
      </ScrollView>
      <TopScrim />
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.canvas },
  content: { paddingHorizontal: PAGE_X, gap: 12 },
  list: { gap: 10 },
  item: {
    flexDirection: "row",
    gap: 12,
    paddingVertical: 14,
    paddingHorizontal: 16,
    backgroundColor: colors.white,
    borderRadius: radius.card,
    borderWidth: 1,
    borderColor: colors.line,
    boxShadow: shadow.card,
  },
  itemIcon: { width: 44, height: 44, borderRadius: 22, alignItems: "center", justifyContent: "center" },
  itemHead: { flexDirection: "row", justifyContent: "space-between", gap: 8 },
  unread: { width: 8, height: 8, marginTop: 6, borderRadius: 4, backgroundColor: colors.primary },
  time: { flexDirection: "row", alignItems: "center", gap: 5 },
  reminders: {
    flexDirection: "row",
    alignItems: "center",
    gap: 10,
    paddingVertical: 12,
    paddingRight: 12,
    paddingLeft: 16,
    backgroundColor: colors.white,
    borderRadius: radius.card,
    borderWidth: 1,
    borderColor: colors.line,
    boxShadow: shadow.card,
  },
  pushPreference: {
    flexDirection: "row",
    alignItems: "center",
    gap: 12,
    padding: 16,
    backgroundColor: colors.white,
    borderRadius: radius.card,
    borderWidth: 1,
    borderColor: colors.line,
    boxShadow: shadow.card,
  },
  retry: { alignSelf: "flex-start", paddingVertical: 6 },
  reminderButton: { flexDirection: "row", alignItems: "center", gap: 6, height: 40, paddingHorizontal: 16, borderRadius: radius.md, backgroundColor: colors.primary },
});
