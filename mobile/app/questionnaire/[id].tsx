// "About this subscription": the 4 questions the value check needs, plus optional purpose and notes
// (ARCHITECTURE.md §9.1, §11.1). Every answer is optional: skipping one is "not answered", never a default
// score. Notes stay in the backend: they are never scored or sent to the AI service.
import type { ApiQuestionnaireAnswers } from "@fortis/contracts";
import { useLocalSearchParams, useRouter } from "expo-router";
import { useState } from "react";
import { ActivityIndicator, StyleSheet, TextInput, View } from "react-native";
import { useApiSession } from "../../src/api/session";
import { useRemote } from "../../src/api/useRemote";
import { haptic, Tap } from "../../src/components/Tap";
import { Field, FormScreen } from "../../src/components/forms";
import { T } from "../../src/components/Text";
import { FilterChips, IconButton, PrimaryButton, ScreenHeader } from "../../src/components/ui";
import { errorMessage, ErrorBox } from "../../src/features/account-subscriptions/AccountSection";
import { fetchQuestionnaire, saveQuestionnaire } from "../../src/features/account-subscriptions/api";
import { answersBody, coreAnswered } from "../../src/features/account-subscriptions/review";
import { t, useLanguage, useTextDirection } from "../../src/i18n";
import { colors, fonts, radius } from "../../src/theme";

type Options<K extends string> = readonly K[];
const AFFORDABILITY: Options<NonNullable<ApiQuestionnaireAnswers["affordability"]>> = ["COMFORTABLE", "MANAGEABLE", "STRETCH", "UNAFFORDABLE"];
const REPLACEABILITY: Options<NonNullable<ApiQuestionnaireAnswers["replaceability"]>> = ["EASY", "MODERATE", "HARD"];
const PURPOSE: Options<NonNullable<ApiQuestionnaireAnswers["purpose"]>> = ["PERSONAL", "HOUSEHOLD", "WORK", "STUDY", "OTHER"];

export default function Questionnaire() {
  useLanguage();
  const router = useRouter();
  const { id } = useLocalSearchParams<{ id: string }>();
  const { status, session } = useApiSession();
  const current = useRemote((signal) => fetchQuestionnaire(session, id, signal), [session, id], status === "signedIn" && Boolean(id));

  const close = () => (router.canGoBack() ? router.back() : router.replace(`/account-subscription/${id}`));
  const header = <ScreenHeader title={t("account.questionnaire.title")} left={<IconButton icon="close" label={t("common.close")} onPress={close} />} />;

  if (current.data) return <QuestionnaireForm key={current.data.subscriptionId} subscriptionId={id} initial={current.data.answers} header={header} onSaved={close} />;
  return (
    <FormScreen>
      {header}
      {current.error ? <ErrorBox error={current.error} onRetry={current.reload} /> : <ActivityIndicator color={colors.primary} style={{ marginTop: 24 }} />}
    </FormScreen>
  );
}

/** 1–5 scale. Tapping the selected value again clears it (back to "not answered"). */
function Scale({ value, onChange, label }: { value: number | null; onChange: (v: number | null) => void; label: string }) {
  return (
    <View style={{ gap: 6 }}>
      <View style={styles.scale} accessibilityRole="radiogroup" accessibilityLabel={label}>
        {[1, 2, 3, 4, 5].map((n) => {
          const on = value === n;
          return (
            <Tap
              key={n}
              onPress={() => onChange(on ? null : n)}
              haptics="selection"
              pressScale={0.92}
              style={[styles.dot, on && styles.dotOn]}
              accessibilityRole="radio"
              accessibilityState={{ selected: on }}
              accessibilityLabel={`${n} / 5`}
            >
              <T size={15} weight="semibold" color={on ? colors.white : colors.ink2}>{n}</T>
            </Tap>
          );
        })}
      </View>
      <View style={styles.scaleEnds}>
        <T size={11} color={colors.muted}>{t("account.questionnaire.scaleLow")}</T>
        <T size={11} color={colors.muted}>{t("account.questionnaire.scaleHigh")}</T>
      </View>
    </View>
  );
}

