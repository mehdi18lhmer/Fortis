// "How was your chat with Fori?" — one calm question, Fori in his glow, a 5-step slider you can drag or tap.
// The rating stays on this device (AsyncStorage); nothing is sent to Fortis.
import { useEffect, useRef, useState } from "react";
import { Alert, Animated, ScrollView, StyleSheet, View } from "react-native";
import AsyncStorage from "@react-native-async-storage/async-storage";
import { LinearGradient } from "expo-linear-gradient";
import { useRouter } from "expo-router";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { ForiGlow, SoftBackground, sheetTop, SoftButton, SoftCloseButton } from "../src/components/fori/experience";
import { RATING_STEPS as STEPS, stepAt } from "../src/components/fori/rating";
import { haptic } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { isRtlLanguage, t, useLanguage } from "../src/i18n";
import { colors } from "../src/theme";

const LABELS = ["ratingLow", "ratingFair", "ratingOkay", "ratingGood", "ratingGreat"] as const;
const THUMB = 58;

function RatingSlider({ score, onChange }: { score: number; onChange: (score: number) => void }) {
  const rtl = isRtlLanguage();
  const [width, setWidth] = useState(0);
  const pageX = useRef(0);
  // The pan handler is made once; it reads the newest values from here.
  const latest = useRef({ score, width, onChange, rtl });
  useEffect(() => { latest.current = { score, width, onChange, rtl }; }, [score, width, onChange, rtl]);

  const place = (x: number) => {
    const { width: w, score: current, onChange: change, rtl: r } = latest.current;
    const next = stepAt(x, w, r);
    if (next !== current) { haptic("selection"); change(next); }
  };

  const position = ((rtl ? STEPS - score : score - 1) / (STEPS - 1)) * width;
  const [left] = useState(() => new Animated.Value(0));
  // The glass grows a little while your finger is on it.
  const [press] = useState(() => new Animated.Value(1));
  const hold = (on: boolean) => Animated.spring(press, { toValue: on ? 1.14 : 1, useNativeDriver: true, speed: 30, bounciness: 8 }).start();
  const placed = useRef(false);
  useEffect(() => {
    if (width <= 0) return;
    // First layout: jump into place; later changes glide.
    if (!placed.current) { left.setValue(position); placed.current = true; return; }
    const spring = Animated.spring(left, { toValue: position, useNativeDriver: true, speed: 28, bounciness: 6 });
    spring.start();
    return () => spring.stop();
  }, [left, position, width]);

  return <View style={styles.sliderBox}>
    <View
      style={styles.slider}
      onLayout={e => setWidth(e.nativeEvent.layout.width - THUMB)}
      onStartShouldSetResponder={() => true}
      onMoveShouldSetResponder={() => true}
      onResponderTerminationRequest={() => false}
      onResponderGrant={e => {
        // Find the track's left edge from this touch (children ignore touches, so locationX is on the track).
        // Measuring on layout is wrong while the sheet is still sliding up.
        pageX.current = e.nativeEvent.pageX - e.nativeEvent.locationX + THUMB / 2;
        hold(true); place(e.nativeEvent.pageX - pageX.current);
      }}
      onResponderMove={e => place(e.nativeEvent.pageX - pageX.current)}
      onResponderRelease={() => hold(false)}
      onResponderTerminate={() => hold(false)}
      accessible accessibilityRole="adjustable" accessibilityLabel={t("experience.ratingTitle")}
      accessibilityValue={{ min: 1, max: STEPS, now: score, text: t(`experience.${LABELS[score - 1]}`) }}
      accessibilityActions={[{ name: "increment" }, { name: "decrement" }]}
      onAccessibilityAction={e => onChange(Math.max(1, Math.min(STEPS, score + (e.nativeEvent.actionName === "increment" ? 1 : -1))))}
    >
      <View style={styles.track} pointerEvents="none" />
      <View style={styles.ticks} pointerEvents="none">
        {LABELS.map(key => <View key={key} style={styles.tick} />)}
      </View>
      {width > 0 ? <Animated.View pointerEvents="none" style={[styles.thumb, { transform: [{ translateX: left }, { scale: press }] }]}>
        {/* A glass pill: a cool rim that is darker on one side, a clear middle that shows the track, a white shine on top. */}
        <LinearGradient colors={["#8C9CC4", "#FFFFFF", "#D3DCF0"]} locations={[0, 0.55, 1]} start={{ x: 0, y: 0.5 }} end={{ x: 1, y: 0.5 }} style={styles.thumbRim}>
          <LinearGradient colors={["rgba(255,255,255,0.78)", "rgba(236,242,255,0.42)"]} style={styles.thumbGlass}>
            <View style={styles.thumbShine} />
          </LinearGradient>
        </LinearGradient>
      </Animated.View> : null}
    </View>
    <View style={styles.ends}>
      <T size={11} weight="medium" tracking={0.08} color={colors.muted}>{t("experience.ratingLow").toUpperCase()}</T>
      <T size={11} weight="medium" tracking={0.08} color={colors.muted}>{t("experience.ratingGreat").toUpperCase()}</T>
    </View>
  </View>;
}

