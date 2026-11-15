import { Text as RNText, StyleSheet, type TextProps, type TextStyle } from "react-native";
import { colors, fonts, type FontWeight } from "../theme";

export interface TProps extends TextProps {
  size?: number;
  weight?: FontWeight;
  color?: string;
  /** Line height as a multiple of `size` (CSS `line-height: 1.5`). */
  lh?: number;
  /** Letter spacing in em (CSS `letter-spacing: -0.02em`). */
  tracking?: number;
  align?: TextStyle["textAlign"];
}

/** Inter text. One family per weight, so it renders identically on iOS and Android. */
export function T({ size = 14, weight = "regular", color = colors.ink, lh, tracking, align, style, ...rest }: TProps) {
  return (
    <RNText
      {...rest}
      style={[
        styles.base,
        {
          fontSize: size,
          fontFamily: fonts[weight],
          color,
          lineHeight: lh ? Math.round(size * lh) : undefined,
          letterSpacing: tracking ? size * tracking : undefined,
          textAlign: align,
        },
        style,
      ]}
    />
  );
}

const styles = StyleSheet.create({
  base: { includeFontPadding: false },
});
