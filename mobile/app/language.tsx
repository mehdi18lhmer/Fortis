// Profile settings · Language. Choosing a language switches the app at once, including Arabic RTL.
import { useRouter } from "expo-router";
import { useState } from "react";
import { StyleSheet, View } from "react-native";
import { Fori } from "../src/components/fori/Fori";
import { FormScreen } from "../src/components/forms";
import { ZelligePattern } from "../src/components/setup";
import { haptic, Tap } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { IconButton, PrimaryButton, ScreenHeader } from "../src/components/ui";
import { LANGUAGES } from "../src/features/preferences/language";
import { setLanguage, t, useLanguage, type Language } from "../src/i18n";
import { colors } from "../src/theme";

function Radio({ on }: { on: boolean }) {
  return <View style={[styles.radio, on ? styles.radioOn : styles.radioOff]}>{on ? <View style={styles.radioDot} /> : null}</View>;
}

export default function LanguageSettings() {
  const router = useRouter();
  const language = useLanguage(); // re-render this screen when the language changes
  const [saving, setSaving] = useState(false);
  const [failed, setFailed] = useState(false);
  const close = () => router.canGoBack() ? router.back() : router.replace("/profile");

  const choose = async (code: Language) => {
    if (saving) return;
    haptic("selection");
    setSaving(true);
    setFailed(false);
    try {
      await setLanguage(code);
    } catch {
      setFailed(true);
    } finally {
      setSaving(false);
    }
  };

  return (
    <FormScreen
      decoration={<ZelligePattern />}
      footer={<PrimaryButton label={t("common.done")} disabled={saving || failed} onPress={close} />}
    >
      <ScreenHeader title={t("profile.language")} left={<IconButton icon="arrowLeft" label={t("common.back")} onPress={close} />} />

      <View style={styles.hero}>
        <Fori pose="wave" size={120} accessibilityLabel={t("language.foriA11y")} />
      </View>

      <T size={24} weight="bold" tracking={-0.02} align="center" style={{ marginTop: 18 }} accessibilityRole="header">
        {t("language.settingsTitle")}
      </T>
      <T size={14} lh={1.5} color={colors.ink3} align="center" style={styles.body}>
        {t("language.body")}
      </T>

      <View style={styles.list} accessibilityRole="radiogroup">
        {LANGUAGES.map(({ code, native }) => {
          const on = code === language;
          return (
            <Tap
              key={code}
              onPress={() => void choose(code)}
              disabled={saving}
              haptics="none"
              pressScale={0.98}
              style={[styles.card, on ? styles.cardOn : styles.cardOff]}
              accessibilityRole="radio"
              accessibilityState={{ checked: on, disabled: saving }}
              accessibilityLabel={`${native}, ${t(`language.names.${code}`)}`}
              accessibilityLanguage={code}
            >
              <Radio on={on} />
              <View style={{ flex: 1, gap: 2 }}>
                <T size={15} weight="semibold">{native}</T>
                <T size={12} color={colors.muted}>{t(`language.names.${code}`)}</T>
              </View>
            </Tap>
          );
        })}
      </View>
      {failed ? <T color={colors.danger} lh={1.5} style={{ marginTop: 12 }} accessibilityRole="alert">{t("language.saveError")}</T> : null}
    </FormScreen>
  );
}

const styles = StyleSheet.create({
  hero: { alignItems: "center", marginTop: 22 },
  body: { marginTop: 8, paddingHorizontal: 8 },
  list: { gap: 11, marginTop: 22 },
  card: { flexDirection: "row", alignItems: "center", gap: 14, minHeight: 64, paddingHorizontal: 18, paddingVertical: 12, borderRadius: 16 },
  cardOn: { backgroundColor: "#F2F7FF", borderWidth: 1.5, borderColor: colors.primary },
  cardOff: { backgroundColor: colors.white, borderWidth: 1, borderColor: colors.line },
  radio: { width: 20, height: 20, borderRadius: 10, alignItems: "center", justifyContent: "center" },
  radioOn: { backgroundColor: colors.primary },
  radioOff: { borderWidth: 1.5, borderColor: "#CBD5E1", backgroundColor: colors.white },
  radioDot: { width: 7, height: 7, borderRadius: 3.5, backgroundColor: colors.white },
});
