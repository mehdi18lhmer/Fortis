// "Is this right?" — the user checks what the Discovery Agent proposed, fixes anything wrong, and confirms
// (ARCHITECTURE.md §3.1 step 5, §8.1). Nothing becomes a subscription before this. Each field shows the
// receipt words that support it, or says plainly that Fortis could not find it.
import type { ApiBillingCycle, ApiDiscovery, ApiDiscoveryField } from "@fortis/contracts";
import { useLocalSearchParams, useRouter } from "expo-router";
import { useState } from "react";
import { ActivityIndicator, Alert, View } from "react-native";
import { ApiError } from "../../src/api/client";
import { useApiSession } from "../../src/api/session";
import { useRemote } from "../../src/api/useRemote";
import { haptic } from "../../src/components/Tap";
import { Field, FormScreen, TextField } from "../../src/components/forms";
import { T } from "../../src/components/Text";
import { EmptyState, FilterChips, IconButton, PrimaryButton, ScreenHeader, SecondaryButton } from "../../src/components/ui";
import { errorMessage, ErrorBox } from "../../src/features/account-subscriptions/AccountSection";
import { confirmDiscovery, fetchDiscoveries, rejectDiscovery } from "../../src/features/account-subscriptions/api";
import { correctionsFor, CYCLES, draftFrom, serverFieldErrors, validateDraft, type FieldErrors, type ReviewDraft } from "../../src/features/account-subscriptions/review";
import { t, useLanguage } from "../../src/i18n";
import { colors } from "../../src/theme";

/** Most receipts are monthly or yearly: those chips come first, so the chosen one is visible without scrolling. */
const CHIP_ORDER: ApiBillingCycle[] = ["MONTHLY", "ANNUAL", ...CYCLES.filter((c) => c !== "MONTHLY" && c !== "ANNUAL")];

export default function ReviewDiscovery() {
  useLanguage();
  const router = useRouter();
  const { id } = useLocalSearchParams<{ id: string }>();
  const { status, session } = useApiSession();
  const list = useRemote((signal) => fetchDiscoveries(session, signal), [session], status === "signedIn");
  const discovery = list.data?.find((d) => d.id === id);

  const close = () => (router.canGoBack() ? router.back() : router.replace("/(tabs)/subscriptions"));
  const header = <ScreenHeader title={t("account.review.title")} left={<IconButton icon="close" label={t("common.close")} onPress={close} />} />;

  if (discovery) return <ReviewForm key={discovery.id} discovery={discovery} header={header} />;

  return (
    <FormScreen>
      {header}
      {list.loading || status === "loading" ? <ActivityIndicator color={colors.primary} style={{ marginTop: 24 }} /> : null}
      {list.error && !list.data ? <ErrorBox error={list.error} onRetry={list.reload} /> : null}
      {/* Loaded, but not in the pending list: already confirmed/rejected, or not this user's. */}
      {list.data ? <EmptyState icon="check" title={t("account.review.gone")} /> : null}
    </FormScreen>
  );
}

