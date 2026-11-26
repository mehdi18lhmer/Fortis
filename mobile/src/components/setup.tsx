// Shared pieces of the account-setup flow (Setup 1–5): the step bar, Fori's speech bubble, the faint
// zellige pattern behind the first screen, and the header that holds the back button and step bar.
import { memo, type ReactNode } from "react";
import { StyleSheet, View, useWindowDimensions, type StyleProp, type ViewStyle } from "react-native";
import Svg, { Path } from "react-native-svg";
import { t } from "../i18n";
import { colors, shadow } from "../theme";
import { T } from "./Text";
import { IconButton } from "./ui";

/** Number of steps in account setup: language, sign up, verify, interests, connect. */
export const SETUP_STEPS = 5;

/** Five short pills: blue = done or current, white = still to come. */
export function StepBar({ step, total = SETUP_STEPS }: { step: number; total?: number }) {
  return (
    <View
      style={styles.stepBar}
      accessible
      accessibilityRole="progressbar"
      accessibilityLabel={t("setup.step", { n: step, total })}
      accessibilityValue={{ min: 1, max: total, now: step }}
    >
      {Array.from({ length: total }, (_, i) => (
        <View key={i} style={[styles.stepPill, { backgroundColor: i < step ? colors.primary : colors.white }]} />
      ))}
    </View>
  );
}

/** Back button on the leading side, step bar centred. */
export function SetupHeader({ step, onBack, backLabel }: { step: number; onBack: () => void; backLabel?: string }) {
  return (
    <View style={styles.header}>
      <IconButton icon="arrowLeft" label={backLabel ?? t("common.back")} onPress={onBack} />
      <View style={styles.headerCenter} pointerEvents="none">
        <StepBar step={step} />
      </View>
    </View>
  );
}

/** Fori's speech bubble: white, rounded, with a sharp corner pointing back at Fori (bottom-leading). */
export function SpeechBubble({ children, style }: { children: ReactNode; style?: StyleProp<ViewStyle> }) {
  return (
    <View style={[styles.bubble, style]} accessibilityLiveRegion="polite">
      <T size={13} lh={1.4} color={colors.ink2}>
        {children}
      </T>
    </View>
  );
}

/* ───────────── zellige pattern ───────────── */

/** 48pt square grid of stars ~35pt wide (as in the design), so neighbours never touch. */
const TILE = 48;
const STAR_R = 17.5;
/** Four-point star with concave sides, centred on (cx, cy). */
function starPath(cx: number, cy: number, r: number): string {
  const k = r * 0.3; // control point: lower = deeper concave sides
  return (
    `M${cx} ${cy - r}` +
    ` Q${cx + k} ${cy - k} ${cx + r} ${cy}` +
    ` Q${cx + k} ${cy + k} ${cx} ${cy + r}` +
    ` Q${cx - k} ${cy + k} ${cx - r} ${cy}` +
    ` Q${cx - k} ${cy - k} ${cx} ${cy - r} Z`
  );
}

/**
 * Faint Moroccan zellige-style lattice of star outlines in the primary blue, fading out towards the bottom.
 * Decorative only — hidden from screen readers.
 */
export const ZelligePattern = memo(function ZelligePattern({ height = 380, opacity = 0.2 }: { height?: number; opacity?: number }) {
  const { width } = useWindowDimensions();
  const stars: { d: string; o: number }[] = [];
  for (let y = TILE / 2; y < height; y += TILE) {
    const fade = Math.max(0, 1 - y / height) ** 1.3;
    if (fade <= 0.02) continue;
    for (let x = TILE / 2; x < width + TILE / 2; x += TILE) {
      stars.push({ d: starPath(x, y, STAR_R), o: opacity * fade });
    }
  }
  return (
    <View style={[StyleSheet.absoluteFill, { height }]} pointerEvents="none" accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
      <Svg width={width} height={height}>
        {stars.map((s, i) => (
          <Path key={i} d={s.d} fill="none" stroke={colors.primary} strokeOpacity={s.o} strokeWidth={1.2} />
        ))}
      </Svg>
    </View>
  );
});

const styles = StyleSheet.create({
  stepBar: { flexDirection: "row", gap: 5 },
  stepPill: { width: 22, height: 6, borderRadius: 3 },
  header: { flexDirection: "row", alignItems: "center", minHeight: 44 },
  headerCenter: { position: "absolute", left: 0, right: 0, top: 0, bottom: 0, alignItems: "center", justifyContent: "center" },
  bubble: {
    flexShrink: 1,
    backgroundColor: colors.white,
    paddingHorizontal: 13,
    paddingVertical: 10,
    borderRadius: 16,
    borderBottomStartRadius: 4,
    boxShadow: shadow.soft,
  },
});
