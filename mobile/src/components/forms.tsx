// Building blocks for the account-setup screens (design screens 12–15): a scrolling form layout whose
// footer buttons stay above the keyboard, labelled text fields, the consent checkbox, and the icon tiles.
import { LinearGradient } from "expo-linear-gradient";
import { forwardRef, type ReactNode } from "react";
import { KeyboardAvoidingView, Platform, ScrollView, StyleSheet, TextInput, View, type StyleProp, type TextInputInstance, type TextInputProps, type ViewStyle } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { useTextDirection } from "../i18n";
import { colors, fonts, gradients, PAGE_X, shadow } from "../theme";
import { Icon, type IconName } from "./Icon";
import { Tap } from "./Tap";
import { T } from "./Text";
import { SkyBackground, TopScrim } from "./ui";

/**
 * Sky background, scrolling content, and a footer that sits at the bottom of the screen and rides up
 * with the keyboard. Content and footer are in normal flow, so nothing ends up hidden behind the keyboard.
 */
export function FormScreen({ children, footer, contentStyle, decoration }: {
  children: ReactNode;
  footer?: ReactNode;
  contentStyle?: StyleProp<ViewStyle>;
  /** Drawn over the sky, behind the content (e.g. the zellige pattern). */
  decoration?: ReactNode;
}) {
  const insets = useSafeAreaInsets();
  return (
    <View style={styles.screen}>
      <SkyBackground />
      {decoration}
      <KeyboardAvoidingView style={{ flex: 1 }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
        <ScrollView
          style={{ flex: 1 }}
          contentContainerStyle={[styles.content, { paddingTop: insets.top + 12 }, contentStyle]}
          keyboardShouldPersistTaps="handled"
          keyboardDismissMode="interactive"
          showsVerticalScrollIndicator={false}
        >
          {children}
        </ScrollView>
        {footer ? <View style={[styles.footer, { paddingBottom: Math.max(insets.bottom, 16) + 4 }]}>{footer}</View> : null}
      </KeyboardAvoidingView>
      <TopScrim />
    </View>
  );
}

/** Label above a control, with an error line under it when `error` is set. */
export function Field({ label, error, children }: { label: string; error?: string; children: ReactNode }) {
  return (
    <View style={styles.field}>
      <T size={13} weight="semibold" color={colors.ink2}>{label}</T>
      {children}
      {error ? (
        <T size={12} color={colors.danger} accessibilityLiveRegion="polite">
          {error}
        </T>
      ) : null}
    </View>
  );
}

interface TextFieldProps extends TextInputProps {
  invalid?: boolean;
  /** Control drawn inside the field on the trailing side (e.g. the show-password eye). */
  accessory?: ReactNode;
}

/** 50pt white input from the design. */
export const TextField = forwardRef<TextInputInstance, TextFieldProps>(function TextField({ invalid, accessory, style, ...rest }, ref) {
  const textDirection = useTextDirection();
  const latinInput = rest.secureTextEntry || rest.keyboardType === "email-address" || rest.keyboardType === "url"
    || rest.keyboardType === "number-pad" || rest.keyboardType === "decimal-pad" || rest.keyboardType === "numeric";
  return (
    <View style={[styles.input, invalid && styles.inputInvalid]}>
      <TextInput ref={ref} placeholderTextColor={colors.muted} style={[styles.inputText, latinInput ? { textAlign: "left", writingDirection: "ltr" } : textDirection, style]} {...rest} />
      {accessory}
    </View>
  );
});

/** The consent checkbox. Unchecked by default — consent must be an explicit choice (ARCHITECTURE.md §13). */
export function Checkbox({ checked, onChange, label, invalid }: { checked: boolean; onChange: (next: boolean) => void; label: string; invalid?: boolean }) {
  return (
    <Tap
      onPress={() => onChange(!checked)}
      haptics="selection"
      pressScale={0.98}
      style={styles.checkRow}
      accessibilityRole="checkbox"
      accessibilityState={{ checked }}
      accessibilityLabel={label}
    >
      <View style={[styles.checkBox, checked ? styles.checkOn : invalid ? styles.checkInvalid : styles.checkOff]}>
        {checked ? <Icon name="check" size={14} color={colors.white} strokeWidth={3} /> : null}
      </View>
      <T size={13} color={colors.ink2} style={{ flex: 1 }}>{label}</T>
    </Tap>
  );
}

/** Blue gradient tile with a white icon (the shield in the design). */
export function BrandTile({ icon = "shield", size = 52, radius = 14, iconSize = 24 }: { icon?: IconName; size?: number; radius?: number; iconSize?: number }) {
  return (
    <LinearGradient colors={gradients.primary} start={{ x: 0, y: 0 }} end={{ x: 1, y: 1 }} style={[styles.tile, { width: size, height: size, borderRadius: radius, boxShadow: shadow.primary }]}>
      <Icon name={icon} size={iconSize} color={colors.white} strokeWidth={2.2} />
    </LinearGradient>
  );
}

/** White (or soft-blue) tile with a blue icon. */
/** `logo` (e.g. a brand mark) replaces the line icon when given. */
export function IconTile({ icon, logo, size = 60, radius = 18, iconSize = 24, soft }: { icon: IconName; logo?: ReactNode; size?: number; radius?: number; iconSize?: number; soft?: boolean }) {
  return (
    <View style={[styles.tile, { width: size, height: size, borderRadius: radius }, soft ? styles.tileSoft : styles.tileWhite]}>
      {logo ?? <Icon name={icon} size={iconSize} color={colors.primary} />}
    </View>
  );
}

/** Thin rule with a centred word ("or"). */
export function OrDivider({ label }: { label: string }) {
  return (
    <View style={styles.or} accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
      <View style={styles.orLine} />
      <T size={12} color={colors.muted}>{label}</T>
      <View style={styles.orLine} />
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.canvas },
  content: { flexGrow: 1, paddingHorizontal: PAGE_X, paddingBottom: 16 },
  footer: { paddingHorizontal: PAGE_X, paddingTop: 10, gap: 4 },
  field: { gap: 8 },
  input: {
    flexDirection: "row",
    alignItems: "center",
    height: 50,
    borderRadius: 16,
    paddingLeft: 16,
    paddingRight: 6,
    backgroundColor: colors.white,
    borderWidth: 1,
    borderColor: colors.line,
    boxShadow: "0px 1px 2px rgba(17, 24, 39, 0.03)",
  },
  inputInvalid: { borderColor: colors.danger },
  inputText: { flex: 1, minWidth: 0, height: "100%", paddingRight: 10, fontFamily: fonts.regular, fontSize: 15, color: colors.ink },
  checkRow: { flexDirection: "row", alignItems: "center", gap: 10, minHeight: 32 },
  checkBox: { width: 20, height: 20, borderRadius: 5, alignItems: "center", justifyContent: "center" },
  checkOn: { backgroundColor: colors.primary },
  checkOff: { backgroundColor: colors.white, borderWidth: 1.5, borderColor: colors.border },
  checkInvalid: { backgroundColor: colors.white, borderWidth: 1.5, borderColor: colors.danger },
  tile: { alignItems: "center", justifyContent: "center" },
  tileWhite: { backgroundColor: colors.white, boxShadow: shadow.float },
  tileSoft: { backgroundColor: "rgba(234, 242, 255, 0.85)", borderWidth: 1, borderColor: colors.white },
  or: { flexDirection: "row", alignItems: "center", gap: 10, marginVertical: 6 },
  orLine: { flex: 1, height: 1, backgroundColor: colors.line },
});
