// Setup 3 · What do you pay for? The person picks the kinds of services they pay for, so discovery knows
// what to look for first. Optional: with nothing picked the button reads "Skip for now".
// Opened again from the "You're all set" checklist with ?from=done, in which case it returns there.
import { useLocalSearchParams, useRouter } from "expo-router";
import { useState } from "react";
import { StyleSheet, View } from "react-native";
import { Fori } from "../../src/components/fori/Fori";
import { FormScreen } from "../../src/components/forms";
import { Icon } from "../../src/components/Icon";
import { SetupHeader, SpeechBubble } from "../../src/components/setup";
import { Tap } from "../../src/components/Tap";
import { T } from "../../src/components/Text";
import { PrimaryButton } from "../../src/components/ui";
import { INTEREST_ICONS, INTERESTS, toggleInterest, type Interest } from "../../src/features/account/interests";
import { useAccount } from "../../src/features/account/store";
import { t, useLanguage } from "../../src/i18n";
import { colors } from "../../src/theme";

function Chip({ interest, on, onPress }: { interest: Interest; on: boolean; onPress: () => void }) {
  const label = t(`interests.names.${interest}`);
  return (
    <Tap
      onPress={onPress}
      haptics="selection"
      pressScale={0.96}
      style={[styles.chip, on ? styles.chipOn : styles.chipOff]}
      accessibilityRole="checkbox"
      accessibilityState={{ checked: on }}
      accessibilityLabel={label}
    >
      <View style={[styles.chipIcon, { backgroundColor: on ? "rgba(255,255,255,0.22)" : colors.primarySoft }]}>
        <Icon name={INTEREST_ICONS[interest]} size={15} color={on ? colors.white : colors.primary} />
      </View>
      <T size={13} weight="semibold" color={on ? colors.white : colors.ink} numberOfLines={1} style={{ flexShrink: 1 }}>
        {label}
      </T>
    </Tap>
  );
}

/** INTERESTS in rows of two. */
const ROWS: Interest[][] = INTERESTS.reduce<Interest[][]>((rows, key, i) => {
  if (i % 2 === 0) rows.push([key]);
  else rows[rows.length - 1]!.push(key);
  return rows;
}, []);

export default function InterestsStep() {
  useLanguage();
  const router = useRouter();
  const { from } = useLocalSearchParams<{ from?: string }>();
  const fromDone = from === "done";
  const { interests, setInterests } = useAccount();
  const [picked, setPicked] = useState<Interest[]>(interests);

  const next = () => {
    setInterests(picked);
    if (fromDone) router.back();
    else router.push("/connect");
  };

  const count = picked.length;

  return (
    <FormScreen footer={<PrimaryButton label={count > 0 ? t("interests.continue", { count }) : t("interests.skip")} onPress={next} />}>
      <SetupHeader step={2} onBack={() => (router.canGoBack() ? router.back() : router.replace("/onboarding"))} />

      <View style={styles.foriRow}>
        <Fori pose="search" size={64} accessibilityLabel={t("interests.foriA11y")} />
        <SpeechBubble style={styles.bubble}>{t("interests.bubble")}</SpeechBubble>
      </View>

      <T size={26} weight="bold" tracking={-0.02} style={{ marginTop: 12 }} accessibilityRole="header">
        {t("interests.title")}
      </T>
      <T size={14} lh={1.5} color={colors.ink3} style={{ marginTop: 6 }}>
        {t("interests.body")}
      </T>

      <View style={styles.grid} accessible={false} accessibilityLabel={t("interests.groupA11y")}>
        {ROWS.map((row) => (
          <View key={row.join()} style={styles.row}>
            {row.map((key) => (
              <Chip key={key} interest={key} on={picked.includes(key)} onPress={() => setPicked((list) => toggleInterest(list, key))} />
            ))}
          </View>
        ))}
      </View>
    </FormScreen>
  );
}

const styles = StyleSheet.create({
  foriRow: { flexDirection: "row", alignItems: "flex-start", gap: 12, marginTop: 14 },
  bubble: { marginTop: 2, maxWidth: 236 },
  grid: { gap: 10, marginTop: 18 },
  row: { flexDirection: "row", gap: 10 },
  chip: { flex: 1, flexDirection: "row", alignItems: "center", gap: 10, minHeight: 48, paddingHorizontal: 10, borderRadius: 14 },
  chipOn: { backgroundColor: colors.primary, boxShadow: "0px 6px 14px rgba(31, 111, 235, 0.28)" },
  chipOff: { backgroundColor: colors.white, borderWidth: 1, borderColor: colors.line },
  chipIcon: { width: 28, height: 28, borderRadius: 9, alignItems: "center", justifyContent: "center" },
});
