// Building blocks shared by every screen. Values mirror the design's inline styles.
import { LinearGradient } from "expo-linear-gradient";
import type { ReactNode } from "react";
import { ScrollView, StyleSheet, Switch, View, type StyleProp, type ViewStyle } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import Svg, { Path } from "react-native-svg";
import { colors, gradients, PAGE_X, radius, shadow } from "../theme";
import type { BrandPath } from "../features/subscriptions/brandLogos";
import { Icon, type IconName } from "./Icon";
import { Tap, type HapticKind } from "./Tap";
import { T } from "./Text";

/* ───────────── Surfaces ───────────── */

export function Card({ children, style, padding = 16 }: { children: ReactNode; style?: StyleProp<ViewStyle>; padding?: number }) {
  return <View style={[styles.card, { padding }, style]}>{children}</View>;
}

/** Soft blue sky that fades into the canvas behind the top of inner screens. */
export function SkyBackground({ height = 300 }: { height?: number }) {
  return (
    <LinearGradient
      pointerEvents="none"
      colors={gradients.sky.colors}
      locations={gradients.sky.locations}
      style={[StyleSheet.absoluteFill, { height, bottom: undefined }]}
    />
  );
}

/**
 * Fades the sky colour in behind the status bar so scrolled content never
 * collides with the clock. `rgb` is "r,g,b" of the sky's top colour.
 */
export function TopScrim({ rgb = "141,190,255" }: { rgb?: string }) {
  const insets = useSafeAreaInsets();
  return (
    <LinearGradient
      pointerEvents="none"
      colors={[`rgba(${rgb},0.97)`, `rgba(${rgb},0.85)`, `rgba(${rgb},0)`]}
      locations={[0, 0.6, 1]}
      style={[StyleSheet.absoluteFill, { bottom: undefined, height: insets.top + 16 }]}
    />
  );
}

/* ───────────── Text-ish pieces ───────────── */

type TagTone = "dark" | "primary" | "soft" | "muted";

const TAG_TONES: Record<TagTone, { bg: string; fg: string }> = {
  dark: { bg: colors.ink, fg: colors.white },
  primary: { bg: colors.primary, fg: colors.white },
  soft: { bg: colors.primarySoft, fg: colors.primaryPressed },
  muted: { bg: colors.chipMuted, fg: colors.ink3 },
};

export function Tag({ label, tone = "dark", icon, large }: { label: string; tone?: TagTone; icon?: IconName; large?: boolean }) {
  const { bg, fg } = TAG_TONES[tone];
  return (
    <View style={[styles.tag, { backgroundColor: bg }, large && styles.tagLarge]}>
      {icon ? <Icon name={icon} size={14} color={fg} strokeWidth={icon === "check" ? 2.6 : 2} /> : null}
      <T size={large ? 13 : 12} weight="medium" color={fg}>
        {label}
      </T>
    </View>
  );
}

/** Small status pill used in settings rows ("On", "Connected", "Soon"). */
export function StatusPill({ label, on }: { label: string; on: boolean }) {
  return (
    <View style={[styles.statusPill, { backgroundColor: on ? colors.primarySoft : colors.chipMuted }]}>
      <T size={12} weight="semibold" color={on ? colors.primaryPressed : colors.ink3}>
        {label}
      </T>
    </View>
  );
}

