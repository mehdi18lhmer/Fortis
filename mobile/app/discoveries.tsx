// "To review": every proposal the Discovery Agent made that the user has not confirmed or rejected yet
// (GET /v1/discoveries; ARCHITECTURE.md §11.1, §12 screen 5 "Review discoveries").
import type { ApiDiscovery } from "@fortis/contracts";
import { useFocusEffect, useRouter } from "expo-router";
import { useCallback } from "react";
import { ActivityIndicator, RefreshControl, ScrollView, StyleSheet, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { useApiSession } from "../src/api/session";
import { useRemote } from "../src/api/useRemote";
import { Tap } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { EmptyState, IconButton, LetterTile, ScreenHeader, SkyBackground, Tag, TopScrim } from "../src/components/ui";
import { ErrorBox } from "../src/features/account-subscriptions/AccountSection";
import { fetchDiscoveries } from "../src/features/account-subscriptions/api";
import { formatDecimal } from "../src/features/account-subscriptions/labels";
import { tileFor } from "../src/features/subscriptions/present";
import { getLocale, t, useLanguage } from "../src/i18n";
import { colors, PAGE_X, radius, shadow } from "../src/theme";

export default function Discoveries() {
  useLanguage();
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const { status, session } = useApiSession();
  const list = useRemote((signal) => fetchDiscoveries(session, signal), [session], status === "signedIn");
  const { reload } = list;

  // Coming back from a review: the list changed.
  useFocusEffect(useCallback(() => reload(), [reload]));

  const back = () => (router.canGoBack() ? router.back() : router.replace("/(tabs)/subscriptions"));

  return (
    <View style={styles.screen}>
      <SkyBackground />
      <ScrollView
        contentContainerStyle={[styles.content, { paddingTop: insets.top + 12, paddingBottom: insets.bottom + 32 }]}
        refreshControl={<RefreshControl refreshing={list.refreshing} onRefresh={reload} />}
      >
        <ScreenHeader title={t("account.pending.title")} left={<IconButton icon="arrowLeft" label={t("common.back")} onPress={back} />} />
        {list.loading ? <ActivityIndicator color={colors.primary} style={{ marginTop: 24 }} /> : null}
        {list.error && !list.data ? <ErrorBox error={list.error} onRetry={reload} /> : null}
        {list.data && list.data.length === 0 ? <EmptyState icon="check" title={t("account.pending.empty")} /> : null}
        {list.data?.map((d) => (
          <DiscoveryRow key={d.id} discovery={d} onPress={() => router.push(`/review-discovery/${d.id}`)} />
        ))}
      </ScrollView>
      <TopScrim />
    </View>
  );
}

function DiscoveryRow({ discovery, onPress }: { discovery: ApiDiscovery; onPress: () => void }) {
  const merchant = discovery.fields.merchant ?? t("account.pending.unknownMerchant");
  const { amount, currency } = discovery.fields;
  return (
    <Tap onPress={onPress} pressScale={0.98} haptics="selection" style={styles.row} accessibilityRole="link" accessibilityLabel={merchant}>
      <LetterTile {...tileFor({ merchant })} />
      <View style={{ flex: 1, minWidth: 0, gap: 4 }}>
        <T size={15} weight="semibold" numberOfLines={1}>{merchant}</T>
        <T size={13} color={colors.ink2}>{amount && currency ? formatDecimal(amount, currency, getLocale()) : t("account.priceUnknown")}</T>
        <View style={{ flexDirection: "row" }}>
          <Tag tone={discovery.quality === "COMPLETE" ? "dark" : "primary"} label={t(`account.pending.quality.${discovery.quality}`)} />
        </View>
      </View>
    </Tap>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.canvas },
  content: { paddingHorizontal: PAGE_X, gap: 12 },
  row: {
    flexDirection: "row",
    alignItems: "center",
    gap: 12,
    backgroundColor: colors.white,
    borderRadius: radius.card,
    borderWidth: 1,
    borderColor: colors.line,
    boxShadow: shadow.card,
    padding: 14,
  },
});
