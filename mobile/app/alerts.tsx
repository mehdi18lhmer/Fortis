// Alerts (design screen 10): renewals, found subscriptions, questions, saved receipts.
import type { Subscription, SubscriptionAlert } from "@fortis/contracts";
import { LinearGradient } from "expo-linear-gradient";
import { useRouter } from "expo-router";
import { useMemo, useState } from "react";
import { LayoutAnimation, ScrollView, StyleSheet, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { GlassDock } from "../src/components/GlassDock";
import { useTabBarSpace } from "../src/components/TabBar";
import { Icon, type IconName } from "../src/components/Icon";
import { haptic, Tap } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { Card, EmptyState, FilterChips, IconButton, ScreenHeader, SectionHeader, SkyBackground, TopScrim } from "../src/components/ui";
import { useSubscriptions } from "../src/features/subscriptions/store";
import { t } from "../src/i18n";
import { cycleLabel, daysUntil, formatAgo, formatDay, formatMoney, formatWhen } from "../src/lib/format";
import { colors, gradients, PAGE_X, radius, shadow } from "../src/theme";

type Filter = "all" | "RENEWAL" | "FOUND" | "NEEDS_INFO";

const REMINDER_OPTIONS = [1, 3, 7];

const ICONS: Record<SubscriptionAlert["kind"], IconName> = {
  RENEWAL: "calendar",
  FOUND: "search",
  NEEDS_INFO: "info",
  SAVED: "check",
};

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
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const dockSpace = useTabBarSpace();
  const { state, markRead, markAllRead, setReminderDays } = useSubscriptions();
  const [filter, setFilter] = useState<Filter>("all");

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
  const hasUnread = state.alerts.some((a) => !a.read);

  const open = (alert: SubscriptionAlert) => {
    markRead(alert.id);
    router.push(alert.kind === "NEEDS_INFO" ? `/choose-plan/${alert.subscriptionId}` : `/subscription/${alert.subscriptionId}`);
  };

  const cycleReminder = () => {
    const index = REMINDER_OPTIONS.indexOf(state.reminderDays);
    setReminderDays(REMINDER_OPTIONS[(index + 1) % REMINDER_OPTIONS.length]!);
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
                onPress={() => {
                  haptic("success");
                  LayoutAnimation.configureNext(LayoutAnimation.Presets.easeInEaseOut);
                  markAllRead();
                }}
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
            { key: "FOUND", label: t("alerts.filterFound") },
            { key: "NEEDS_INFO", label: t("alerts.filterNeedsInfo") },
          ]}
        />

        {items.length === 0 ? (
          <Card>
            <EmptyState icon="bell" title={t("alerts.empty")} />
          </Card>
        ) : null}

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

        <View style={styles.reminders}>
          <T size={14} weight="medium" style={{ flex: 1 }}>{t("alerts.reminders")}</T>
          <Tap onPress={cycleReminder} haptics="selection" style={styles.reminderButton} accessibilityLabel={`${t("alerts.reminders")}: ${t("alerts.daysBefore", { count: state.reminderDays })}`} accessibilityHint={t("alerts.remindersHint")}>
            <T size={13} weight="semibold" color={colors.white}>{t("alerts.daysBefore", { count: state.reminderDays })}</T>
            <Icon name="chevronRight" size={14} color={colors.white} />
          </Tap>
        </View>
      </ScrollView>
      <View style={{ position: "absolute", left: 18, right: 18, bottom: Math.max(insets.bottom, 12) }}><GlassDock selected="alerts" /></View>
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
  reminderButton: { flexDirection: "row", alignItems: "center", gap: 6, height: 40, paddingHorizontal: 16, borderRadius: radius.md, backgroundColor: colors.primary },
});
