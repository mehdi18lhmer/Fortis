// Home (design screen 5): deep sky with drifting clouds, monthly spend, the
// subscription worth reviewing, and the next renewals.
import * as Clipboard from "expo-clipboard";
import { Image } from "expo-image";
import { LinearGradient } from "expo-linear-gradient";
import { useFocusEffect, useRouter, type Href } from "expo-router";
import { setStatusBarStyle } from "expo-status-bar";
import { useCallback, useEffect, useRef, useState, type ReactNode } from "react";
import { ActivityIndicator, Alert, Animated, Easing, ScrollView, StyleSheet, View, type ImageSourcePropType } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { useApiSession } from "../../src/api/session";
import { useRemote } from "../../src/api/useRemote";
import { Fori } from "../../src/components/fori/Fori";
import { GmailLogo } from "../../src/components/GmailLogo";
import { Icon, type IconName } from "../../src/components/Icon";
import { useReducedMotion } from "../../src/components/Motion";
import { useTabBarSpace } from "../../src/components/TabBar";
import { haptic, Tap } from "../../src/components/Tap";
import { T } from "../../src/components/Text";
import { Card, Divider, EmptyState, IconButton, LetterTile, PrimaryButton, SecondaryButton, SectionHeader, SkyBackground, SmallButton, TopScrim } from "../../src/components/ui";
import { useDisplayUser } from "../../src/features/account/store";
import { ErrorBox, PendingReviewRow } from "../../src/features/account-subscriptions/AccountSection";
import { accountHomeSummary, daysFrom, localToday, minorToDecimal } from "../../src/features/account-subscriptions/accountHome";
import { formatDecimal, toLocalDate } from "../../src/features/account-subscriptions/labels";
import { fetchDiscoveries, fetchSubscriptions } from "../../src/features/account-subscriptions/api";
import { firstName } from "../../src/features/account/validate";
import { renewalDateLabel, renewsPhrase, tileFor } from "../../src/features/subscriptions/present";
import { activeDays, byNextRenewal, HOME_CURRENCY, otherCurrencyCount, topReview, totalMonthly } from "../../src/features/subscriptions/selectors";
import { useSubscriptions } from "../../src/features/subscriptions/store";
import { getLocale, t } from "../../src/i18n";
import { formatDay, formatMoney, formatWhen, splitAmount } from "../../src/lib/format";
import { colors, gradients, PAGE_X, shadow } from "../../src/theme";

const SKY_H = 430;
const CLOUD_W = 780;

/** One horizontally tiling cloud layer that drifts left forever. */
function CloudLayer({ source, seconds }: { source: ImageSourcePropType; seconds: number }) {
  const reduced = useReducedMotion();
  const x = useState(() => new Animated.Value(0))[0];
  useEffect(() => {
    if (reduced) return;
    const loop = Animated.loop(Animated.timing(x, { toValue: -CLOUD_W, duration: seconds * 1000, easing: Easing.linear, useNativeDriver: true }));
    loop.start();
    return () => loop.stop();
  }, [reduced, seconds, x]);
  return (
    <Animated.View style={[styles.cloud, { transform: [{ translateX: x }] }]} pointerEvents="none">
      <Image source={source} style={styles.cloudTile} contentFit="fill" />
      <Image source={source} style={styles.cloudTile} contentFit="fill" />
    </Animated.View>
  );
}

function ActionPill({ icon, label, onPress, round }: { icon: IconName; label: string; onPress: () => void; round?: boolean }) {
  return (
    <Tap onPress={onPress} style={[styles.action, round ? styles.actionRound : { flex: 1 }]} accessibilityLabel={label}>
      <Icon name={icon} size={round ? 20 : 18} color={colors.white} strokeWidth={icon === "arrowUpRight" ? 2 : 2.4} />
      {round ? null : <T size={15} weight="semibold" color={colors.white}>{label}</T>}
    </Tap>
  );
}

/** A small white tile with a blue icon, floating on the empty-state illustration. */
function FloatTile({ icon, size, style }: { icon: IconName; size: number; style: object }) {
  return (
    <View style={[styles.floatTile, { width: size, height: size, borderRadius: Math.round(size * 0.29) }, style]}>
      <Icon name={icon} size={Math.round(size * 0.4)} color={colors.primary} />
    </View>
  );
}

