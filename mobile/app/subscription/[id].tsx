// Subscription detail (design screen 7).
import { useLocalSearchParams, useRouter } from "expo-router";
import { useState } from "react";
import { LayoutAnimation, ScrollView, Share, StyleSheet, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Icon } from "../../src/components/Icon";
import { haptic, Tap } from "../../src/components/Tap";
import { T } from "../../src/components/Text";
import { BOTTOM_BAR_SPACE, BottomBar, Card, EmptyState, IconButton, LetterTile, PrimaryButton, ScreenHeader, SecondaryButton, SkyBackground, Tag, TopScrim } from "../../src/components/ui";
import { coverageNote, recommendationText, tileFor } from "../../src/features/subscriptions/present";
import { activeDays, recommendationFor } from "../../src/features/subscriptions/selectors";
import { useSubscription, useSubscriptions } from "../../src/features/subscriptions/store";
import { t, useLanguage } from "../../src/i18n";
import { addDays, cycleLabel, daysUntil, formatDay, formatMoney } from "../../src/lib/format";
import { colors, PAGE_X } from "../../src/theme";

function UsageBars({ minutes }: { minutes: number[] }) {
  const peak = Math.max(1, ...minutes);
  return (
    <View style={styles.bars}>
      {minutes.map((m, i) => (
        <View key={i} style={[styles.bar, { height: m > 0 ? `${Math.max(30, (m / peak) * 100)}%` : "10%", backgroundColor: m > 0 ? colors.primary : colors.barIdle }]} />
      ))}
    </View>
  );
}

