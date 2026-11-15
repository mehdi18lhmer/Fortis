// Home (design screen 5): deep sky with drifting clouds, monthly spend, the
// subscription worth reviewing, and the next renewals.
import { Image } from "expo-image";
import { LinearGradient } from "expo-linear-gradient";
import { useFocusEffect, useRouter } from "expo-router";
import { setStatusBarStyle } from "expo-status-bar";
import { useCallback, useEffect, useRef } from "react";
import { Alert, Animated, Easing, ScrollView, StyleSheet, View, type ImageSourcePropType } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Icon, type IconName } from "../../src/components/Icon";
import { useReducedMotion } from "../../src/components/Motion";
import { useTabBarSpace } from "../../src/components/TabBar";
import { Tap } from "../../src/components/Tap";
import { T } from "../../src/components/Text";
import { Card, Divider, EmptyState, IconButton, LetterTile, LinkButton, SectionHeader, TopScrim } from "../../src/components/ui";
import { renewalDateLabel, renewsPhrase, tileFor } from "../../src/features/subscriptions/present";
import { activeDays, byNextRenewal, HOME_CURRENCY, otherCurrencyCount, topReview, totalMonthly } from "../../src/features/subscriptions/selectors";
import { useSubscriptions } from "../../src/features/subscriptions/store";
import { t } from "../../src/i18n";
import { formatDay, formatMoney, splitAmount } from "../../src/lib/format";
import { colors, gradients, PAGE_X, shadow } from "../../src/theme";

const SKY_H = 430;
const CLOUD_W = 780;

