// "Your privacy, explained." — the soft Fori style (pale blue, Fori in his glow), one card per topic.
// Reading this page grants nothing; each source asks for its own consent.
import { ScrollView, StyleSheet, View } from "react-native";
import { useRouter } from "expo-router";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { ForiGlow, SoftBackground, sheetTop, SoftButton, SoftCloseButton } from "../src/components/fori/experience";
import { Icon, type IconName } from "../src/components/Icon";
import { T } from "../src/components/Text";
import { colors } from "../src/theme";
import { t, useLanguage } from "../src/i18n";

const SECTIONS: readonly { key: "data" | "voice" | "control"; icon: IconName }[] = [
  { key: "data", icon: "file" },
  { key: "voice", icon: "mic" },
  { key: "control", icon: "shield" },
];

export default function Privacy() {
  useLanguage();
  const router = useRouter(); const insets = useSafeAreaInsets();
  const close = () => router.canGoBack() ? router.back() : router.replace("/home");
  return <View style={[styles.screen, { paddingTop: sheetTop(insets.top) }]}>
    <SoftBackground />
    <View style={styles.top}><SoftCloseButton onPress={close} /></View>
    <ScrollView contentContainerStyle={styles.body} showsVerticalScrollIndicator={false}>
      <T size={12} weight="semibold" color={colors.muted} tracking={0.14} align="center">{t("experience.privacyEyebrow")}</T>
      <T size={30} weight="semibold" lh={1.2} tracking={-0.02} align="center" style={{ marginTop: 12 }} accessibilityRole="header">{t("experience.privacyTitle")}</T>
      <View style={styles.character}><ForiGlow pose="peek" size={110} /></View>
      <T size={16} color={colors.ink3} lh={1.6} align="center">{t("experience.privacyIntro")}</T>
      {SECTIONS.map(({ key, icon }) => <View key={key} style={styles.section}>
        <View style={styles.sectionHead}>
          <View style={styles.sectionIcon}><Icon name={icon} size={18} color={colors.primary} /></View>
          <T size={17} weight="semibold" style={{ flex: 1 }}>{t(`experience.privacy.${key}Title`)}</T>
        </View>
        <T size={15} color={colors.ink3} lh={1.65} style={{ marginTop: 10 }}>{t(`experience.privacy.${key}Body`)}</T>
      </View>)}
      <View style={styles.note}><T size={13} color={colors.navy} lh={1.5}>{t("experience.privacyNote")}</T></View>
    </ScrollView>
    <View style={[styles.footer, { paddingBottom: insets.bottom + 16 }]}><SoftButton label={t("experience.done")} onPress={close} /></View>
  </View>;
}

const styles = StyleSheet.create({
  screen: { flex: 1 },
  top: { paddingHorizontal: 18, flexDirection: "row", justifyContent: "flex-end" },
  body: { paddingHorizontal: 20, paddingTop: 4, paddingBottom: 28, alignItems: "stretch" },
  character: { alignItems: "center", marginVertical: -6 },
  section: { marginTop: 16, padding: 18, borderRadius: 24, backgroundColor: "rgba(255,255,255,0.78)" },
  sectionHead: { flexDirection: "row", alignItems: "center", gap: 12 },
  sectionIcon: { width: 36, height: 36, borderRadius: 18, alignItems: "center", justifyContent: "center", backgroundColor: colors.primarySoft },
  note: { marginTop: 16, padding: 18, borderRadius: 20, backgroundColor: colors.primaryFill },
  footer: { paddingHorizontal: 18, paddingTop: 12 },
});
