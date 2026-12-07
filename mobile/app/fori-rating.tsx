import { useState } from "react";
import { Alert, ScrollView, StyleSheet, View } from "react-native";
import AsyncStorage from "@react-native-async-storage/async-storage";
import { LinearGradient } from "expo-linear-gradient";
import { useRouter } from "expo-router";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Fori } from "../src/components/fori/Fori";
import { RoundButton } from "../src/components/fori/experience";
import { T } from "../src/components/Text";
import { Tap } from "../src/components/Tap";
import { PrimaryButton } from "../src/components/ui";
import { colors } from "../src/theme";
import { t } from "../src/i18n";

export default function ForiRating() {
  const router = useRouter(); const insets = useSafeAreaInsets();
  const [score, setScore] = useState(3); const [saved, setSaved] = useState(false); const [saving, setSaving] = useState(false);
  const labels = ["ratingLow", "ratingFair", "ratingOkay", "ratingGood", "ratingGreat"];
  const close = () => router.canGoBack() ? router.back() : router.replace("/home");
  const save = async () => {
    if (saved) return close(); if (saving) return; setSaving(true);
    try { await AsyncStorage.setItem("fortis:fori-rating:v1", JSON.stringify({ score, savedAt: new Date().toISOString() })); setSaved(true); }
    catch { Alert.alert(t("common.unavailableTitle"), t("experience.ratingSaveError")); }
    finally { setSaving(false); }
  };
  return <LinearGradient colors={[colors.primaryFill, colors.primarySoft, colors.white]} style={[styles.screen, { paddingTop: insets.top + 16, paddingBottom: insets.bottom + 20 }]}>
    <View style={styles.top}><View /><RoundButton icon="close" label={t("common.close")} onPress={close} /></View>
    <ScrollView contentContainerStyle={styles.body}>
      <T size={12} color={colors.muted} tracking={0.12}>FORI · {t("experience.ratingEyebrow")}</T>
      <T size={35} align="center" weight="bold" tracking={-0.035} style={{ marginTop: 22 }} accessibilityRole="header">{t(saved ? "experience.ratingThanks" : "experience.ratingTitle")}</T>
      <View style={styles.character}><Fori pose={saved || score > 3 ? "cheer" : score < 3 ? "peek" : "wave"} size={190} accessibilityLabel={t(saved ? "fori.a11y.cheer" : "fori.a11y.wave")} /></View>
      <T size={25} weight="medium" align="center" accessibilityLiveRegion="polite">{t(saved ? "experience.ratingSaved" : `experience.${labels[score - 1]}`)}</T>
      {!saved ? <View style={styles.slider} accessible accessibilityRole="adjustable" accessibilityLabel={t("experience.ratingTitle")} accessibilityValue={{ min: 1, max: 5, now: score, text: t(`experience.${labels[score - 1]}`) }}
        accessibilityActions={[{ name: "increment" }, { name: "decrement" }]} onAccessibilityAction={e => setScore(s => Math.max(1, Math.min(5, s + (e.nativeEvent.actionName === "increment" ? 1 : -1))))}>
        <View style={styles.track} />
        {[1, 2, 3, 4, 5].map(value => <Tap key={value} onPress={() => setScore(value)} accessibilityRole="button" accessibilityLabel={t(`experience.${labels[value - 1]}`)} accessibilityState={{ selected: score === value }} style={[styles.tick, score === value && styles.selected]}><View style={[styles.dot, score === value && { backgroundColor: colors.primary }]} /></Tap>)}
      </View> : null}
      <T size={13} color={colors.muted} align="center" lh={1.5} style={{ marginTop: 22 }}>{t("experience.ratingLocal")}</T>
    </ScrollView>
    <PrimaryButton disabled={saving} label={t(saved ? "experience.done" : "experience.saveRating")} onPress={save} />
  </LinearGradient>;
}
const styles = StyleSheet.create({ screen: { flex: 1, paddingHorizontal: 24 }, top: { flexDirection: "row", justifyContent: "space-between" }, body: { flexGrow: 1, alignItems: "center", justifyContent: "center", paddingVertical: 24 }, character: { height: 270, justifyContent: "center" }, slider: { width: "100%", flexDirection: "row", alignItems: "center", justifyContent: "space-between", marginTop: 35, height: 64 }, track: { height: 5, backgroundColor: colors.primaryPale, position: "absolute", start: 20, end: 20, borderRadius: 3 }, tick: { width: 52, height: 52, borderRadius: 26, alignItems: "center", justifyContent: "center" }, selected: { backgroundColor: colors.white, borderWidth: 2, borderColor: colors.primary }, dot: { width: 8, height: 8, borderRadius: 4, backgroundColor: colors.primaryMuted } });