/** Home for a new account with no subscriptions yet (design screen 16). */
/** @param top shown above the first-receipt art, e.g. "1 to review" while the first receipt waits */
function EmptyHome({ top }: { top?: ReactNode }) {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const tabSpace = useTabBarSpace();
  const { state, setSource } = useSubscriptions();
  const user = useDisplayUser();
  const [copied, setCopied] = useState(false);
  const copyTimer = useRef<ReturnType<typeof setTimeout>>(undefined);
  useEffect(() => () => clearTimeout(copyTimer.current), []);
  const unread = state.alerts.some((a) => !a.read);

  const copy = async () => {
    if (!user.forwardingAddress) {
      Alert.alert(t("common.unavailableTitle"), t("receipt.forwardUnavailable"));
      return;
    }
    try {
      await Clipboard.setStringAsync(user.forwardingAddress);
    } catch {
      // Clipboard unavailable — the address is also in Connect sources.
    }
    haptic("success");
    setSource("forwarding", true);
    setCopied(true);
    clearTimeout(copyTimer.current);
    copyTimer.current = setTimeout(() => setCopied(false), 2000);
  };

  return (
    <View style={styles.screen}>
      <SkyBackground />
      <ScrollView contentContainerStyle={[styles.emptyContent, { paddingTop: insets.top + 12, paddingBottom: tabSpace }]} showsVerticalScrollIndicator={false}>
        <View style={styles.emptyHeader}>
          <Tap onPress={() => router.navigate("/(tabs)/profile")} pressScale={0.92} accessibilityLabel={t("tabs.profile")}>
            <LinearGradient colors={gradients.avatar} style={styles.avatar}>
              <Icon name="user" size={20} color={colors.white} />
            </LinearGradient>
          </Tap>
          <T size={18} weight="semibold" style={{ flex: 1 }} numberOfLines={1} accessibilityRole="header">
            {t("home.hi", { name: firstName(user.name) })}
          </T>
          <IconButton icon="chat" label={t("tabs.chat")} onPress={() => router.push("/chat")} />
          <IconButton icon="bell" label={t("alerts.title")} badge={unread ? colors.primary : undefined} onPress={() => router.push("/alerts")} />
        </View>

        {top}

        <View style={styles.art} accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
          <View style={styles.artFrame} />
          <FloatTile icon="file" size={55} style={{ left: 20, top: 0 }} />
          <Fori pose="wait" size={84} accessibilityLabel={t("home.foriA11y")} style={styles.artFori} />
          <FloatTile icon="calendar" size={51} style={{ left: 177, top: 95 }} />
        </View>

        <T size={26} weight="bold" tracking={-0.02} align="center" style={{ marginTop: 40 }}>{t("home.newTitle")}</T>
        <T size={14} lh={1.5} color={colors.ink3} align="center" style={styles.emptyBody}>{t("home.newBody")}</T>

        <View style={styles.emptyActions}>
          <PrimaryButton label={t("home.firstReceipt")} onPress={() => router.push("/add-receipt")} />
          <SecondaryButton label={t("home.connectGmail")} logo={<GmailLogo size={20} />} onPress={() => router.push("/connect-gmail")} />
        </View>

        <View style={styles.tip}>
          <View style={styles.tipIcon}>
            <Icon name="arrowRight" size={16} color={colors.primary} />
          </View>
          <T size={13} lh={1.4} color={colors.ink3} style={{ flex: 1 }}>{t("home.tip")}</T>
          <SmallButton compact label={copied ? t("common.copied") : t("common.copy")} icon={copied ? "check" : "copy"} onPress={copy} />
        </View>
      </ScrollView>
      <TopScrim />
    </View>
  );
}

/** One row of "Upcoming renewals". */
interface HomeRow {
  id: string;
  name: string;
  tile: ReturnType<typeof tileFor>;
  date: string;
  amount: string;
  href: Href;
}

/** What the sky Home shows, whichever list it comes from: the Fortis account, or the phone-only list. */
interface HomeModel {
  /** Monthly total: whole part and cents for the big number, `label` for screen readers. Null: nothing countable. */
  total: { whole: string; cents: string; currency: string; label: string } | null;
  /** Small honest notes under the total ("+ 1 subscription in another currency, not added"…). */
  notes: string[];
  next: { phrase: string; href: Href } | null;
  paused: boolean;
  /** Optional card under the actions (the phone list's "Review …" or "Everything looks good"). */
  card: ReactNode;
  rows: HomeRow[];
  /** Loading or error box, shown above the rows (account only). */
  status?: ReactNode;
}

