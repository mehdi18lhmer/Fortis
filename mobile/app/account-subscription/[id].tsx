// One subscription from the Fortis API, with its evidence and value check (ARCHITECTURE.md §12
// "Subscription Detail — evidence, next renewal basis, value level and evidence quality … uncertainty").
import { useLocalSearchParams, useRouter } from "expo-router";
import { ActivityIndicator, ScrollView, StyleSheet, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { ApiError } from "../../src/api/client";
import { useApiSession } from "../../src/api/session";
import { useRemote } from "../../src/api/useRemote";
import { T } from "../../src/components/Text";
import { Card, EmptyState, IconButton, ScreenHeader, SkyBackground, TopScrim } from "../../src/components/ui";
import { AccountSubscriptionCard, day } from "../../src/features/account-subscriptions/AccountSubscriptionCard";
import { ErrorBox } from "../../src/features/account-subscriptions/AccountSection";
import { fetchEvidence, fetchSubscription, fetchValueAssessment } from "../../src/features/account-subscriptions/api";
import { evidenceSourceText, quoteRows, valueText } from "../../src/features/account-subscriptions/labels";
import { t, useLanguage } from "../../src/i18n";
import { colors, PAGE_X } from "../../src/theme";

export default function AccountSubscriptionDetail() {
  useLanguage();
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const { id } = useLocalSearchParams<{ id: string }>();
  const { status, session } = useApiSession();
  const ready = status === "signedIn" && Boolean(id);

  const sub = useRemote((signal) => fetchSubscription(session, id, signal), [session, id], ready);
  const evidence = useRemote((signal) => fetchEvidence(session, id, signal), [session, id], ready);
  const value = useRemote((signal) => fetchValueAssessment(session, id, signal), [session, id], ready);

  const back = () => (router.canGoBack() ? router.back() : router.replace("/(tabs)/subscriptions"));
  const notFound = sub.error instanceof ApiError && sub.error.kind === "NOT_FOUND";

  return (
    <View style={styles.screen}>
      <SkyBackground />
      <ScrollView contentContainerStyle={[styles.content, { paddingTop: insets.top + 12, paddingBottom: insets.bottom + 32 }]}>
        <ScreenHeader title={t("account.detailTitle")} left={<IconButton icon="arrowLeft" label={t("common.back")} onPress={back} />} />

        {sub.loading || status === "loading" ? <ActivityIndicator color={colors.primary} style={{ marginTop: 24 }} /> : null}
        {notFound ? <EmptyState icon="info" title={t("account.notFound")} /> : null}
        {sub.error && !notFound && !sub.data ? <ErrorBox error={sub.error} onRetry={sub.reload} /> : null}

        {sub.data ? (
          <>
            <AccountSubscriptionCard sub={sub.data} onPress={() => {}} />

            <Card>
              <View style={{ gap: 6 }}>
                <T size={15} weight="semibold" accessibilityRole="header">{t("account.valueTitle")}</T>
                {value.data ? (
                  <T size={13} color={colors.ink2}>{valueText(value.data, t)}</T>
                ) : value.error ? (
                  <ErrorBox error={value.error} onRetry={value.reload} />
                ) : (
                  <ActivityIndicator color={colors.primary} />
                )}
              </View>
            </Card>

            <Card>
              <View style={{ gap: 12 }}>
                <T size={15} weight="semibold" accessibilityRole="header">{t("account.evidenceTitle")}</T>
                {evidence.error && !evidence.data ? <ErrorBox error={evidence.error} onRetry={evidence.reload} /> : null}
                {!evidence.data && !evidence.error ? <ActivityIndicator color={colors.primary} /> : null}
                {evidence.data?.map((e) => {
                  const rows = quoteRows(e, t);
                  return (
                    <View key={e.id} style={{ gap: 6 }}>
                      <T size={12} color={colors.muted}>{`${evidenceSourceText(e, t)} · ${day(e.capturedAt)}`}</T>
                      {rows.length === 0 ? <T size={13} color={colors.muted}>{t("account.noQuotes")}</T> : null}
                      {rows.map((row) => (
                        <View key={row.field} style={styles.quoteRow}>
                          <T size={12} weight="semibold" color={colors.ink2} style={styles.quoteField}>{row.field}</T>
                          {/* The receipt's own words, quoted as written (they may be in another language). */}
                          <T size={12} color={colors.ink} style={{ flex: 1 }} selectable>{`“${row.quote}”`}</T>
                        </View>
                      ))}
                    </View>
                  );
                })}
              </View>
            </Card>
          </>
        ) : null}
      </ScrollView>
      <TopScrim />
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.canvas },
  content: { paddingHorizontal: PAGE_X, gap: 14 },
  quoteRow: { flexDirection: "row", gap: 10, alignItems: "flex-start" },
  quoteField: { width: 110 },
});
