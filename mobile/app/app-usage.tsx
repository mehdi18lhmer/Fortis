// App usage (design screen 15): how to turn on Android's "Permit usage access" for Fortis.
// Android only (ARCHITECTURE.md §4): iPhone gives apps no equivalent, so on iOS "Open settings" explains
// that instead of pretending. Reading the actual usage numbers needs the native Kotlin module (§8.2), which
// arrives with a development build; until then this records the person's opt-in.
import { useRouter } from "expo-router";
import { Alert, Linking, Platform, StyleSheet, View } from "react-native";
import { Fori } from "../src/components/fori/Fori";
import { BrandTile, FormScreen } from "../src/components/forms";
import { Icon } from "../src/components/Icon";
import { haptic } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { IconButton, LinkButton, PrimaryButton, ScreenHeader } from "../src/components/ui";
import { useSubscriptions } from "../src/features/subscriptions/store";
import { t, useLanguage } from "../src/i18n";
import { colors } from "../src/theme";

/** Picture of the Android setting the person is about to change. Not interactive. */
function SettingPreview() {
  return (
    <View style={styles.preview} accessible accessibilityRole="image" accessibilityLabel={t("usage.illustrationA11y")}>
      <T size={12} weight="medium" color={colors.ink3}>{t("usage.cardLabel")}</T>
      <View style={styles.previewRow}>
        <BrandTile size={40} radius={12} iconSize={20} />
        <View style={{ flex: 1, gap: 1 }}>
          <T size={15} weight="semibold">Fortis</T>
          <T size={12} color={colors.muted}>{t("usage.permit")}</T>
        </View>
        <View style={styles.switch}>
          <View style={styles.knob} />
        </View>
      </View>
    </View>
  );
}

export default function AppUsage() {
  useLanguage();
  const router = useRouter();
  const { setSource } = useSubscriptions();

  const openSettings = async () => {
    if (Platform.OS !== "android") {
      Alert.alert(t("usage.androidOnlyTitle"), t("usage.androidOnlyBody"));
      return;
    }
    try {
      await Linking.sendIntent("android.settings.USAGE_ACCESS_SETTINGS");
    } catch {
      await Linking.openSettings().catch(() => {});
    }
    haptic("success");
    setSource("appUsage", true);
    router.back();
  };

  const steps = [t("usage.step1"), t("usage.step2"), t("usage.step3")];

  return (
    <FormScreen
      footer={
        <>
          <PrimaryButton label={t("usage.open")} onPress={openSettings} />
          <LinkButton label={t("usage.notNow")} onPress={() => router.back()} />
        </>
      }
    >
      <ScreenHeader title={t("usage.title")} left={<IconButton icon="arrowLeft" label={t("common.back")} onPress={() => router.back()} />} />

      <SettingPreview />

      <View style={styles.headingRow}>
        <Fori pose="point" size={48} accessibilityLabel={t("usage.foriA11y")} />
        <T size={26} weight="bold" tracking={-0.02} style={{ flex: 1 }} accessibilityRole="header">{t("usage.heading")}</T>
      </View>
      <T size={14} lh={1.45} color={colors.ink3} style={{ marginTop: 6 }}>{t("usage.body")}</T>

      <View style={styles.steps}>
        {steps.map((step, i) => (
          <View key={step} style={styles.step}>
            <View style={styles.stepNumber}>
              <T size={13} weight="bold" color={colors.white}>{String(i + 1)}</T>
            </View>
            <T size={14} weight="semibold" style={{ flex: 1 }}>{step}</T>
          </View>
        ))}
      </View>

      <View style={styles.note}>
        <View style={{ paddingTop: 2 }}>
          <Icon name="lock" size={13} color={colors.primary} />
        </View>
        <T size={13} lh={1.45} color={colors.primary} style={{ flex: 1 }}>{t("usage.note")}</T>
      </View>
    </FormScreen>
  );
}

const styles = StyleSheet.create({
  preview: {
    marginTop: 16,
    padding: 14,
    gap: 10,
    borderRadius: 26,
    backgroundColor: colors.white,
    borderWidth: 1,
    borderColor: colors.line,
    boxShadow: "0px 6px 18px rgba(17, 24, 39, 0.06)",
  },
  previewRow: { flexDirection: "row", alignItems: "center", gap: 12, padding: 10, borderRadius: 16, backgroundColor: "#F3F5F9" },
  switch: { width: 46, height: 28, borderRadius: 14, backgroundColor: colors.primary, padding: 3, alignItems: "flex-end", direction: "ltr" },
  knob: { width: 22, height: 22, borderRadius: 11, backgroundColor: colors.white, boxShadow: "0px 1px 3px rgba(17, 24, 39, 0.20)" },
  headingRow: { flexDirection: "row", alignItems: "center", gap: 18, marginTop: 24 },
  steps: { gap: 14, marginTop: 18 },
  step: { flexDirection: "row", alignItems: "center", gap: 12 },
  stepNumber: { width: 28, height: 28, borderRadius: 14, backgroundColor: colors.primary, alignItems: "center", justifyContent: "center" },
  note: { flexDirection: "row", gap: 8, marginTop: 20, padding: 14, borderRadius: 16, backgroundColor: colors.primarySoft },
});