/** The designed Home (design screen 5): deep sky with drifting clouds, the monthly total, the next renewals. */
function SkyHome({ model }: { model: HomeModel }) {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const tabSpace = useTabBarSpace();
  const { state, toggleHideAmounts } = useSubscriptions();
  const { alerts, hideAmounts } = state;
  const unread = alerts.some((a) => !a.read);
  const hidden = "••••";
  // Light status bar on the deep sky.
  useFocusEffect(
    useCallback(() => {
      setStatusBarStyle("light");
      return () => setStatusBarStyle("dark");
    }, []),
  );

  const openMore = () =>
    Alert.alert(t("home.more"), undefined, [
      { text: t("home.manageSources"), onPress: () => router.push("/connect?from=profile") },
      { text: t("alerts.title"), onPress: () => router.push("/alerts") },
      { text: t("common.cancel"), style: "cancel" },
    ]);
  const { total } = model;

  return (
    <View style={styles.screen}>
      <ScrollView contentContainerStyle={{ paddingBottom: tabSpace }} showsVerticalScrollIndicator={false}>
        {/* Sky — scrolls with the page; the extra block covers iOS overscroll. */}
        <View style={styles.sky} pointerEvents="none">
          <View style={styles.overscroll} />
          <LinearGradient colors={gradients.homeSky.colors} locations={gradients.homeSky.locations} style={StyleSheet.absoluteFill} />
          <CloudLayer source={require("../../assets/images/sky-far.png")} seconds={180} />
          <CloudLayer source={require("../../assets/images/sky-near.png")} seconds={90} />
          <CloudLayer source={require("../../assets/images/sky-bank.png")} seconds={120} />
          <LinearGradient colors={["rgba(245,247,251,0)", colors.canvas]} style={styles.skyFade} />
        </View>

        <View style={[styles.content, { paddingTop: insets.top + 12 }]}>
          <View style={styles.topRow}>
            <IconButton variant="glass" icon="chat" label={t("tabs.chat")} onPress={() => router.push("/chat")} />
            <IconButton
              variant="glass"
              icon="bell"
              label={unread ? t("home.alertsUnread", { count: alerts.filter((a) => !a.read).length }) : t("alerts.title")}
              badge={unread ? colors.notify : undefined}
              onPress={() => router.push("/alerts")}
            />
          </View>

          <View style={styles.spend}>
            <Tap onPress={toggleHideAmounts} haptics="selection" style={styles.spendLabel} accessibilityLabel={hideAmounts ? t("home.showAmounts") : t("home.hideAmounts")}>
              <T size={14} weight="medium" color={colors.white} style={textShadow}>{t("home.monthlySpend")}</T>
              <Icon name={hideAmounts ? "eyeOff" : "eye"} size={18} color={colors.white} />
            </Tap>
            <View style={styles.amountRow}>
              <T size={48} weight="bold" tracking={-0.02} color={colors.white} style={[styles.onSky, { lineHeight: 56 }]} accessibilityLabel={hideAmounts ? t("home.hidden") : `${t("home.monthlySpend")}: ${total ? total.label : "—"}`}>
                {hideAmounts ? hidden : total ? total.whole : "—"}
                {hideAmounts || !total ? null : <T size={48} weight="bold" color="rgba(255,255,255,0.6)">{total.cents}</T>}
              </T>
              {total ? (
                <View style={styles.currency}>
                  <T size={14} weight="semibold" color={colors.white}>{total.currency}</T>
                </View>
              ) : null}
            </View>
            {model.notes.map((note) => (
              <T key={note} size={12} weight="medium" color={colors.white} style={textShadow}>{note}</T>
            ))}
            {model.paused ? (
              <View style={styles.nextPill}>
                <Icon name="pause" size={14} color={colors.primaryPressed} />
                <T size={13} weight="semibold" color={colors.primaryPressed}>{t("home.paused")}</T>
              </View>
            ) : model.next ? (
              <Tap onPress={() => router.push(model.next!.href)} style={styles.nextPill} accessibilityRole="link">
                <Icon name="calendar" size={14} color={colors.primaryPressed} />
                <T size={13} weight="semibold" color={colors.primaryPressed}>{model.next.phrase}</T>
              </Tap>
            ) : null}
          </View>

          <View style={styles.actions}>
            <ActionPill icon="plus" label={t("home.addReceipt")} onPress={() => router.push("/add-receipt")} />
            <ActionPill icon="arrowUpRight" label={t("tabs.insights")} onPress={() => router.navigate("/(tabs)/insights")} />
            <ActionPill icon="dots" round label={t("home.more")} onPress={openMore} />
          </View>

          {model.card}

          <SectionHeader
            title={t("home.upcoming")}
            action={
              <Tap onPress={() => router.navigate("/(tabs)/subscriptions")} haptics="selection" style={styles.seeAll} accessibilityRole="link">
                <T size={14} weight="medium" color={colors.primary}>{t("common.seeAll")}</T>
                <Icon name="chevronRight" size={16} color={colors.primary} />
              </Tap>
            }
          />

          {model.status}

          <Card padding={0} style={{ paddingHorizontal: 16, paddingVertical: 4 }}>
            {model.rows.length === 0 && !model.status ? (
              <EmptyState icon="calendar" title={t("home.noUpcoming")} />
            ) : (
              model.rows.map((row, i) => (
                <View key={row.id}>
                  {i > 0 ? <Divider /> : null}
                  <Tap onPress={() => router.push(row.href)} pressScale={0.98} haptics="selection" style={styles.listRow} accessibilityRole="link">
                    <LetterTile {...row.tile} size={42} fontSize={16} />
                    <View style={{ flex: 1, gap: 2 }}>
                      <T size={15} weight="semibold" numberOfLines={1}>{row.name}</T>
                      <T size={12} color={colors.muted}>{row.date}</T>
                    </View>
                    <T size={15} weight="bold">{hideAmounts ? hidden : row.amount}</T>
                  </Tap>
                </View>
              ))
            )}
          </Card>
        </View>
      </ScrollView>
      <TopScrim rgb="24,84,168" />
    </View>
  );
}

