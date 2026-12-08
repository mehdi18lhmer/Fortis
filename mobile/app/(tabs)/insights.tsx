// Insights (design screen 9): where the money goes, what to review, how much each
// app is used, and the monthly trend.
import { LinearGradient } from "expo-linear-gradient";
import { useFocusEffect, useRouter } from "expo-router";
import { useCallback, useMemo } from "react";
import { LayoutAnimation, ScrollView, StyleSheet, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import Svg, { Circle } from "react-native-svg";
import { Icon, type IconName } from "../../src/components/Icon";
import { useTabBarSpace } from "../../src/components/TabBar";
import { Tap } from "../../src/components/Tap";
import { T } from "../../src/components/Text";
import { Card, EmptyState, IconButton, LetterTile, LinkButton, SkyBackground, SmallButton, TopScrim } from "../../src/components/ui";
import { useApiSession } from "../../src/api/session";
import { useRemote } from "../../src/api/useRemote";
import { ErrorBox, PendingReviewRow } from "../../src/features/account-subscriptions/AccountSection";
import { localToday } from "../../src/features/account-subscriptions/accountHome";
import { accountInsights } from "../../src/features/account-subscriptions/accountInsights";
import { fetchDiscoveries, fetchOverlaps, fetchRecommendations, fetchSubscriptions } from "../../src/features/account-subscriptions/api";
import { overlapRows } from "../../src/features/account-subscriptions/overlaps";
import { formatDecimal } from "../../src/features/account-subscriptions/labels";
import { coverageNote, tileFor } from "../../src/features/subscriptions/present";
import {
  activeDays,
  byNextRenewal,
  dayDiff,
  needsReview,
  spendSplit,
  topReview,
  totalMonthly,
  usageRatio,
  LOW_USAGE_RATIO,
} from "../../src/features/subscriptions/selectors";
import { useSubscriptions } from "../../src/features/subscriptions/store";
import { getLocale, t, useLanguage } from "../../src/i18n";
import { formatAmount, formatDay, formatMoney, formatMonth, formatMonthYear } from "../../src/lib/format";
import { colors, gradients, PAGE_X, radius, spendChartColors } from "../../src/theme";

const DONUT_COLORS = spendChartColors;
/** The Insights page is drawn 10% larger than the base design; every size on it goes through z(). */
const SCALE = 1.1;
const z = (n: number) => Math.round(n * SCALE * 10) / 10;

const DONUT = { size: z(190), r: z(80), stroke: z(19), gap: z(3) };
const BAR_MAX = z(66);

function Donut({ slices, total, unit = t("insights.perMo") }: { slices: { share: number; color: string }[]; total: string; unit?: string }) {
  const c = 2 * Math.PI * DONUT.r;
  // Each arc starts where the previous ones end.
  const arcs = slices.map((slice, i) => {
    const length = (slice.share / 100) * c;
    const start = slices.slice(0, i).reduce((sum, s) => sum + (s.share / 100) * c, 0);
    return { color: slice.color, start, dash: Math.max(0, length - (slices.length > 1 ? DONUT.gap : 0)) };
  });
  return (
    <View style={styles.donut}>
      <Svg width={DONUT.size} height={DONUT.size} style={{ transform: [{ rotate: "-90deg" }] }}>
        <Circle cx={DONUT.size / 2} cy={DONUT.size / 2} r={DONUT.r} fill="none" stroke={colors.track} strokeWidth={DONUT.stroke} />
        {arcs.map((arc, i) => (
          <Circle
            key={i}
            cx={DONUT.size / 2}
            cy={DONUT.size / 2}
            r={DONUT.r}
            fill="none"
            stroke={arc.color}
            strokeWidth={DONUT.stroke}
            strokeDasharray={`${arc.dash} ${c - arc.dash}`}
            strokeDashoffset={-arc.start}
          />
        ))}
      </Svg>
      <View style={[StyleSheet.absoluteFill, styles.donutCenter]}>
        {/* Fits inside the ring: "1,299.00" must not touch it. */}
        <T size={z(28)} weight="bold" tracking={-0.02} numberOfLines={1} adjustsFontSizeToFit minimumFontScale={0.6} style={{ maxWidth: (DONUT.r - DONUT.stroke / 2) * 2 - z(6), textAlign: "center", fontVariant: ["tabular-nums"] }}>{total}</T>
        <T size={z(12)} color={colors.muted}>{unit}</T>
      </View>
    </View>
  );
}

function Stat({ icon, value, label }: { icon: IconName; value: string; label: string }) {
  return (
    <View style={[styles.stat]} accessible accessibilityLabel={`${value} ${label}`}>
      <LinearGradient colors={gradients.primary} start={{ x: 0, y: 0 }} end={{ x: 1, y: 1 }} style={styles.statIcon}>
        <Icon name={icon} size={z(18)} color={colors.white} strokeWidth={2.1} />
      </LinearGradient>
      <View style={{ minWidth: 0, flexShrink: 1 }}>
        <T size={z(15)} weight="bold" numberOfLines={1} adjustsFontSizeToFit minimumFontScale={0.8}>{value}</T>
        <T size={z(10)} lh={1.25} color={colors.muted} numberOfLines={2}>{label}</T>
      </View>
    </View>
  );
}

/** Title row: "Insights", this month, alerts. */
function InsightsHeader({ now }: { now: Date }) {
  const router = useRouter();
  const { state } = useSubscriptions();
  return (
    <View style={styles.titleRow}>
      <T size={z(26)} weight="bold" tracking={-0.02} style={{ flex: 1 }} accessibilityRole="header">{t("insights.title")}</T>
      <View style={styles.monthChip}>
        <Icon name="calendar" size={z(15)} color={colors.ink} />
        <T size={z(13)} weight="semibold">{formatMonthYear(now)}</T>
      </View>
      <IconButton icon="bell" label={t("alerts.title")} badge={state.alerts.some((a) => !a.read) ? colors.primary : undefined} onPress={() => router.push("/alerts")} />
    </View>
  );
}

function NoInsights() {
  const router = useRouter();
  return (
    <Card>
      <EmptyState
        icon="bulb"
        title={t("insights.emptyTitle")}
        body={t("insights.emptyBody")}
        action={<LinkButton label={t("home.addReceipt")} onPress={() => router.push("/add-receipt")} />}
      />
    </Card>
  );
}

/**
 * Insights for the subscriptions in the user's Fortis ACCOUNT. Only what the backend knows is shown:
 * no usage (no device connected yet) and no monthly trend (no charge history yet), rather than
 * made-up numbers.
 */
function AccountInsights() {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const tabSpace = useTabBarSpace();
  const { session } = useApiSession();
  const now = useMemo(() => new Date(), []);
  const subs = useRemote((signal) => fetchSubscriptions(session, signal), [session], true);
  const pending = useRemote((signal) => fetchDiscoveries(session, signal), [session], true);
  const suggestions = useRemote((signal) => fetchRecommendations(session, signal), [session], true);
  const overlaps = useRemote((signal) => fetchOverlaps(session, signal), [session], true);
  const { reload: reloadSubs } = subs;
  const { reload: reloadPending } = pending;
  const { reload: reloadSuggestions } = suggestions;
  const { reload: reloadOverlaps } = overlaps;
  useFocusEffect(
    useCallback(() => {
      reloadSubs();
      reloadPending();
      reloadSuggestions();
      reloadOverlaps();
    }, [reloadSubs, reloadPending, reloadSuggestions, reloadOverlaps]),
  );

  const locale = getLocale();
  const data = subs.data ? accountInsights(subs.data, localToday(now)) : undefined;
  // Optional extra: if the overlaps call fails, the card is simply not shown (the rest of Insights still works).
  const sameJob = overlaps.data ? overlapRows(overlaps.data.overlaps, locale) : [];
  const pendingCount = pending.data?.length ?? 0;
  const money = (amount: string) => formatDecimal(amount, data?.monthly?.currency ?? "", locale).trim();
  const number = (amount: string) => formatDecimal(amount, "", locale).trim();
  const notes = [
    ...(data && data.otherCurrencyCount > 0 ? [t("home.otherCurrencies", { count: data.otherCurrencyCount })] : []),
    ...(data && data.notCountedCount > 0 ? [t("home.notCounted", { count: data.notCountedCount })] : []),
  ];

  return (
    <View style={styles.screen}>
      <SkyBackground />
      <ScrollView contentContainerStyle={[styles.content, { paddingTop: insets.top + 12, paddingBottom: tabSpace }]} showsVerticalScrollIndicator={false}>
        <InsightsHeader now={now} />
        <PendingReviewRow count={pendingCount} />

        {subs.data === undefined && subs.error ? <ErrorBox error={subs.error} onRetry={reloadSubs} /> : null}

        {data && data.activeCount === 0 ? <NoInsights /> : null}

        {data && data.activeCount > 0 ? (
          <>
            {data.monthly ? (
              <Card padding={z(14)} style={{ borderRadius: z(radius.xl), gap: z(10) }}>
                <View style={styles.cardHead}>
                  <T size={z(14)} weight="semibold">{t("insights.whereMoney")}</T>
                  <T size={z(11)} color={colors.muted}>{t("insights.perYear", { amount: money(data.yearly!) })}</T>
                </View>
                <View
                  style={styles.splitRow}
                  accessible
                  accessibilityRole="image"
                  accessibilityLabel={t("insights.splitA11y", { parts: data.slices.map((s) => `${s.label} ${s.share}%`).join(", ") })}
                >
                  <Donut
                    total={number(data.monthly.amount)}
                    unit={t("insights.perMoCurrency", { currency: data.monthly.currency })}
                    slices={data.slices.map((s, i) => ({ share: s.share, color: DONUT_COLORS[i % DONUT_COLORS.length]! }))}
                  />
                  <View style={styles.legend}>
                    {data.slices.map((s, i) => (
                      <Tap key={s.id} onPress={() => router.push(`/account-subscription/${s.id}`)} haptics="selection" style={styles.legendRow} accessibilityRole="link">
                        <View style={[styles.legendDot, { backgroundColor: DONUT_COLORS[i % DONUT_COLORS.length] }]} />
                        <T size={z(14)} color={colors.ink2} style={{ flex: 1 }} numberOfLines={1}>{s.label}</T>
                        <T size={z(14)} weight="semibold" style={styles.legendAmount}>{number(s.amount)}</T>
                        <T size={z(12)} color={colors.muted} style={styles.legendShare}>{s.share}%</T>
                      </Tap>
                    ))}
                  </View>
                </View>
                {notes.map((note) => (
                  <T key={note} size={z(11)} color={colors.muted}>{note}</T>
                ))}
              </Card>
            ) : null}

            <View style={styles.stats}>
              <Stat icon="search" value={String(pendingCount)} label={t("insights.statReview")} />
              <Stat
                icon="calendar"
                value={data.nextRenewalDays === null ? "—" : data.nextRenewalDays === 0 ? t("time.todayCap") : t("insights.days", { count: data.nextRenewalDays })}
                label={t("insights.statNext")}
              />
              <Stat icon="subs" value={String(data.activeCount)} label={t("insights.statActive")} />
            </View>

            {suggestions.data && suggestions.data.length > 0 ? (
              <Card padding={0} style={styles.usageCard}>
                <View style={[styles.cardHead, { paddingBottom: z(2) }]}>
                  <T size={z(14)} weight="semibold">{t("insights.suggestions")}</T>
                </View>
                {suggestions.data.map((rec, i) => (
                  <Tap
                    key={rec.id}
                    onPress={() => router.push(`/account-subscription/${rec.subscriptionId}`)}
                    pressScale={0.98}
                    haptics="selection"
                    style={[styles.usageRow, i < suggestions.data!.length - 1 && styles.usageDivider]}
                    accessibilityRole="link"
                  >
                    <LetterTile {...tileFor({ merchant: rec.merchant })} size={z(38)} radius={z(12)} fontSize={z(15)} style={styles.appTile} />
                    <View style={{ flex: 1, minWidth: 0, gap: z(3) }}>
                      <View style={styles.usageHead}>
                        <T size={z(13)} weight="semibold" numberOfLines={1} style={{ flexShrink: 1 }}>{rec.merchant}</T>
                        <T size={z(11)} weight="semibold" color={colors.primary}>{t(`insights.action.${rec.action}`)}</T>
                      </View>
                      <T size={z(11)} lh={1.4} color={colors.ink3}>{rec.explanation}</T>
                    </View>
                  </Tap>
                ))}
              </Card>
            ) : null}

            {sameJob.length > 0 ? (
              <Card padding={0} style={styles.usageCard}>
                <View style={[styles.cardHead, { paddingBottom: z(2) }]}>
                  <T size={z(14)} weight="semibold" accessibilityRole="header">{t("insights.overlapTitle")}</T>
                </View>
                {sameJob.map((row, i) => (
                  <Tap
                    key={row.key}
                    onPress={() => router.push(`/account-subscription/${row.subscriptionId}`)}
                    pressScale={0.98}
                    haptics="selection"
                    style={[styles.usageRow, i < sameJob.length - 1 && styles.usageDivider]}
                    accessibilityRole="link"
                  >
                    <View style={styles.overlapTiles}>
                      {row.names.slice(0, 3).map((name, n) => (
                        <LetterTile key={name} {...tileFor({ merchant: name })} size={z(30)} radius={z(10)} fontSize={z(12)}
                          style={[styles.overlapTile, n > 0 && { marginStart: -z(10) }]} />
                      ))}
                    </View>
                    <View style={{ flex: 1, minWidth: 0, gap: z(3) }}>
                      <View style={styles.usageHead}>
                        <T size={z(13)} weight="semibold" numberOfLines={1} style={{ flexShrink: 1 }}>{t(row.heading.key, row.heading.params)}</T>
                      </View>
                      <T size={z(12)} color={colors.ink2} numberOfLines={2}>{row.names.join(" · ")}</T>
                      {row.together ? <T size={z(11)} weight="semibold" color={colors.primary}>{t(row.together.key, row.together.params)}</T> : null}
                    </View>
                  </Tap>
                ))}
                <T size={z(11)} lh={1.4} color={colors.muted} style={styles.overlapNote}>{t("insights.overlapNote")}</T>
              </Card>
            ) : null}

            <Card padding={z(14)} style={[styles.noteCard, { borderRadius: z(radius.xl) }]}>
              <Icon name="info" size={z(16)} color={colors.muted} />
              <T size={z(12)} lh={1.4} color={colors.ink3} style={{ flex: 1 }}>{t("insights.usageNotMeasured")}</T>
            </Card>
          </>
        ) : null}
      </ScrollView>
      <TopScrim />
    </View>
  );
}

export default function Insights() {
  useLanguage();
  const { status } = useApiSession();
  if (status === "loading") return <View style={styles.screen}><SkyBackground /></View>;
  return status === "signedIn" ? <AccountInsights /> : <PhoneInsights />;
}

/** Insights without an account: the phone-only list (features/subscriptions/store). */
function PhoneInsights() {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const tabSpace = useTabBarSpace();
  const { state, dismissInsight } = useSubscriptions();
  const { subscriptions, spendHistory, dismissedInsights } = state;
  const now = useMemo(() => new Date(), []);

  const monthly = totalMonthly(subscriptions);
  const split = spendSplit(subscriptions);
  const next = byNextRenewal(subscriptions).find((s) => dayDiff(s.nextRenewalAt, now) >= 0);
  const nextDays = next ? dayDiff(next.nextRenewalAt, now) : null;
  const insight = topReview(subscriptions.filter((s) => !dismissedInsights.includes(s.id)));
  const planQuestion = subscriptions.find((s) => s.review === "CONFIRM_PLAN");
  const byUsage = [...subscriptions].sort((a, b) => (usageRatio(b) ?? -1) - (usageRatio(a) ?? -1));

  // Spend trend: the months before this one, then this month (live total).
  const months = [...spendHistory, monthly].map((amount, i, all) => ({
    amount,
    label: formatMonth(new Date(now.getFullYear(), now.getMonth() - (all.length - 1 - i), 1)),
    current: i === all.length - 1,
  }));
  const peak = Math.max(1, ...months.map((m) => m.amount));
  const first = months[0];
  const change = first && months.length > 1 ? monthly - first.amount : 0;

  const hasData = subscriptions.length > 0;

  return (
    <View style={styles.screen}>
      <SkyBackground />
      <ScrollView contentContainerStyle={[styles.content, { paddingTop: insets.top + 12, paddingBottom: tabSpace }]} showsVerticalScrollIndicator={false}>
        <InsightsHeader now={now} />

        {!hasData ? (
          <NoInsights />
        ) : (
          <>
            <Card padding={z(14)} style={{ borderRadius: z(radius.xl), gap: z(10) }}>
              <View style={styles.cardHead}>
                <T size={z(14)} weight="semibold">{t("insights.whereMoney")}</T>
                <T size={z(11)} color={colors.muted}>{t("insights.perYear", { amount: formatMoney({ amount: monthly * 12, currency: "MAD" }) })}</T>
              </View>
              <View
                style={styles.splitRow}
                accessible
                accessibilityRole="image"
                accessibilityLabel={t("insights.splitA11y", { parts: split.map((s) => `${s.label} ${s.share}%`).join(", ") })}
              >
                <Donut total={formatAmount(monthly)} slices={split.map((s, i) => ({ share: s.share, color: DONUT_COLORS[i % DONUT_COLORS.length]! }))} />
                <View style={styles.legend}>
                  {split.map((s, i) => (
                    <View key={s.id} style={styles.legendRow}>
                      <View style={[styles.legendDot, { backgroundColor: DONUT_COLORS[i % DONUT_COLORS.length] }]} />
                      <T size={z(14)} color={colors.ink2} style={{ flex: 1 }} numberOfLines={1}>{s.label}</T>
                      <T size={z(14)} weight="semibold" style={styles.legendAmount}>{formatAmount(s.amount)}</T>
                      <T size={z(12)} color={colors.muted} style={styles.legendShare}>{s.share}%</T>
                    </View>
                  ))}
                </View>
              </View>
            </Card>

            <View style={styles.stats}>
              <Stat icon="search" value={String(subscriptions.filter(needsReview).length)} label={t("insights.statReview")} />
              <Stat icon="calendar" value={nextDays === null ? "—" : nextDays === 0 ? t("time.todayCap") : t("insights.days", { count: nextDays })} label={t("insights.statNext")} />
              <Stat icon="subs" value={String(subscriptions.length)} label={t("insights.statActive")} />
            </View>

            {insight ? (
              <View style={styles.aiStack}>
                <View style={[styles.aiLayer, { top: z(0), left: z(32), right: z(32), backgroundColor: "#C7DCFF", borderRadius: z(18) }]} />
                <View style={[styles.aiLayer, { top: z(6), left: z(16), right: z(16), backgroundColor: "#8DB8FF", borderRadius: z(20) }]} />
                <LinearGradient colors={gradients.ai} start={{ x: 0, y: 0 }} end={{ x: 1, y: 1 }} style={styles.aiCard}>
                  <View style={styles.aiBadge}>
                    <Icon name="sparkle" size={z(12)} color={colors.white} />
                    <T size={z(11)} weight="semibold" color={colors.white}>{t("insights.ai")}</T>
                  </View>
                  <T size={z(15)} weight="semibold" lh={1.3} color={colors.white}>
                    {t("insights.aiTitle", { name: insight.name, amount: formatMoney(insight.price) })}
                  </T>
                  <T size={z(12)} lh={1.45} color="#E3EDFF">
                    {t("insights.aiBody", { count: activeDays(insight) ?? 0, window: insight.usage?.windowDays ?? 30, date: formatDay(insight.nextRenewalAt) })}
                  </T>
                  <View style={styles.aiActions}>
                    <Tap onPress={() => router.push(`/subscription/${insight.id}`)} style={styles.aiReview} accessibilityLabel={t("common.review")}>
                      <T size={z(13)} weight="semibold">{t("common.review")}</T>
                      <Icon name="arrowUpRight" size={z(14)} color={colors.ink} />
                    </Tap>
                    <Tap
                      onPress={() => {
                        LayoutAnimation.configureNext(LayoutAnimation.Presets.easeInEaseOut);
                        dismissInsight(insight.id);
                      }}
                      haptics="selection"
                      style={styles.aiLater}
                      accessibilityLabel={t("common.notNow")}
                    >
                      <T size={z(13)} weight="semibold" color={colors.white}>{t("common.notNow")}</T>
                    </Tap>
                  </View>
                </LinearGradient>
              </View>
            ) : null}

            <Card padding={0} style={styles.usageCard}>
              <View style={[styles.cardHead, { paddingBottom: z(2) }]}>
                <T size={z(14)} weight="semibold">{t("insights.usageTitle")}</T>
                <T size={z(11)} color={colors.muted}>{t("insights.last30")}</T>
              </View>
              {byUsage.map((sub, i) => {
                const tile = tileFor(sub);
                const ratio = usageRatio(sub);
                const days = activeDays(sub);
                return (
                  <Tap
                    key={sub.id}
                    onPress={() => router.push(`/subscription/${sub.id}`)}
                    pressScale={0.98}
                    haptics="selection"
                    style={[styles.usageRow, i < byUsage.length - 1 && styles.usageDivider]}
                    accessibilityRole="link"
                  >
                    <LetterTile {...tile} size={z(38)} radius={z(12)} fontSize={z(15)} style={styles.appTile} />
                    <View style={{ flex: 1, minWidth: 0, gap: z(5) }}>
                      <View style={styles.usageHead}>
                        <T size={z(13)} weight="semibold" numberOfLines={1} style={{ flexShrink: 1 }}>{sub.name}</T>
                        <T size={z(12)} weight="semibold" color={days === null ? colors.muted : colors.ink}>
                          {days === null ? t("insights.noData") : `${days} / ${sub.usage?.windowDays ?? 30}`}
                        </T>
                      </View>
                      <View style={styles.track}>
                        <View
                          style={[
                            styles.fill,
                            { width: `${Math.round((ratio ?? 0) * 100)}%`, backgroundColor: (ratio ?? 0) >= LOW_USAGE_RATIO ? colors.primary : colors.warning },
                          ]}
                        />
                      </View>
                      <T size={z(10)} color={colors.muted}>{coverageNote(sub)}</T>
                    </View>
                  </Tap>
                );
              })}
            </Card>

            <Card padding={0} style={styles.trendCard}>
              <View style={styles.cardHead}>
                <T size={z(14)} weight="semibold">{t("insights.monthlySpend")}</T>
                {change !== 0 && first ? (
                  <View style={styles.changeBadge}>
                    <T size={z(11)} weight="semibold" color={colors.primaryPressed}>
                      {t(change > 0 ? "insights.changeUp" : "insights.changeDown", {
                        amount: formatMoney({ amount: Math.abs(change), currency: "MAD" }),
                        month: first.label,
                      })}
                    </T>
                  </View>
                ) : null}
              </View>
              <View
                style={styles.bars}
                accessible
                accessibilityRole="image"
                accessibilityLabel={t("insights.trendA11y", { values: months.map((m) => `${m.label} ${formatAmount(m.amount)}`).join(", ") })}
              >
                {months.map((m) => (
                  <View key={m.label} style={styles.barCol}>
                    <T size={z(10)} weight="semibold" color={m.current ? colors.primary : colors.muted}>{formatAmount(m.amount)}</T>
                    {m.current ? (
                      <LinearGradient colors={gradients.ai} style={[styles.bar, { height: Math.max(z(4), (m.amount / peak) * BAR_MAX) }]} />
                    ) : (
                      <View style={[styles.bar, { height: Math.max(z(4), (m.amount / peak) * BAR_MAX), backgroundColor: colors.primaryFill }]} />
                    )}
                    <T size={z(10)} weight={m.current ? "semibold" : "regular"} color={m.current ? colors.ink : colors.muted}>{m.label}</T>
                  </View>
                ))}
              </View>
            </Card>

            {planQuestion ? (
              <Card padding={0} style={styles.planCard}>
                <LetterTile {...tileFor(planQuestion)} size={z(42)} radius={z(13)} fontSize={z(16)} style={styles.appTile} />
                <View style={{ flex: 1, gap: z(1) }}>
                  <T size={z(13)} weight="semibold">{t("insights.planQuestion", { name: planQuestion.merchant })}</T>
                  <T size={z(11)} color={colors.muted}>{t("insights.planNeeded")}</T>
                </View>
                <SmallButton compact label={t("common.choose")} onPress={() => router.push(`/choose-plan/${planQuestion.id}`)} />
              </Card>
            ) : null}
          </>
        )}
      </ScrollView>
      <TopScrim />
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.canvas },
  content: { paddingHorizontal: PAGE_X, gap: z(12) },
  titleRow: { flexDirection: "row", alignItems: "center", gap: z(10) },
  monthChip: { flexDirection: "row", alignItems: "center", gap: z(4), height: z(40), paddingHorizontal: z(12), borderRadius: z(20), backgroundColor: colors.white, boxShadow: "0px 2px 10px rgba(17, 24, 39, 0.08)" },
  cardHead: { flexDirection: "row", flexWrap: "wrap", gap: z(4), alignItems: "baseline", justifyContent: "space-between" },
  splitRow: { alignItems: "center", gap: z(14), paddingVertical: z(6) },
  donut: { width: DONUT.size, height: DONUT.size },
  donutCenter: { alignItems: "center", justifyContent: "center" },
  legend: { alignSelf: "stretch", gap: z(2) },
  legendRow: { flexDirection: "row", alignItems: "center", gap: z(10), minHeight: z(36) },
  legendDot: { width: z(12), height: z(12), borderRadius: z(4) },
  legendAmount: { fontVariant: ["tabular-nums"] },
  legendShare: { width: z(34), textAlign: "right", fontVariant: ["tabular-nums"] },
  stats: { flexDirection: "row", gap: z(8) },
  stat: {
    flex: 1,
    minWidth: 0,
    flexDirection: "row",
    alignItems: "center",
    gap: z(6),
    paddingVertical: z(10),
    paddingHorizontal: z(8),
    borderRadius: z(18),
    backgroundColor: colors.white,
    borderWidth: 1,
    borderColor: colors.line,
    boxShadow: "0px 2px 8px rgba(17, 24, 39, 0.03)",
  },
  statIcon: { width: z(34), height: z(34), borderRadius: z(11), alignItems: "center", justifyContent: "center", boxShadow: "0px 4px 10px rgba(31, 111, 235, 0.28)" },
  appTile: { boxShadow: "0px 3px 8px rgba(17, 24, 39, 0.14)" },
  aiStack: { paddingTop: z(12) },
  aiLayer: { position: "absolute", height: z(36) },
  aiCard: { padding: z(14), borderRadius: z(22), gap: z(8) },
  aiBadge: {
    flexDirection: "row",
    alignSelf: "flex-start",
    alignItems: "center",
    gap: z(5),
    height: z(24),
    paddingHorizontal: z(9),
    borderRadius: z(8),
    backgroundColor: "rgba(255,255,255,0.18)",
    borderWidth: 1,
    borderColor: "rgba(255,255,255,0.4)",
  },
  aiActions: { flexDirection: "row", gap: z(8), marginTop: z(2) },
  aiReview: { flexDirection: "row", alignItems: "center", gap: z(5), height: z(36), paddingHorizontal: z(14), borderRadius: z(18), backgroundColor: colors.white },
  aiLater: { height: z(36), paddingHorizontal: z(14), borderRadius: z(18), borderWidth: 1, borderColor: "rgba(255,255,255,0.5)", justifyContent: "center" },
  usageCard: { borderRadius: z(radius.xl), paddingTop: z(12), paddingHorizontal: z(14), paddingBottom: z(4) },
  usageRow: { flexDirection: "row", alignItems: "center", gap: z(10), paddingVertical: z(9) },
  usageDivider: { borderBottomWidth: 1, borderBottomColor: colors.line },
  overlapTiles: { flexDirection: "row", alignItems: "center", minWidth: z(46) },
  overlapTile: { borderWidth: 2, borderColor: colors.white },
  overlapNote: { paddingTop: z(4), paddingBottom: z(10) },
  usageHead: { flexDirection: "row", justifyContent: "space-between", gap: z(8) },
  track: { height: z(6), borderRadius: z(3), backgroundColor: colors.track, overflow: "hidden" },
  fill: { height: z(6), borderRadius: z(3) },
  trendCard: { borderRadius: z(radius.xl), paddingVertical: z(12), paddingHorizontal: z(14), gap: z(10) },
  changeBadge: { backgroundColor: colors.primarySoft, paddingHorizontal: z(7), paddingVertical: z(3), borderRadius: z(7) },
  bars: { flexDirection: "row", alignItems: "flex-end", gap: z(8), height: z(100) },
  barCol: { flex: 1, alignItems: "center", gap: z(4) },
  bar: { width: "100%", maxWidth: z(22), borderRadius: z(6) },
  noteCard: { flexDirection: "row", alignItems: "center", gap: z(10) },
  planCard: { borderRadius: z(radius.xl), paddingVertical: z(12), paddingHorizontal: z(14), flexDirection: "row", alignItems: "center", gap: z(10) },
});
