// "Reading your receipt": waits while the backend's Discovery worker reads the receipt (outbox + LLM,
// usually a few seconds), then opens the review of its proposal. Says so honestly when the text is not a
// subscription receipt, or when it takes too long (ARCHITECTURE.md §8.1 error behavior).
import { useLocalSearchParams, useRouter } from "expo-router";
import { useEffect, useState } from "react";
import { ActivityIndicator, StyleSheet, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { ApiError } from "../../src/api/client";
import { useApiSession } from "../../src/api/session";
import { T } from "../../src/components/Text";
import { EmptyState, IconButton, PrimaryButton, ScreenHeader, SecondaryButton, SkyBackground } from "../../src/components/ui";
import { ErrorBox } from "../../src/features/account-subscriptions/AccountSection";
import { fetchDiscoveries, fetchReceipt } from "../../src/features/account-subscriptions/api";
import { POLL_EVERY_MS, waitStep, type WaitStep } from "../../src/features/account-subscriptions/review";
import { t, useLanguage } from "../../src/i18n";
import { colors, PAGE_X } from "../../src/theme";

export default function ReceiptStatus() {
  useLanguage();
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const { id } = useLocalSearchParams<{ id: string }>();
  const { session } = useApiSession();
  const [step, setStep] = useState<WaitStep>({ kind: "WAIT" });
  const [error, setError] = useState<unknown>();
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    if (!id) return;
    const controller = new AbortController();
    const startedAt = Date.now(); // a retry ("Try again") starts a fresh wait
    let timer: ReturnType<typeof setTimeout> | undefined;

    const poll = async () => {
      try {
        const receipt = await fetchReceipt(session, id, controller.signal);
        const ready = receipt.status === "EXTRACTED" || receipt.status === "NEEDS_REVIEW";
        const discoveries = ready ? await fetchDiscoveries(session, controller.signal) : undefined;
        if (controller.signal.aborted) return;
        const next = waitStep(receipt, discoveries, Date.now() - startedAt);
        setError(undefined);
        if (next.kind === "REVIEW") {
          router.replace(`/review-discovery/${next.discoveryId}`);
        } else if (next.kind === "WAIT") {
          timer = setTimeout(poll, POLL_EVERY_MS);
        } else {
          setStep(next);
        }
      } catch (e) {
        if (controller.signal.aborted) return;
        // A 404 means it is not this user's receipt: stop. Anything else (offline…): show it, allow retry.
        setError(e);
      }
    };
    void poll();
    return () => {
      controller.abort();
      if (timer) clearTimeout(timer);
    };
  }, [id, session, router, attempt]);

  const close = () => (router.canGoBack() ? router.back() : router.replace("/(tabs)/subscriptions"));
  const another = () => router.replace("/add-receipt");

  return (
    <View style={[styles.screen, { paddingTop: insets.top + 12, paddingBottom: insets.bottom + 24 }]}>
      <SkyBackground />
      <ScreenHeader title={t("account.wait.title")} left={<IconButton icon="close" label={t("account.wait.close")} onPress={close} />} />

      {error ? (
        error instanceof ApiError && error.kind === "NOT_FOUND" ? (
          <EmptyState icon="info" title={t("account.notFound")} />
        ) : (
          <ErrorBox error={error} onRetry={() => setAttempt((n) => n + 1)} />
        )
      ) : step.kind === "WAIT" ? (
        <View style={styles.center} accessibilityLiveRegion="polite">
          <ActivityIndicator size="large" color={colors.primary} />
          <T size={14} color={colors.ink2} align="center">{t("account.wait.body")}</T>
        </View>
      ) : step.kind === "NOT_A_RECEIPT" ? (
        <View style={styles.center}>
          <EmptyState icon="info" title={t("account.wait.notReceiptTitle")} body={t("account.wait.notReceiptBody")} />
          <PrimaryButton label={t("account.wait.another")} onPress={another} />
          <SecondaryButton label={t("account.wait.close")} onPress={close} />
        </View>
      ) : (
        <View style={styles.center}>
          <EmptyState icon="clock" title={t("account.wait.timeoutTitle")} body={t("account.wait.timeoutBody")} />
          <PrimaryButton label={t("account.wait.close")} onPress={close} />
        </View>
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.canvas, paddingHorizontal: PAGE_X, gap: 16 },
  center: { flex: 1, justifyContent: "center", gap: 16 },
});