/** Rounded square with a merchant's initial. */
/** A merchant tile: the brand logo when there is one, otherwise its letter(s). Spread a `tileFor()` result into it. */
export function LetterTile({ letter, bg, fg = colors.white, logo, logoPaths, logoViewBox, gradient, size = 44, radius: r = 14, fontSize = 17, style }: {
  letter: string;
  bg: string;
  fg?: string;
  logo?: string;
  logoPaths?: readonly BrandPath[];
  logoViewBox?: string;
  gradient?: readonly [string, string];
  size?: number;
  radius?: number;
  fontSize?: number;
  style?: StyleProp<ViewStyle>;
}) {
  const box: ViewStyle = { width: size, height: size, borderRadius: r, alignItems: "center", justifyContent: "center", overflow: "hidden" };
  // White tiles need an edge to stand out on white cards.
  const edge = bg.toUpperCase() === "#FFFFFF" ? { borderWidth: 1, borderColor: colors.line } : null;
  const mark = logo || logoPaths ? (
    <Svg width={size * 0.62} height={size * 0.62} viewBox={logoViewBox ?? "0 0 24 24"}>
      {logoPaths ? logoPaths.map((part, index) => <Path key={index} d={part.d} fill={part.fill} />) : <Path d={logo} fill={fg} />}
    </Svg>
  ) : (
    <T size={letter.length > 1 ? fontSize * 0.9 : fontSize} weight="bold" color={fg} tracking={letter.length > 1 ? -0.02 : undefined}>
      {letter}
    </T>
  );
  // The outer view carries the caller's style (position, shadow); the gradient inside clips to the rounded shape.
  return gradient ? (
    <View style={[{ width: size, height: size, borderRadius: r }, style]}>
      <LinearGradient colors={gradient} start={{ x: 0, y: 0 }} end={{ x: 1, y: 1 }} style={box}>
        {mark}
      </LinearGradient>
    </View>
  ) : (
    <View style={[box, { backgroundColor: bg }, edge, style]}>{mark}</View>
  );
}

/* ───────────── Buttons ───────────── */

export function PrimaryButton({ label, onPress, icon, disabled, style, size = "lg", haptics = "medium", accessibilityHint }: {
  label: string;
  onPress: () => void;
  icon?: IconName;
  disabled?: boolean;
  style?: StyleProp<ViewStyle>;
  size?: "lg" | "md";
  haptics?: HapticKind;
  accessibilityHint?: string;
}) {
  return (
    <Tap onPress={onPress} disabled={disabled} haptics={haptics} style={[styles.primaryButton, size === "md" && { height: 48 }, style]} accessibilityLabel={label} accessibilityHint={accessibilityHint}>
      <T size={16} weight="semibold" color={colors.white} numberOfLines={1}>
        {label}
      </T>
      {icon ? <Icon name={icon} size={18} color={colors.white} /> : null}
    </Tap>
  );
}

/** `logo` (e.g. a brand mark) replaces the line icon when given. */
export function SecondaryButton({ label, onPress, style, icon, logo, disabled }: { label: string; onPress: () => void; style?: StyleProp<ViewStyle>; icon?: IconName; logo?: ReactNode; disabled?: boolean }) {
  return (
    <Tap onPress={onPress} disabled={disabled} style={[styles.secondaryButton, style]} accessibilityLabel={label}>
      {logo ?? (icon ? <Icon name={icon} size={18} color={colors.ink} /> : null)}
      <T size={15} weight="semibold" numberOfLines={1}>
        {label}
      </T>
    </Tap>
  );
}

export function LinkButton({ label, onPress, color = colors.primary }: { label: string; onPress: () => void; color?: string }) {
  return (
    <Tap onPress={onPress} haptics="selection" style={styles.linkButton} accessibilityRole="link" accessibilityLabel={label}>
      <T size={14} weight="medium" color={color}>
        {label}
      </T>
    </Tap>
  );
}

/** 40pt action inside a row ("Copy", "Connect", "Choose"). */
export function SmallButton({ label, onPress, variant = "primary", icon, compact, disabled }: {
  label: string;
  onPress: () => void;
  variant?: "primary" | "outline";
  icon?: IconName;
  compact?: boolean;
  disabled?: boolean;
}) {
  const primary = variant === "primary";
  return (
    <Tap
      onPress={onPress}
      disabled={disabled}
      haptics="selection"
      style={[styles.smallButton, compact && { height: 36, paddingHorizontal: 12 }, primary ? styles.smallPrimary : styles.smallOutline]}
      accessibilityLabel={label}
    >
      {icon ? <Icon name={icon} size={14} color={primary ? colors.white : colors.ink} strokeWidth={icon === "check" ? 2.6 : 2} /> : null}
      <T size={13} weight="semibold" color={primary ? colors.white : colors.ink}>
        {label}
      </T>
    </Tap>
  );
}