/**
 * Home when signed in to a Fortis account: the subscriptions the BACKEND holds for the user (the same
 * list as the Subscriptions tab's "From your Fortis account"), in the sky design. Totals follow
 * features/account-subscriptions/accountHome.ts: exact, one currency, honest counts.
 */
function AccountHome() {
  const { session } = useApiSession();
  const remote = useRemote((signal) => fetchSubscriptions(session, signal), [session], true);
  // Receipts Fortis read that wait for the user's "Is this right?": the user must see them on Home.
  const pending = useRemote((signal) => fetchDiscoveries(session, signal), [session], true);
  const reload = remote.reload;
  const reloadPending = pending.reload;
  // Home stays mounted under the tab bar: refresh when the user comes back (e.g. after a new receipt).
  useFocusEffect(
    useCallback(() => {
      reload();
      reloadPending();
    }, [reload, reloadPending]),
  );

  const { data, error, loading } = remote;
  const pendingRow = <PendingReviewRow count={pending.data?.length ?? 0} />;
  if (data && data.length === 0) return <EmptyHome top={pendingRow} />;

  const locale = getLocale();
  const today = localToday();
  const summary = data ? accountHomeSummary(data, today) : undefined;
  const whenText = (date: string) => formatWhen(daysFrom(today, date));
  const total = summary?.total;
  const first = summary?.upcoming[0];

  const model: HomeModel = {
    total: total
      ? {
          ...splitAmount(total.minor),
          currency: total.currency,
          label: formatDecimal(minorToDecimal(total.minor), total.currency, locale),
        }
      : null,
    notes: [
      ...(summary && summary.otherCurrencyCount > 0 ? [t("home.otherCurrencies", { count: summary.otherCurrencyCount })] : []),
      ...(summary && summary.notCountedCount > 0 ? [t("home.notCounted", { count: summary.notCountedCount })] : []),
    ],
    next: first?.nextRenewal
      ? { phrase: t("renewal.phrase", { name: first.merchant, when: whenText(first.nextRenewal) }), href: `/account-subscription/${first.id}` }
      : null,
    paused: false,
    card: pendingRow,
    rows: (summary?.upcoming ?? []).map((sub) => {
      const days = daysFrom(today, sub.nextRenewal!);
      const date = formatDay(toLocalDate(sub.nextRenewal!));
      return {
        id: sub.id,
        name: sub.plan ? `${sub.merchant} · ${sub.plan}` : sub.merchant,
        tile: tileFor({ merchant: sub.merchant }),
        date: days <= 7 ? `${date} · ${whenText(sub.nextRenewal!)}` : date,
        amount: sub.price.amount && sub.price.currency ? formatDecimal(sub.price.amount, sub.price.currency, locale) : "—",
        href: `/account-subscription/${sub.id}`,
      };
    }),
    status:
      data === undefined && loading ? (
        <View style={styles.accountLoading} accessibilityLabel={t("account.loading")}>
          <ActivityIndicator color={colors.primary} />
          <T size={13} color={colors.muted}>{t("account.loading")}</T>
        </View>
      ) : data === undefined && error ? (
        <ErrorBox error={error} onRetry={reload} />
      ) : undefined,
  };
  return <SkyHome model={model} />;
}

