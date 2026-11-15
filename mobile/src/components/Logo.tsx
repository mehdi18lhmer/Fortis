// Official Fortis logo, same artwork as the website (frontend/web/components/site/FortisMark.tsx + Logo.tsx):
// the "F" mark (navy stem with a leaf-shaped top bar, blue leaf in the middle) and the "Fortıs" wordmark
// with the brand-blue dot on the i.
import { StyleSheet, View, type StyleProp, type ViewStyle } from "react-native";
import Svg, { Path } from "react-native-svg";
import { colors } from "../theme";
import { T } from "./Text";

/** The "F" mark alone. Its aspect ratio is 100:120, so `size` is the height. */
export function FortisMark({ size = 28, stem = colors.brandNavy, leaf = colors.brandBlue }: { size?: number; stem?: string; leaf?: string }) {
  return (
    <Svg width={(size * 100) / 120} height={size} viewBox="0 0 100 120" accessible={false}>
      <Path d="M0 120V30C0 13.4 13.4 0 30 0h70c0 21-15.5 36-36 36H33v84z" fill={stem} />
      <Path d="M33 54h64c0 20-14 34-34 34H33z" fill={leaf} />
    </Svg>
  );
}

/** "Fortıs" with the brand-blue dot on the i. `size` is the font size. The brand name never mirrors, even in Arabic. */
export function Wordmark({ size = 22, color = colors.brandNavy }: { size?: number; color?: string }) {
  const dot = size * 0.18;
  return (
    <View style={styles.word}>
      <T size={size} weight="bold" color={color} tracking={-0.02}>Fort</T>
      <View>
        <T size={size} weight="bold" color={color}>ı</T>
        <View style={[styles.dot, { width: dot, height: dot, borderRadius: dot / 2, top: size * 0.19, marginLeft: -dot * 0.4 }]} />
      </View>
      <T size={size} weight="bold" color={color} tracking={-0.02}>s</T>
    </View>
  );
}

/**
 * Mark + wordmark. `size` is the wordmark font size; the mark scales with it the way the website does
 * (25px text, 27px mark). Pass `color` for dark backgrounds (e.g. white).
 */
export function Logo({ size = 22, color = colors.brandNavy, style }: { size?: number; color?: string; style?: StyleProp<ViewStyle> }) {
  return (
    <View style={[styles.row, { gap: size * 0.36 }, style]} accessible accessibilityRole="image" accessibilityLabel="Fortis">
      <FortisMark size={size * 1.08} stem={color} />
      <Wordmark size={size} color={color} />
    </View>
  );
}

const styles = StyleSheet.create({
  row: { flexDirection: "row", alignItems: "center", direction: "ltr" },
  word: { flexDirection: "row", alignItems: "flex-end", direction: "ltr" },
  dot: { position: "absolute", left: "50%", backgroundColor: colors.brandBlue },
});
