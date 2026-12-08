// Subscriptions (design screen 6): totals, search, filters and every subscription.
import { useLocalSearchParams, useRouter } from "expo-router";
import { useEffect, useMemo, useRef, useState } from "react";
import { Alert, ScrollView, StyleSheet, TextInput, View, type TextInputInstance } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Icon } from "../../src/components/Icon";
import { useTabBarSpace } from "../../src/components/TabBar";
import { Tap } from "../../src/components/Tap";
import { T } from "../../src/components/Text";
import { AccountSection } from "../../src/features/account-subscriptions/AccountSection";
import { EmptyState, FilterChips, IconButton, LetterTile, LinkButton, SkyBackground, Tag, TopScrim } from "../../src/components/ui";
import { categoryLabel, cycleAndRenewal, reviewLabel, tileFor } from "../../src/features/subscriptions/present";
import { byNextRenewal, byPrice, categoriesOf, isRenewingSoon, matchesQuery, needsReview, totalMonthly } from "../../src/features/subscriptions/selectors";
import { useSubscriptions } from "../../src/features/subscriptions/store";
import { t, useTextDirection } from "../../src/i18n";
import { formatMoney } from "../../src/lib/format";
import { colors, fonts, PAGE_X, radius, shadow } from "../../src/theme";

type Filter = "all" | "soon" | "review";
type Sort = "renewal" | "price";

