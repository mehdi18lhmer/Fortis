// "From your Fortis account" on the Subscriptions tab: the subscriptions the Fortis backend holds.
// Four states (loading, error, empty, content), and a failed refresh keeps the last data on screen.
import { useFocusEffect, useRouter } from "expo-router";
import { useCallback } from "react";
import { ActivityIndicator, StyleSheet, View } from "react-native";
import { ApiError } from "../../api/client";
import { useApiSession } from "../../api/session";
import { useRemote } from "../../api/useRemote";
import { Icon } from "../../components/Icon";
import { Tap } from "../../components/Tap";
import { T } from "../../components/Text";
import { EmptyState, LinkButton, SectionHeader, SmallButton } from "../../components/ui";
import { t, useLanguage } from "../../i18n";
import { colors } from "../../theme";
import { AccountSubscriptionCard } from "./AccountSubscriptionCard";
import { fetchDiscoveries, fetchSubscriptions } from "./api";

/** The message for an API error, by kind. Never the server's own text. */
export function errorMessage(error: unknown): string {
  if (error instanceof ApiError && error.kind === "UNAUTHORIZED") return t("account.errorUnauthorized");
  if (error instanceof ApiError && error.kind === "OFFLINE") return t("account.errorOffline");
  return t("account.errorServer");
}

export function ErrorBox({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  const router = useRouter();
  const unauthorized = error instanceof ApiError && error.kind === "UNAUTHORIZED";
  return (
    <View style={styles.error} accessibilityRole="alert">
      <T size={13} color={colors.ink2} style={{ flex: 1 }}>{errorMessage(error)}</T>
      {unauthorized && __DEV__ ? (
        <SmallButton label={t("account.signInAgain")} onPress={() => router.push("/dev/backend")} compact />
      ) : (
        <SmallButton label={t("account.retry")} onPress={onRetry} compact />
      )}
    </View>
  );
}

/** "2 to review": receipts Fortis read that wait for the user to confirm. Opens the review list. */
export function PendingReviewRow({ count }: { count: number }) {
  const router = useRouter();
  if (count <= 0) return null;
  return (
    <Tap onPress={() => router.push("/discoveries")} haptics="selection" pressScale={0.98} style={styles.pending} accessibilityRole="link">
      <Icon name="sparkle" size={18} color={colors.primary} />
      <T size={14} weight="semibold" color={colors.primary} style={{ flex: 1 }}>
        {t("account.pending.row", { count })}
      </T>
      <Icon name="chevronRight" size={18} color={colors.primary} />
    </Tap>
  );
}

export function AccountSection() {
  useLanguage();
  const router = useRouter();
  const { status, session } = useApiSession();
  const remote = useRemote((signal) => fetchSubscriptions(session, signal), [session], status === "signedIn");
  const pending = useRemote((signal) => fetchDiscoveries(session, signal), [session], status === "signedIn");
  const reloadList = remote.reload;
  const reloadPending = pending.reload;

  // The tab stays mounted under the tab bar: refresh when the user comes back (e.g. after confirming).
  useFocusEffect(
    useCallback(() => {
      reloadList();
      reloadPending();
    }, [reloadList, reloadPending]),
  );

  // Wait for the stored session to be read: deciding "signed out" too early would flash the wrong UI.
  if (status === "loading") return null;
  if (status === "signedOut") {
    // No real sign-in exists yet (ARCHITECTURE.md §20); developers connect with the dev fixture user.
    return __DEV__ ? <LinkButton label={t("account.devConnect")} onPress={() => router.push("/dev/backend")} /> : null;
  }

  const { data, error, loading, reload } = remote;

  return (
    <View style={{ gap: 10 }}>
      <SectionHeader title={t("account.sectionTitle")} />

      <PendingReviewRow count={pending.data?.length ?? 0} />

      {loading ? (
        <View style={styles.loading} accessibilityLabel={t("account.loading")}>
          <ActivityIndicator color={colors.primary} />
          <T size={13} color={colors.muted}>{t("account.loading")}</T>
        </View>
      ) : null}

      {data === undefined && error ? <ErrorBox error={error} onRetry={reload} /> : null}

      {data !== undefined && error ? (
        <View style={styles.banner}>
          <T size={12} color={colors.ink2} style={{ flex: 1 }}>{t("account.refreshFailed")}</T>
          <SmallButton label={t("account.retry")} onPress={reload} compact variant="outline" />
        </View>
      ) : null}

      {data && data.length === 0 ? (
        <EmptyState icon="file" title={t("account.emptyTitle")} body={t("account.emptyBody")} />
      ) : null}

      {data?.map((sub) => (
        <AccountSubscriptionCard key={sub.id} sub={sub} onPress={() => router.push(`/account-subscription/${sub.id}`)} />
      ))}
    </View>
  );
}

const styles = StyleSheet.create({
  loading: { flexDirection: "row", alignItems: "center", gap: 10, paddingVertical: 12 },
  error: { flexDirection: "row", alignItems: "center", gap: 10, padding: 14, borderRadius: 16, backgroundColor: colors.white, borderWidth: 1, borderColor: colors.line },
  pending: { flexDirection: "row", alignItems: "center", gap: 10, padding: 14, borderRadius: 16, backgroundColor: colors.white, borderWidth: 1, borderColor: colors.line },
  banner: { flexDirection: "row", alignItems: "center", gap: 10, paddingVertical: 8, paddingHorizontal: 12, borderRadius: 12, backgroundColor: colors.white },
});
