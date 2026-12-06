import { ScrollView, StyleSheet, View } from "react-native";
import { useRouter } from "expo-router";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Fori } from "../src/components/fori/Fori";
import { RoundButton } from "../src/components/fori/experience";
import { T } from "../src/components/Text";
import { PrimaryButton } from "../src/components/ui";
import { colors } from "../src/theme";
import { t } from "../src/i18n";

export default function Privacy() {
  const router = useRouter(); const insets = useSafeAreaInsets();
  const close = () => router.canGoBack() ? router.back() : router.replace("/home");
  return <View style={[styles.screen, { paddingTop: insets.top + 16 }]}>
    <View style={styles.top}><T size={14} weight="semibold" color={colors.primary}>FORTIS · FORI</T><RoundButton icon="close" label={t("common.close")} onPress={close} /></View>
    <ScrollView contentContainerStyle={styles.body}>
      <Fori pose="peek" size={110} accessibilityLabel={t("fori.a11y.peek")} />
      <T size={34} weight="bold" tracking={-0.035} style={{ marginTop: 24 }} accessibilityRole="header">{t("experience.privacyTitle")}</T>
      <T size={16} color={colors.ink3} lh={1.65} style={{ marginTop: 16 }}>{t("experience.privacyIntro")}</T>
      {(["data", "voice", "control"] as const).map(key => <View key={key} style={styles.section}>
        <T size={19} weight="semibold">{t(`experience.privacy.${key}Title`)}</T>
        <T size={15} color={colors.ink3} lh={1.7} style={{ marginTop: 10 }}>{t(`experience.privacy.${key}Body`)}</T>
      </View>)}
      <View style={styles.note}><T size={13} color={colors.navy} lh={1.5}>{t("experience.privacyNote")}</T></View>
    </ScrollView>
    <View style={[styles.footer, { paddingBottom: insets.bottom + 16 }]}><PrimaryButton label={t("common.continue")} onPress={close} /></View>
  </View>;
}
const styles = StyleSheet.create({ screen: { flex: 1, backgroundColor: colors.white }, top: { paddingHorizontal: 24, flexDirection: "row", alignItems: "center", justifyContent: "space-between" }, body: { padding: 26, paddingTop: 12, paddingBottom: 32 }, section: { marginTop: 32 }, note: { marginTop: 30, padding: 18, borderRadius: 20, backgroundColor: colors.primarySoft }, footer: { paddingHorizontal: 24, paddingTop: 16, borderTopWidth: 1, borderTopColor: colors.line } });