export default function Subscriptions() {
  const textDirection = useTextDirection();
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const tabSpace = useTabBarSpace();
  const { focus } = useLocalSearchParams<{ focus?: string }>();
  const { state } = useSubscriptions();
  const { subscriptions, alerts } = state;
  const [query, setQuery] = useState("");
  const [filter, setFilter] = useState<Filter>("all");
  const [sort, setSort] = useState<Sort>("renewal");
  const input = useRef<TextInputInstance>(null);

  // Home's search button lands here with ?focus=1.
  useEffect(() => {
    if (focus !== "1") return;
    const timer = setTimeout(() => input.current?.focus(), 250);
    router.setParams({ focus: undefined });
    return () => clearTimeout(timer);
  }, [focus, router]);

  const now = useMemo(() => new Date(), []);
  const monthly = totalMonthly(subscriptions);
  const reviewCount = subscriptions.filter(needsReview).length;

  const visible = useMemo(() => {
    const sorted = sort === "price" ? byPrice(subscriptions) : byNextRenewal(subscriptions);
    return sorted
      .filter((s) => matchesQuery(s, query))
      .filter((s) => (filter === "soon" ? isRenewingSoon(s, now) : filter === "review" ? needsReview(s) : true));
  }, [filter, now, query, sort, subscriptions]);

  const chooseSort = () =>
    Alert.alert(t("subs.sortTitle"), undefined, [
      { text: t("subs.sortRenewal"), onPress: () => setSort("renewal") },
      { text: t("subs.sortPrice"), onPress: () => setSort("price") },
      { text: t("common.cancel"), style: "cancel" },
    ]);

  return (
    <View style={styles.screen}>
      <SkyBackground />
      <ScrollView
        keyboardShouldPersistTaps="handled"
        keyboardDismissMode="on-drag"
        contentContainerStyle={[styles.content, { paddingTop: insets.top + 12, paddingBottom: tabSpace }]}
      >
        <View style={styles.titleRow}>
          <View style={{ flex: 1, gap: 2 }}>
            <T size={26} weight="bold" tracking={-0.02} accessibilityRole="header">{t("subs.title")}</T>
            {/* An empty on-device list is not a real zero (ARCHITECTURE.md §19.6), so no "0 MAD / month". */}
            {subscriptions.length > 0 ? (
              <T size={13} color={colors.ink2}>
                {t("subs.totals", { month: formatMoney({ amount: monthly, currency: "MAD" }), year: formatMoney({ amount: monthly * 12, currency: "MAD" }) })}
              </T>
            ) : null}
          </View>
          <IconButton
            icon="bell"
            label={t("alerts.title")}
            badge={alerts.some((a) => !a.read) ? colors.primary : undefined}
            onPress={() => router.push("/alerts")}
          />
        </View>

        {/* Subscriptions held by the Fortis backend (ARCHITECTURE.md §18 step 10). The list below is the
            on-device one, until the whole app reads from the API. */}
        <AccountSection />

        <View style={styles.search}>
          <Icon name="search" size={20} color={colors.muted} />
          <TextInput
            ref={input}
            value={query}
            onChangeText={setQuery}
            placeholder={t("subs.search")}
            placeholderTextColor={colors.muted}
            accessibilityLabel={t("subs.search")}
            returnKeyType="search"
            clearButtonMode="while-editing"
            autoCorrect={false}
            style={[styles.searchInput, textDirection]}
          />
          <Tap onPress={chooseSort} haptics="selection" pressScale={0.92} style={styles.filterButton} accessibilityLabel={t("subs.sortTitle")}>
            <Icon name="sliders" size={18} color={colors.white} />
          </Tap>
        </View>

        <FilterChips<Filter>
          value={filter}
          onChange={setFilter}
          options={[
            { key: "all", label: t("subs.filterAll", { count: subscriptions.length }) },
            { key: "soon", label: t("subs.filterSoon") },
            { key: "review", label: reviewCount ? t("subs.filterReview", { count: reviewCount }) : t("subs.filterReviewNone") },
          ]}
        />

        <View style={{ gap: 10 }}>
          {visible.map((sub) => {
            const tile = tileFor(sub);
            const review = reviewLabel(sub);
            return (
              <Tap key={sub.id} onPress={() => router.push(`/subscription/${sub.id}`)} pressScale={0.98} haptics="selection" style={styles.card} accessibilityRole="link" accessibilityLabel={`${sub.name}, ${formatMoney(sub.price)}, ${cycleAndRenewal(sub)}`}>
                <View style={styles.cardTop}>
                  <LetterTile {...tile} />
                  <View style={{ flex: 1, minWidth: 0, gap: 2 }}>
                    <T size={12} color={colors.muted}>{cycleAndRenewal(sub)}</T>
                    <T size={15} weight="semibold" numberOfLines={1}>{sub.name}</T>
                  </View>
                  <T size={16} weight="bold">{formatMoney(sub.price)}</T>
                </View>
                <View style={styles.tags}>
                  {categoriesOf(sub).map((c) => (
                    <Tag key={c} label={categoryLabel(c)} />
                  ))}
                  {review ? <Tag tone="primary" label={review} /> : null}
                </View>
              </Tap>
            );
          })}

          {visible.length === 0 ? (
            subscriptions.length === 0 ? (
              <EmptyState
                icon="file"
                title={t("home.emptyTitle")}
                body={t("home.emptyBody")}
                action={<LinkButton label={t("home.addReceipt")} onPress={() => router.push("/add-receipt")} />}
              />
            ) : query ? (
              <EmptyState icon="search" title={t("subs.noResults", { query: query.trim() })} />
            ) : (
              <EmptyState icon="check" title={t("subs.emptyFilter")} />
            )
          ) : null}
        </View>
      </ScrollView>
      <TopScrim />
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.canvas },
  content: { paddingHorizontal: PAGE_X, gap: 14 },
  titleRow: { flexDirection: "row", alignItems: "center", gap: 12 },
  search: {
    flexDirection: "row",
    alignItems: "center",
    gap: 10,
    height: 52,
    paddingLeft: 16,
    paddingRight: 6,
    borderRadius: 26,
    backgroundColor: colors.white,
    boxShadow: "0px 2px 10px rgba(17, 24, 39, 0.05)",
  },
  searchInput: { flex: 1, minWidth: 0, fontFamily: fonts.regular, fontSize: 14, color: colors.ink, paddingVertical: 0 },
  filterButton: { width: 40, height: 40, borderRadius: 20, backgroundColor: colors.primary, alignItems: "center", justifyContent: "center" },
  card: {
    backgroundColor: colors.white,
    borderRadius: radius.card,
    borderWidth: 1,
    borderColor: colors.line,
    boxShadow: shadow.card,
    paddingVertical: 14,
    paddingHorizontal: 16,
    gap: 10,
  },
  cardTop: { flexDirection: "row", alignItems: "center", gap: 12 },
  tags: { flexDirection: "row", flexWrap: "wrap", gap: 6 },
});