/** One horizontally tiling cloud layer that drifts left forever. */
function CloudLayer({ source, seconds }: { source: ImageSourcePropType; seconds: number }) {
  const reduced = useReducedMotion();
  const x = useRef(new Animated.Value(0)).current;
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

export default function Home() {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const tabSpace = useTabBarSpace();
  const { state, toggleHideAmounts } = useSubscriptions();
  const { subscriptions, alerts, hideAmounts, monitoringPaused } = state;

  useFocusEffect(
    useCallback(() => {
      setStatusBarStyle("light");
      return () => setStatusBarStyle("dark");
    }, []),
  );

  const total = totalMonthly(subscriptions);
  const otherCurrencies = otherCurrencyCount(subscriptions);
  const { whole, cents } = splitAmount(total);
  const upcoming = byNextRenewal(subscriptions).slice(0, 3);
  const next = upcoming[0];
  const review = topReview(subscriptions);
  const unread = alerts.some((a) => !a.read);
  const hidden = "••••";

  const openMore = () =>
    Alert.alert(t("home.more"), undefined, [
      { text: t("home.manageSources"), onPress: () => router.push("/connect?from=profile") },
      { text: t("alerts.title"), onPress: () => router.push("/alerts") },
      { text: t("common.cancel"), style: "cancel" },
    ]);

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
              <T size={48} weight="bold" tracking={-0.02} color={colors.white} style={[styles.onSky, { lineHeight: 56 }]} accessibilityLabel={hideAmounts ? t("home.hidden") : `${t("home.monthlySpend")}: ${formatMoney({ amount: total, currency: HOME_CURRENCY })}`}>
                {hideAmounts ? hidden : whole}
                {hideAmounts ? null : <T size={48} weight="bold" color="rgba(255,255,255,0.6)">{cents}</T>}
              </T>
              <View style={styles.currency}>
                <T size={14} weight="semibold" color={colors.white}>{HOME_CURRENCY}</T>
              </View>
            </View>
            {otherCurrencies > 0 ? (
              <T size={12} weight="medium" color={colors.white} style={textShadow}>{t("home.otherCurrencies", { count: otherCurrencies })}</T>
            ) : null}
            {monitoringPaused ? (
              <View style={styles.nextPill}>
                <Icon name="pause" size={14} color={colors.primaryPressed} />
                <T size={13} weight="semibold" color={colors.primaryPressed}>{t("home.paused")}</T>
              </View>
            ) : next ? (
              <Tap onPress={() => router.push(`/subscription/${next.id}`)} style={styles.nextPill} accessibilityRole="link">
                <Icon name="calendar" size={14} color={colors.primaryPressed} />
                <T size={13} weight="semibold" color={colors.primaryPressed}>{renewsPhrase(next)}</T>
              </Tap>
            ) : null}
          </View>

          <View style={styles.actions}>
            <ActionPill icon="plus" label={t("home.addReceipt")} onPress={() => router.push("/add-receipt")} />
            <ActionPill icon="arrowUpRight" label={t("tabs.insights")} onPress={() => router.navigate("/(tabs)/insights")} />
            <ActionPill icon="dots" round label={t("home.more")} onPress={openMore} />
          </View>

          {review ? (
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
          ) : subscriptions.length > 0 ? (
            <View style={[styles.reviewCard, { height: undefined }]}>
              <View style={{ flex: 1, gap: 4 }}>
                <T size={17} weight="bold">{t("home.allGoodTitle")}</T>
                <T size={13} color={colors.ink3}>{t("home.allGoodBody")}</T>
              </View>
              <View style={[styles.reviewArrow, { position: "relative", backgroundColor: colors.primary }]}>
                <Icon name="check" size={18} color={colors.white} strokeWidth={2.6} />
              </View>
            </View>
          ) : null}

          <SectionHeader
            title={t("home.upcoming")}
            action={
              subscriptions.length > 0 ? (
                <Tap onPress={() => router.navigate("/(tabs)/subscriptions")} haptics="selection" style={styles.seeAll} accessibilityRole="link">
                  <T size={14} weight="medium" color={colors.primary}>{t("common.seeAll")}</T>
                  <Icon name="chevronRight" size={16} color={colors.primary} />
                </Tap>
              ) : null
            }
          />

          <Card padding={0} style={{ paddingHorizontal: 16, paddingVertical: 4 }}>
            {upcoming.length === 0 ? (
              <EmptyState
                icon="file"
                title={t("home.emptyTitle")}
                body={t("home.emptyBody")}
                action={<LinkButton label={t("home.addReceipt")} onPress={() => router.push("/add-receipt")} />}
              />
            ) : (
              upcoming.map((sub, i) => {
                const tile = tileFor(sub);
                return (
                  <View key={sub.id}>
                    {i > 0 ? <Divider /> : null}
                    <Tap onPress={() => router.push(`/subscription/${sub.id}`)} pressScale={0.98} haptics="selection" style={styles.listRow} accessibilityRole="link">
                      <LetterTile {...tile} size={42} fontSize={16} />
                      <View style={{ flex: 1, gap: 2 }}>
                        <T size={15} weight="semibold" numberOfLines={1}>{sub.name}</T>
                        <T size={12} color={colors.muted}>{renewalDateLabel(sub)}</T>
                      </View>
                      <T size={15} weight="bold">{hideAmounts ? hidden : formatMoney(sub.price)}</T>
                    </Tap>
                  </View>
                );
              })
            )}
          </Card>
        </View>
      </ScrollView>
      <TopScrim rgb="24,84,168" />
    </View>
  );
}

const textShadow = { textShadowColor: "rgba(12, 45, 100, 0.45)", textShadowOffset: { width: 0, height: 1 }, textShadowRadius: 10 };

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.canvas },
  sky: { position: "absolute", left: 0, right: 0, top: 0, height: SKY_H, overflow: "visible" },
  overscroll: { position: "absolute", left: 0, right: 0, top: -1000, height: 1000, backgroundColor: "#1854A8" },
  cloud: { position: "absolute", left: 0, top: 0, height: SKY_H, width: CLOUD_W * 2, flexDirection: "row" },
  cloudTile: { width: CLOUD_W, height: SKY_H },
  skyFade: { position: "absolute", left: 0, right: 0, bottom: 0, height: 70 },
  content: { paddingHorizontal: PAGE_X, gap: 14 },
  topRow: { flexDirection: "row", justifyContent: "flex-end" },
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
