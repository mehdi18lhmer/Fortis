// Fori test screen (development builds only): switch between all 8 poses, compare 3D with the SVG
// fallback, and try the sizes used in the app. Open with exp://<host>/--/dev/fori.
import { Redirect, useRouter } from "expo-router";
import { useState } from "react";
import { ScrollView, StyleSheet, useWindowDimensions, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Fori, FORI_POSES, type ForiPose } from "../../src/components/fori/Fori";
import { ForiSvg } from "../../src/components/fori/ForiSvg";
import { Tap } from "../../src/components/Tap";
import { T } from "../../src/components/Text";
import { IconButton, ScreenHeader, SkyBackground } from "../../src/components/ui";
import { t } from "../../src/i18n";
import { colors, PAGE_X, shadow } from "../../src/theme";

const SIZES = [64, 104, 120, 170] as const;

function Segmented<K extends string | number>({ options, value, onChange }: { options: { key: K; label: string }[]; value: K; onChange: (k: K) => void }) {
  return (
    <View style={styles.segmented} accessibilityRole="tablist">
      {options.map((o) => {
        const on = o.key === value;
        return (
          <Tap
            key={String(o.key)}
            onPress={() => onChange(o.key)}
            haptics="selection"
            pressScale={0.95}
            style={[styles.segment, on && styles.segmentOn]}
            accessibilityRole="tab"
            accessibilityState={{ selected: on }}
            accessibilityLabel={o.label}
          >
            <T size={13} weight="semibold" color={on ? colors.white : colors.ink2}>{o.label}</T>
          </Tap>
        );
      })}
    </View>
  );
}

export default function ForiTest() {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const { width } = useWindowDimensions();
  // Four pose buttons per row.
  const buttonWidth = Math.floor((width - PAGE_X * 2 - 10 * 3) / 4);
  const [pose, setPose] = useState<ForiPose>("wave");
  const [flat, setFlat] = useState(false);
  const [size, setSize] = useState<(typeof SIZES)[number]>(170);

  if (!__DEV__) return <Redirect href="/" />;

  return (
    <View style={styles.screen}>
      <SkyBackground />
      <ScrollView contentContainerStyle={[styles.content, { paddingTop: insets.top + 12, paddingBottom: insets.bottom + 24 }]}>
        <ScreenHeader
          title={t("fori.dev.title")}
          left={<IconButton icon="arrowLeft" label={t("common.back")} onPress={() => (router.canGoBack() ? router.back() : router.replace("/"))} />}
        />

        <View style={styles.stage}>
          <Fori pose={pose} size={size} flat={flat} accessibilityLabel={t(`fori.a11y.${pose}`)} />
        </View>
        <T size={15} weight="semibold" align="center">{t(`fori.pose.${pose}`)}</T>

        <View style={styles.controls}>
          <Segmented options={[{ key: "3d", label: t("fori.dev.render3d") }, { key: "flat", label: t("fori.dev.renderFlat") }]} value={flat ? "flat" : "3d"} onChange={(k) => setFlat(k === "flat")} />
          <Segmented options={SIZES.map((s) => ({ key: s, label: `${s}` }))} value={size} onChange={setSize} />
        </View>

        <View style={styles.grid}>
          {FORI_POSES.map((p) => {
            const on = p === pose;
            return (
              <Tap
                key={p}
                onPress={() => setPose(p)}
                haptics="selection"
                pressScale={0.95}
                style={[styles.poseButton, { width: buttonWidth }, on && styles.poseButtonOn]}
                accessibilityRole="button"
                accessibilityState={{ selected: on }}
                accessibilityLabel={t(`fori.pose.${p}`)}
              >
                <ForiSvg pose={p} size={52} />
                <T size={12} weight="semibold" color={on ? colors.primary : colors.ink2}>{t(`fori.pose.${p}`)}</T>
              </Tap>
            );
          })}
        </View>

        <T size={12} lh={1.45} color={colors.muted} align="center">{t("fori.dev.note")}</T>
      </ScrollView>
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.canvas },
  content: { paddingHorizontal: PAGE_X, gap: 14 },
  stage: { height: 300, alignItems: "center", justifyContent: "center" },
  controls: { flexDirection: "row", justifyContent: "center", gap: 10, flexWrap: "wrap" },
  segmented: { flexDirection: "row", padding: 3, borderRadius: 14, backgroundColor: colors.white, boxShadow: shadow.card },
  segment: { minWidth: 52, height: 38, paddingHorizontal: 12, borderRadius: 11, alignItems: "center", justifyContent: "center" },
  segmentOn: { backgroundColor: colors.primary },
  grid: { flexDirection: "row", flexWrap: "wrap", gap: 10 },
  poseButton: {
    minHeight: 88,
    paddingVertical: 8,
    borderRadius: 18,
    alignItems: "center",
    justifyContent: "center",
    gap: 2,
    backgroundColor: colors.white,
    borderWidth: 1.5,
    borderColor: colors.line,
  },
  poseButtonOn: { borderColor: colors.primary, backgroundColor: colors.primarySoft },
});