/** Home without an account: the phone-only list (features/subscriptions/store). */
function PhoneHome() {
  const router = useRouter();
  const { state } = useSubscriptions();
  const { subscriptions, monitoringPaused } = state;
  if (subscriptions.length === 0) return <EmptyHome />;

  const total = totalMonthly(subscriptions);
  const otherCurrencies = otherCurrencyCount(subscriptions);
  const upcoming = byNextRenewal(subscriptions).slice(0, 3);
  const next = upcoming[0];
  const review = topReview(subscriptions);

  const card = review ? (
    <Tap onPress={() => router.push(`/subscription/${review.id}`)} style={styles.reviewCard} accessibilityRole="link" accessibilityLabel={t("home.reviewTitle", { name: review.name })}>
      <View style={{ flex: 1, gap: 4 }}>
        <T size={17} weight="bold">{t("home.reviewTitle", { name: review.name })}</T>
        <T size={13} color={colors.ink3}>
          {t("home.reviewBody", { active: activeDays(review) ?? 0, window: review.usage?.windowDays ?? 30, date: formatDay(review.nextRenewalAt) })}
        </T>
      </View>
      <View style={styles.tileCluster} pointerEvents="none">
        {[review, ...subscriptions.filter((s) => s.id !== review.id)].slice(0, 3).map((sub, i) => {
          const tile = tileFor(sub);
          const place = [
            { left: 4, top: 8, rotate: "-14deg" },
            { left: 40, top: 38, rotate: "10deg" },
            { left: 70, top: -4, rotate: "18deg" },
          ][i]!;
          return (
            <LetterTile
              key={sub.id}
              {...tile}
              size={46}
              radius={15}
              fontSize={18}
              style={{ position: "absolute", left: place.left, top: place.top, transform: [{ rotate: place.rotate }], boxShadow: "0px 6px 14px rgba(17, 24, 39, 0.15)" }}
            />
          );
        })}
        <View style={styles.reviewArrow}>
          <Icon name="arrowRight" size={18} color={colors.white} />
        </View>
      </View>
    </Tap>
  ) : (
    <View style={[styles.reviewCard, { height: undefined }]}>
      <View style={{ flex: 1, gap: 4 }}>
        <T size={17} weight="bold">{t("home.allGoodTitle")}</T>
        <T size={13} color={colors.ink3}>{t("home.allGoodBody")}</T>
      </View>
      <View style={[styles.reviewArrow, { position: "relative", backgroundColor: colors.primary }]}>
        <Icon name="check" size={18} color={colors.white} strokeWidth={2.6} />
      </View>
    </View>
  );

  const model: HomeModel = {
    total: { ...splitAmount(total), currency: HOME_CURRENCY, label: formatMoney({ amount: total, currency: HOME_CURRENCY }) },
    notes: otherCurrencies > 0 ? [t("home.otherCurrencies", { count: otherCurrencies })] : [],
    next: next ? { phrase: renewsPhrase(next), href: `/subscription/${next.id}` } : null,
    paused: monitoringPaused,
    card,
    rows: upcoming.map((sub) => ({
      id: sub.id,
      name: sub.name,
      tile: tileFor(sub),
      date: renewalDateLabel(sub),
      amount: formatMoney(sub.price),
      href: `/subscription/${sub.id}`,
    })),
  };
  return <SkyHome model={model} />;
}

export default function Home() {
  const { status } = useApiSession();
  // Wait for the stored session to be read, so the phone-only Home never flashes before the account one.
  if (status === "loading") {
    return (
      <View style={styles.screen}>
        <SkyBackground />
      </View>
    );
  }
  // Signed in: the account is the source of truth (ARCHITECTURE.md §5).
  return status === "signedIn" ? <AccountHome /> : <PhoneHome />;
}