export default function ForiRating() {
  useLanguage();
  const router = useRouter(); const insets = useSafeAreaInsets();
  const [score, setScore] = useState(3); const [saved, setSaved] = useState(false); const [saving, setSaving] = useState(false);
  const close = () => router.canGoBack() ? router.back() : router.replace("/home");
  const save = async () => {
    if (saved) return close();
    if (saving) return;
    setSaving(true);
    try {
      await AsyncStorage.setItem("fortis:fori-rating:v1", JSON.stringify({ score, savedAt: new Date().toISOString() }));
      haptic("success");
      setSaved(true);
    } catch { Alert.alert(t("common.unavailableTitle"), t("experience.ratingSaveError")); }
    finally { setSaving(false); }
  };
  const pose = saved || score > 3 ? "cheer" : score < 3 ? "peek" : "wave";
  // Fori gives a small hop each time his face changes.
  const [hop] = useState(() => new Animated.Value(1));
  useEffect(() => {
    hop.setValue(0.9);
    const a = Animated.spring(hop, { toValue: 1, useNativeDriver: true, speed: 14, bounciness: 12 });
    a.start();
    return () => a.stop();
  }, [hop, pose]);
  return <View style={[styles.screen, { paddingTop: sheetTop(insets.top), paddingBottom: insets.bottom + 16 }]}>
    <SoftBackground />
    <View style={styles.top}><SoftCloseButton onPress={close} /></View>
    <ScrollView contentContainerStyle={styles.body} showsVerticalScrollIndicator={false}>
      <T size={12} weight="semibold" color={colors.muted} tracking={0.14}>{t("experience.ratingEyebrow")}</T>
      <T size={30} align="center" weight="semibold" lh={1.2} tracking={-0.02} style={{ marginTop: 12 }} accessibilityRole="header">
        {t(saved ? "experience.ratingThanks" : "experience.ratingTitle")}
      </T>
      <Animated.View style={[styles.character, { transform: [{ scale: hop }] }]}><ForiGlow pose={pose} size={150} float label={t(`fori.a11y.${pose}`)} /></Animated.View>
      <T size={26} weight="medium" align="center" tracking={-0.02} accessibilityLiveRegion="polite">
        {t(saved ? "experience.ratingSaved" : `experience.${LABELS[score - 1]}`)}
      </T>
      {!saved ? <RatingSlider score={score} onChange={setScore} /> : null}
      <T size={13} color={colors.muted} align="center" lh={1.5} style={{ marginTop: 20 }}>{t("experience.ratingLocal")}</T>
    </ScrollView>
    <SoftButton disabled={saving} label={t(saved ? "experience.done" : "experience.saveRating")} onPress={save} />
  </View>;
}

const styles = StyleSheet.create({
  screen: { flex: 1, paddingHorizontal: 18 },
  top: { flexDirection: "row", justifyContent: "flex-end" },
  body: { flexGrow: 1, alignItems: "center", justifyContent: "center", paddingVertical: 16 },
  character: { marginVertical: 4 },
  sliderBox: { width: "100%", marginTop: 34 },
  slider: { height: THUMB, justifyContent: "center" },
  track: { position: "absolute", start: 0, end: 0, height: 6, borderRadius: 3, backgroundColor: "#D6DFF1" },
  ticks: { position: "absolute", start: THUMB / 2, end: THUMB / 2, flexDirection: "row", justifyContent: "space-between", top: THUMB / 2 + 10 },
  tick: { width: 3, height: 3, borderRadius: 2, backgroundColor: "#9AA8C2" },
  thumb: { position: "absolute", left: 0, width: THUMB, height: 36, borderRadius: 18, boxShadow: "0px 6px 16px rgba(31, 63, 122, 0.22)" },
  thumbRim: { flex: 1, borderRadius: 18, padding: 1.5 },
  thumbGlass: { flex: 1, borderRadius: 17, overflow: "hidden" },
  thumbShine: { position: "absolute", top: 3, left: 10, right: 10, height: 5, borderRadius: 3, backgroundColor: "rgba(255,255,255,0.9)" },
  ends: { flexDirection: "row", justifyContent: "space-between", marginTop: 8 },
});