/** 44pt round icon button. `glass` sits on the dark Home sky. */
export function IconButton({ icon, onPress, label, variant = "white", badge }: {
  icon: IconName;
  onPress: () => void;
  label: string;
  variant?: "white" | "glass";
  /** Unread dot colour, if any. */
  badge?: string;
}) {
  const glass = variant === "glass";
  return (
    <Tap onPress={onPress} pressScale={0.92} style={[styles.iconButton, glass ? styles.iconGlass : styles.iconWhite]} accessibilityLabel={label}>
      <Icon name={icon} size={20} color={glass ? colors.white : colors.ink} />
      {badge ? <View style={[styles.badge, { backgroundColor: badge }, !glass && styles.badgeRing]} /> : null}
    </Tap>
  );
}

export function Toggle({ value, onValueChange, label, disabled }: { value: boolean; onValueChange: (v: boolean) => void; label: string; disabled?: boolean }) {
  return (
    <Switch
      value={value}
      onValueChange={onValueChange}
      disabled={disabled}
      accessibilityLabel={label}
      trackColor={{ false: colors.border, true: colors.primary }}
      thumbColor={colors.white}
      ios_backgroundColor={colors.border}
    />
  );
}

/* ───────────── Layout ───────────── */

/** Back / title / action row at the top of inner screens. */
export function ScreenHeader({ title, left, right, titleIcon }: { title: string; left?: ReactNode; right?: ReactNode; titleIcon?: IconName }) {
  return (
    <View style={styles.header}>
      <View style={styles.headerSide}>{left}</View>
      <View style={styles.headerTitle} accessibilityRole="header">
        {titleIcon ? <Icon name={titleIcon} size={18} color={colors.primary} /> : null}
        <T size={16} weight="semibold" numberOfLines={1}>
          {title}
        </T>
      </View>
      <View style={[styles.headerSide, { alignItems: "flex-end" }]}>{right}</View>
    </View>
  );
}

/** Horizontally scrolling single-select chips. */
export function FilterChips<K extends string>({ options, value, onChange }: { options: { key: K; label: string }[]; value: K; onChange: (key: K) => void }) {
  return (
    <ScrollView
      horizontal
      showsHorizontalScrollIndicator={false}
      contentContainerStyle={styles.chips}
      style={styles.chipsScroll}
      accessibilityRole="tablist"
    >
      {options.map((option) => {
        const selected = option.key === value;
        return (
          <Tap
            key={option.key}
            haptics="selection"
            pressScale={0.95}
            onPress={() => onChange(option.key)}
            accessibilityRole="tab"
            accessibilityState={{ selected }}
            accessibilityLabel={option.label}
            style={[styles.chip, selected ? styles.chipOn : styles.chipOff]}
          >
            <T size={13} weight="medium" color={selected ? colors.white : colors.ink2}>
              {option.label}
            </T>
          </Tap>
        );
      })}
    </ScrollView>
  );
}

export function SectionHeader({ title, action }: { title: string; action?: ReactNode }) {
  return (
    <View style={styles.sectionHeader}>
      <T size={17} weight="semibold" accessibilityRole="header">
        {title}
      </T>
      {action}
    </View>
  );
}

/** Pinned bottom actions with the design's fade behind them. */
export function BottomBar({ children }: { children: ReactNode }) {
  const insets = useSafeAreaInsets();
  return (
    <View pointerEvents="box-none" style={styles.bottomBar}>
      <LinearGradient
        pointerEvents="none"
        colors={gradients.bottomFade.colors}
        locations={gradients.bottomFade.locations}
        style={[StyleSheet.absoluteFill, { top: undefined, height: 130 + insets.bottom }]}
      />
      <View style={[styles.bottomBarRow, { paddingBottom: Math.max(insets.bottom, 16) + 12 }]}>{children}</View>
    </View>
  );
}

/** Space to leave under scroll content so the BottomBar never covers it. */
export const BOTTOM_BAR_SPACE = 120;