function ReviewForm({ discovery, header }: { discovery: ApiDiscovery; header: React.ReactNode }) {
  const router = useRouter();
  const { session } = useApiSession();
  const [draft, setDraft] = useState<ReviewDraft>(() => draftFrom(discovery));
  const [errors, setErrors] = useState<FieldErrors>({});
  const [serverErrors, setServerErrors] = useState<Partial<Record<ApiDiscoveryField, string>>>({});
  const [busy, setBusy] = useState(false);
  const [formError, setFormError] = useState<string | undefined>();

  const set = (field: ApiDiscoveryField) => (value: string) => {
    setDraft((d) => ({ ...d, [field]: value }));
    setErrors((e) => ({ ...e, [field]: undefined }));
    setServerErrors((e) => ({ ...e, [field]: undefined }));
  };

  /** The line under a field: its problem, else its supporting quote, else "not found". */
  const note = (field: ApiDiscoveryField): { text: string; error: boolean } | undefined => {
    const problem = errors[field] ? t(`account.review.error.${errors[field]}`) : serverErrors[field];
    if (problem) return { text: problem, error: true };
    const quote = discovery.evidenceQuotes[field];
    if (quote && draft[field] === (discovery.fields[field] ?? "")) return { text: t("account.review.fromReceipt", { quote }), error: false };
    if (discovery.unknownFields.includes(field) && !draft[field].trim()) return { text: t("account.review.notFound"), error: false };
    return undefined;
  };

  const confirm = async () => {
    if (busy) return;
    const found = validateDraft(discovery, draft);
    setErrors(found);
    if (Object.values(found).some(Boolean)) {
      haptic("error");
      return;
    }
    setBusy(true);
    setFormError(undefined);
    try {
      const result = await confirmDiscovery(session, discovery.id, correctionsFor(discovery, draft));
      haptic("success");
      router.replace(result.subscriptionId ? `/account-subscription/${result.subscriptionId}` : "/(tabs)/subscriptions");
    } catch (error) {
      // Keep everything typed (saves preserve work); say what happened.
      if (error instanceof ApiError && error.kind === "INVALID") setServerErrors(serverFieldErrors(error.problem));
      else if (error instanceof ApiError && (error.kind === "CONFLICT" || error.kind === "NOT_FOUND")) {
        Alert.alert(t("account.review.alreadyReviewed"), undefined, [{ text: t("common.close"), onPress: () => router.back() }]);
      } else setFormError(errorMessage(error));
    } finally {
      setBusy(false);
    }
  };

  const reject = () =>
    Alert.alert(t("account.review.rejectTitle"), t("account.review.rejectBody"), [
      { text: t("common.cancel"), style: "cancel" },
      {
        text: t("account.review.reject"),
        style: "destructive",
        onPress: async () => {
          setBusy(true);
          try {
            await rejectDiscovery(session, discovery.id);
            router.replace("/(tabs)/subscriptions");
          } catch (error) {
            setFormError(errorMessage(error));
          } finally {
            setBusy(false);
          }
        },
      },
    ]);

  const line = (field: ApiDiscoveryField) => {
    const n = note(field);
    return n ? <T size={12} color={n.error ? colors.danger : colors.muted} accessibilityLiveRegion={n.error ? "polite" : "none"}>{n.text}</T> : null;
  };

  const text = (field: ApiDiscoveryField, props: Partial<React.ComponentProps<typeof TextField>> = {}) => (
    <Field label={t(`account.review.field.${field}`)}>
      <TextField
        value={draft[field]}
        onChangeText={set(field)}
        invalid={Boolean(errors[field] || serverErrors[field])}
        autoCorrect={false}
        accessibilityLabel={t(`account.review.field.${field}`)}
        {...props}
      />
      {line(field)}
    </Field>
  );

  return (
    <FormScreen
      // Room between the fields: each one ends with a "From your receipt" quote under its input.
      contentStyle={{ gap: 16 }}
      footer={
        <View style={{ gap: 10 }}>
          {formError ? <T size={13} color={colors.danger} align="center">{formError}</T> : null}
          <PrimaryButton label={busy ? t("account.review.confirming") : t("account.review.confirm")} onPress={confirm} disabled={busy} />
          <SecondaryButton label={t("account.review.reject")} onPress={reject} />
        </View>
      }
    >
      {header}
      <T size={13} lh={1.45} color={colors.ink2}>{t("account.review.intro")}</T>

      {text("merchant")}
      {text("plan", { placeholder: t("account.review.optional") })}
      {text("amount", { keyboardType: "decimal-pad", placeholder: "59.99" })}
      {text("currency", { autoCapitalize: "characters", maxLength: 3, placeholder: "MAD" })}

      <Field label={t("account.review.field.billingCycle")}>
        <FilterChips<ApiBillingCycle | "">
          value={draft.billingCycle as ApiBillingCycle | ""}
          onChange={set("billingCycle")}
          options={[...CHIP_ORDER.map((c) => ({ key: c, label: t(`account.cycle.${c}`) })), { key: "" as const, label: t("account.review.cycleUnknown") }]}
        />
        {line("billingCycle")}
      </Field>

      {text("renewalDate", { placeholder: "YYYY-MM-DD", keyboardType: "numbers-and-punctuation", maxLength: 10 })}
    </FormScreen>
  );
}