/** Single choice with "" = not answered (tapping the selected chip again clears it). */
function Choice<K extends string>({ options, value, onChange, prefix }: { options: Options<K>; value: K | null; onChange: (v: K | null) => void; prefix: string }) {
  return (
    <FilterChips<K | "">
      value={value ?? ""}
      onChange={(k) => onChange(k === "" || k === value ? null : (k as K))}
      options={options.map((o) => ({ key: o, label: t(`${prefix}.${o}`) }))}
    />
  );
}

function QuestionnaireForm({ subscriptionId, initial, header, onSaved }: {
  subscriptionId: string;
  initial: ApiQuestionnaireAnswers;
  header: React.ReactNode;
  onSaved: () => void;
}) {
  const textDirection = useTextDirection();
  const { session } = useApiSession();
  const [answers, setAnswers] = useState<ApiQuestionnaireAnswers>(initial);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | undefined>();
  const set = <K extends keyof ApiQuestionnaireAnswers>(key: K) => (value: ApiQuestionnaireAnswers[K]) => setAnswers((a) => ({ ...a, [key]: value }));

  const save = async () => {
    if (busy) return;
    setBusy(true);
    setError(undefined);
    try {
      await saveQuestionnaire(session, subscriptionId, answersBody(answers));
      haptic("success");
      onSaved();
    } catch (e) {
      setError(errorMessage(e)); // answers stay on screen; the user can retry
    } finally {
      setBusy(false);
    }
  };

  return (
    <FormScreen
      footer={
        <View style={{ gap: 8 }}>
          {error ? <T size={13} color={colors.danger} align="center">{error}</T> : null}
          <T size={12} color={colors.muted} align="center">{t("account.questionnaire.answered", { count: coreAnswered(answers) })}</T>
          <PrimaryButton label={busy ? t("account.questionnaire.saving") : t("account.questionnaire.save")} onPress={save} disabled={busy} />
        </View>
      }
    >
      {header}
      <T size={13} lh={1.45} color={colors.ink2}>{t("account.questionnaire.intro")}</T>

      <Field label={t("account.questionnaire.importance")}>
        <Scale value={answers.importance} onChange={set("importance")} label={t("account.questionnaire.importance")} />
      </Field>
      <Field label={t("account.questionnaire.satisfaction")}>
        <Scale value={answers.satisfaction} onChange={set("satisfaction")} label={t("account.questionnaire.satisfaction")} />
      </Field>
      <Field label={t("account.questionnaire.affordability")}>
        <Choice options={AFFORDABILITY} value={answers.affordability} onChange={set("affordability")} prefix="account.questionnaire.affordabilityOption" />
      </Field>
      <Field label={t("account.questionnaire.replaceability")}>
        <Choice options={REPLACEABILITY} value={answers.replaceability} onChange={set("replaceability")} prefix="account.questionnaire.replaceabilityOption" />
      </Field>
      <Field label={t("account.questionnaire.purpose")}>
        <Choice options={PURPOSE} value={answers.purpose} onChange={set("purpose")} prefix="account.questionnaire.purposeOption" />
      </Field>
      <Field label={t("account.questionnaire.notes")}>
        <TextInput
          value={answers.notes ?? ""}
          onChangeText={(v) => set("notes")(v)}
          multiline
          maxLength={2000}
          textAlignVertical="top"
          accessibilityLabel={t("account.questionnaire.notes")}
          placeholderTextColor={colors.muted}
          style={[styles.notes, textDirection]}
        />
      </Field>
    </FormScreen>
  );
}

const styles = StyleSheet.create({
  scale: { flexDirection: "row", justifyContent: "space-between", gap: 8 },
  dot: { flex: 1, height: 48, borderRadius: radius.card, alignItems: "center", justifyContent: "center", backgroundColor: colors.white, borderWidth: 1, borderColor: colors.line },
  dotOn: { backgroundColor: colors.primary, borderColor: colors.primary },
  scaleEnds: { flexDirection: "row", justifyContent: "space-between" },
  notes: {
    minHeight: 96,
    padding: 14,
    borderRadius: 16,
    backgroundColor: colors.white,
    borderWidth: 1,
    borderColor: colors.line,
    fontFamily: fonts.regular,
    fontSize: 14,
    color: colors.ink,
  },
});