export function EmptyState({ icon, title, body, action }: { icon: IconName; title: string; body?: string; action?: ReactNode }) {
  return (
    <View style={styles.empty}>
      <View style={styles.emptyIcon}>
        <Icon name={icon} size={22} color={colors.primary} />
      </View>
      <T size={15} weight="semibold" align="center">
        {title}
      </T>
      {body ? (
        <T size={13} color={colors.muted} lh={1.45} align="center">
          {body}
        </T>
      ) : null}
      {action}
    </View>
  );
}

export function Divider() {
  return <View style={styles.divider} />;
}

const styles = StyleSheet.create({
  card: {
    backgroundColor: colors.white,
    borderRadius: radius.card,
    borderWidth: 1,
    borderColor: colors.line,
    boxShadow: shadow.card,
  },
  tag: { flexDirection: "row", alignItems: "center", alignSelf: "flex-start", gap: 5, height: 28, paddingHorizontal: 11, borderRadius: radius.sm },
  tagLarge: { height: 34, paddingHorizontal: 14 },
  statusPill: { paddingHorizontal: 10, paddingVertical: 5, borderRadius: radius.sm },
  primaryButton: { height: 54, borderRadius: 27, backgroundColor: colors.primary, flexDirection: "row", alignItems: "center", justifyContent: "center", gap: 8, paddingHorizontal: 20 },
  secondaryButton: {
    height: 54,
    borderRadius: 27,
    backgroundColor: colors.white,
    borderWidth: 1,
    borderColor: colors.border,
    flexDirection: "row",
    alignItems: "center",
    justifyContent: "center",
    gap: 8,
    paddingHorizontal: 16,
  },
  linkButton: { height: 44, alignItems: "center", justifyContent: "center", paddingHorizontal: 12 },
  smallButton: { height: 40, paddingHorizontal: 16, borderRadius: radius.md, flexDirection: "row", alignItems: "center", gap: 6 },
  smallPrimary: { backgroundColor: colors.primary },
  smallOutline: { backgroundColor: colors.white, borderWidth: 1, borderColor: colors.border, paddingHorizontal: 14 },
  iconButton: { width: 44, height: 44, borderRadius: 22, alignItems: "center", justifyContent: "center" },
  iconWhite: { backgroundColor: colors.white, boxShadow: shadow.raised },
  iconGlass: { backgroundColor: "rgba(255,255,255,0.18)", borderWidth: 1, borderColor: "rgba(255,255,255,0.35)" },
  badge: { position: "absolute", top: 10, right: 11, width: 8, height: 8, borderRadius: 4 },
  badgeRing: { width: 12, height: 12, borderRadius: 6, top: 8, right: 9, borderWidth: 2, borderColor: colors.white },
  header: { flexDirection: "row", alignItems: "center", gap: 12, minHeight: 44 },
  headerSide: { width: 44 },
  headerTitle: { flex: 1, flexDirection: "row", alignItems: "center", justifyContent: "center", gap: 6 },
  chipsScroll: { marginHorizontal: -PAGE_X, flexGrow: 0 },
  chips: { gap: 8, paddingHorizontal: PAGE_X },
  chip: { height: 36, paddingHorizontal: 14, borderRadius: radius.md, justifyContent: "center" },
  chipOn: { backgroundColor: colors.primary },
  chipOff: { backgroundColor: colors.white, borderWidth: 1, borderColor: colors.border },
  sectionHeader: { flexDirection: "row", alignItems: "center", justifyContent: "space-between" },
  bottomBar: { position: "absolute", left: 0, right: 0, bottom: 0 },
  bottomBarRow: { flexDirection: "row", gap: 10, paddingHorizontal: PAGE_X },
  empty: { alignItems: "center", gap: 6, paddingVertical: 28, paddingHorizontal: 24 },
  emptyIcon: { width: 48, height: 48, borderRadius: 24, backgroundColor: colors.primarySoft, alignItems: "center", justifyContent: "center", marginBottom: 6 },
  divider: { height: 1, backgroundColor: colors.line },
});