const textShadow = { textShadowColor: "rgba(12, 45, 100, 0.45)", textShadowOffset: { width: 0, height: 1 }, textShadowRadius: 10 };

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.canvas },
  // Empty state (design screen 16)
  emptyContent: { paddingHorizontal: PAGE_X },
  accountLoading: { flexDirection: "row", alignItems: "center", gap: 10, paddingVertical: 12 },
  emptyHeader: { flexDirection: "row", alignItems: "center", gap: 12 },
  avatar: { width: 46, height: 46, borderRadius: 23, borderWidth: 2, borderColor: colors.white, alignItems: "center", justifyContent: "center" },
  art: { width: 248, height: 146, alignSelf: "center", marginTop: 44 },
  artFrame: {
    position: "absolute",
    left: 0,
    top: 21,
    width: 248,
    height: 120,
    borderRadius: 22,
    borderWidth: 1.5,
    borderStyle: "dashed",
    borderColor: colors.primaryPale,
    backgroundColor: "rgba(255, 255, 255, 0.45)",
  },
  floatTile: { position: "absolute", backgroundColor: colors.white, alignItems: "center", justifyContent: "center", boxShadow: shadow.float },
  artFori: { position: "absolute", left: 82, top: 38 },
  emptyBody: { marginTop: 8, paddingHorizontal: 12 },
  emptyActions: { gap: 11, marginTop: 22, paddingHorizontal: 24 },
  tip: {
    flexDirection: "row",
    alignItems: "center",
    gap: 12,
    marginTop: 22,
    padding: 12,
    borderRadius: 20,
    backgroundColor: colors.white,
    borderWidth: 1,
    borderColor: colors.line,
    boxShadow: shadow.card,
  },
  tipIcon: { width: 36, height: 36, borderRadius: 12, backgroundColor: colors.primarySoft, alignItems: "center", justifyContent: "center" },
  sky: { position: "absolute", left: 0, right: 0, top: 0, height: SKY_H, overflow: "visible" },
  overscroll: { position: "absolute", left: 0, right: 0, top: -1000, height: 1000, backgroundColor: "#1854A8" },
  cloud: { position: "absolute", left: 0, top: 0, height: SKY_H, width: CLOUD_W * 2, flexDirection: "row" },
  cloudTile: { width: CLOUD_W, height: SKY_H },
  skyFade: { position: "absolute", left: 0, right: 0, bottom: 0, height: 70 },
  content: { paddingHorizontal: PAGE_X, gap: 14 },
  topRow: { flexDirection: "row", justifyContent: "flex-end", gap: 10 },
  onSky: { flex: 1, ...textShadow },
  spend: { gap: 6, marginTop: 6 },
  spendLabel: { flexDirection: "row", alignItems: "center", gap: 8, alignSelf: "flex-start" },
  amountRow: { flexDirection: "row", alignItems: "center", justifyContent: "space-between" },
  currency: {
    height: 38,
    paddingHorizontal: 12,
    borderRadius: 19,
    backgroundColor: "rgba(255,255,255,0.2)",
    borderWidth: 1,
    borderColor: "rgba(255,255,255,0.4)",
    justifyContent: "center",
  },
  nextPill: { flexDirection: "row", alignItems: "center", alignSelf: "flex-start", gap: 6, height: 30, paddingHorizontal: 12, borderRadius: 15, backgroundColor: colors.white },
  actions: { flexDirection: "row", gap: 10, marginTop: 6 },
  action: { height: 52, borderRadius: 26, backgroundColor: colors.navy, flexDirection: "row", alignItems: "center", justifyContent: "center", gap: 8, paddingHorizontal: 18 },
  actionRound: { width: 52, paddingHorizontal: 0 },
  reviewCard: {
    marginTop: 30,
    height: 96,
    padding: 18,
    borderRadius: 24,
    backgroundColor: colors.white,
    boxShadow: shadow.hero,
    flexDirection: "row",
    alignItems: "center",
    overflow: "hidden",
  },
  tileCluster: { width: 120, height: 96 },
  reviewArrow: {
    position: "absolute",
    right: 0,
    top: 28,
    width: 40,
    height: 40,
    borderRadius: 20,
    backgroundColor: colors.ink,
    alignItems: "center",
    justifyContent: "center",
    boxShadow: `0px 0px 0px 4px ${colors.white}`,
  },
  seeAll: { flexDirection: "row", alignItems: "center", gap: 2, minHeight: 44 },
  listRow: { flexDirection: "row", alignItems: "center", gap: 12, paddingVertical: 12 },
});