export default function SubscriptionDetail() {
  useLanguage();
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const { id } = useLocalSearchParams<{ id: string }>();
  const sub = useSubscription(id);
  const { state, keepPlan, setReminder } = useSubscriptions();
  const [showReceipt, setShowReceipt] = useState(false);

  const back = () => (router.canGoBack() ? router.back() : router.replace("/(tabs)/subscriptions"));

  if (!sub) {
    return (
      <View style={[styles.screen, { paddingTop: insets.top + 12, paddingHorizontal: PAGE_X }]}>
        <SkyBackground />
        <ScreenHeader title={t("detail.title")} left={<IconButton icon="arrowLeft" label={t("common.back")} onPress={back} />} />
        <EmptyState icon="info" title={t("detail.missing")} />
      </View>
    );
  }

  const tile = tileFor(sub);
  const yearly = sub.cycle === "YEARLY" ? sub.price.amount : sub.price.amount * 12;
  const days = activeDays(sub);
  const rec = recommendationFor(sub);
  const remindAt = addDays(new Date(sub.nextRenewalAt), -state.reminderDays);
  // A reminder date already in the past would never fire — remind tomorrow instead.
  const reminderDate = daysUntil(remindAt.toISOString()) < 1 ? addDays(new Date(), 1) : remindAt;
  const reminderSet = Boolean(sub.reminderAt);

  const share = () =>
    Share.share({ message: t("detail.shareMessage", { name: sub.name, amount: formatMoney(sub.price), cycle: cycleLabel(sub.cycle).toLowerCase(), date: formatDay(sub.nextRenewalAt) }) }).catch(() => {});

  const toggleReminder = () => {
    haptic(reminderSet ? "selection" : "success");
    setReminder(sub.id, reminderSet ? undefined : reminderDate.toISOString());
  };

  const keep = () => {
    haptic("success");
    keepPlan(sub.id);
    back();
  };

  return (
    <View style={styles.screen}>
      <SkyBackground />
      <ScrollView contentContainerStyle={[styles.content, { paddingTop: insets.top + 12, paddingBottom: BOTTOM_BAR_SPACE + insets.bottom }]} showsVerticalScrollIndicator={false}>
        <ScreenHeader
          title={t("detail.title")}
          titleIcon="info"
          left={<IconButton icon="arrowLeft" label={t("common.back")} onPress={back} />}
          right={<IconButton icon="share" label={t("detail.share")} onPress={share} />}
        />

        <Card style={styles.summary}>
          <LetterTile {...tile} size={52} radius={16} fontSize={22} />
          <T size={18} weight="semibold" style={{ marginTop: 8 }} align="center">{sub.name}</T>
          <T size={13} color={colors.muted}>{`${sub.merchant} · ${cycleLabel(sub.cycle)}`}</T>
          <T size={18} weight="bold" style={{ marginTop: 6 }}>
            {formatMoney(sub.price)}{" "}
            <T size={12} color={colors.muted}>{sub.cycle === "YEARLY" ? t("cycle.perYear") : t("cycle.perMonth")}</T>
          </T>
          <View style={styles.summaryDivider} />
          <View style={styles.meta}>
            <View style={styles.metaItem}>
              <Icon name="calendar" size={15} color={colors.muted} />
              <T size={13} color={colors.muted}>{t("detail.renews", { date: formatDay(sub.nextRenewalAt) })}</T>
            </View>
            <View style={styles.metaItem}>
              <Icon name="wallet" size={15} color={colors.muted} />
              <T size={13} color={colors.muted}>{t("detail.perYear", { amount: formatMoney({ amount: yearly, currency: sub.price.currency }) })}</T>
            </View>
          </View>
          {sub.receiptText ? (
            <Tap
              onPress={() => {
                LayoutAnimation.configureNext(LayoutAnimation.Presets.easeInEaseOut);
                setShowReceipt((v) => !v);
              }}
              haptics="selection"
              style={styles.receiptLink}
              accessibilityRole="button"
              accessibilityState={{ expanded: showReceipt }}
            >
              <Icon name="file" size={15} color={colors.primary} />
              <T size={13} weight="medium" color={colors.primary}>{showReceipt ? t("detail.hideReceipt") : t("detail.viewReceipt")}</T>
            </Tap>
          ) : null}
          {showReceipt && sub.receiptText ? (
            <View style={styles.receipt}>
              <T size={13} lh={1.45} color={colors.ink2} selectable>{sub.receiptText}</T>
            </View>
          ) : null}
        </Card>

        <Card style={{ gap: 12 }}>
          <T size={16} weight="semibold">{t("detail.usage", { count: sub.usage?.windowDays ?? 30 })}</T>
          {sub.usage ? (
            <>
              <View accessible accessibilityRole="image" accessibilityLabel={t("detail.usageA11y", { count: days ?? 0, window: sub.usage.windowDays })}>
                <UsageBars minutes={sub.usage.dailyMinutes} />
              </View>
              <View style={styles.tags}>
                <Tag label={t("detail.activeDays", { count: days ?? 0 })} />
                <Tag label={coverageNote(sub)} />
                {sub.usage.untracked.length > 0 ? <Tag tone="primary" label={t("detail.partial")} /> : null}
              </View>
            </>
          ) : (
            <T size={14} lh={1.5} color={colors.ink3}>{t("detail.noUsage")}</T>
          )}
        </Card>

        <Card style={{ gap: 8 }}>
          <T size={16} weight="semibold">{t("detail.recommendation")}</T>
          <T size={14} lh={1.5} color={colors.ink3}>{recommendationText(sub)}</T>
        </Card>
      </ScrollView>
      <TopScrim />

      <BottomBar>
        {rec === "NEEDS_PLAN" ? (
          <PrimaryButton style={{ flex: 1 }} label={t("detail.choosePlan")} onPress={() => router.push(`/choose-plan/${sub.id}`)} />
        ) : (
          <>
            {sub.review === "REVIEW_SUGGESTED" ? <SecondaryButton style={{ flex: 1 }} label={t("detail.keepPlan")} onPress={keep} /> : null}
            <PrimaryButton
              style={{ flex: 1.5 }}
              icon={reminderSet ? "check" : undefined}
              haptics="none"
              label={reminderSet ? t("detail.reminderSet", { date: formatDay(sub.reminderAt!) }) : t("detail.remindMe", { date: formatDay(reminderDate) })}
              onPress={toggleReminder}
              accessibilityHint={reminderSet ? t("detail.reminderUndoHint") : undefined}
            />
          </>
        )}
      </BottomBar>
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.canvas },
  content: { paddingHorizontal: PAGE_X, gap: 14 },
  summary: { paddingTop: 18, paddingHorizontal: 16, paddingBottom: 14, alignItems: "center", gap: 4 },
  summaryDivider: { alignSelf: "stretch", height: 1, backgroundColor: colors.line, marginTop: 10, marginBottom: 6 },
  meta: { flexDirection: "row", flexWrap: "wrap", justifyContent: "center", gap: 16 },
  metaItem: { flexDirection: "row", alignItems: "center", gap: 5 },
  receiptLink: { flexDirection: "row", alignItems: "center", gap: 5, marginTop: 6, minHeight: 32 },
  receipt: { alignSelf: "stretch", marginTop: 6, padding: 12, borderRadius: 16, backgroundColor: colors.fieldBg, borderWidth: 1, borderColor: colors.border },
  bars: { height: 52, flexDirection: "row", alignItems: "flex-end", gap: 4 },
  bar: { flex: 1, borderRadius: 3 },
  tags: { flexDirection: "row", flexWrap: "wrap", gap: 6 },
});
