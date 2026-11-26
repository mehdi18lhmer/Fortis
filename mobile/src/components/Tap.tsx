// Pressable with the press feel used everywhere: a quick spring scale-down and
// an optional haptic tick.
import * as Haptics from "expo-haptics";
import { useState } from "react";
import { Animated, Pressable, StyleSheet, type GestureResponderEvent, type PressableProps, type StyleProp, type ViewStyle } from "react-native";

export type HapticKind = "light" | "medium" | "selection" | "success" | "error" | "none";

export function haptic(kind: HapticKind) {
  // Haptics are a nicety: never let a device without them break a press.
  try {
    if (kind === "light") void Haptics.impactAsync(Haptics.ImpactFeedbackStyle.Light);
    else if (kind === "medium") void Haptics.impactAsync(Haptics.ImpactFeedbackStyle.Medium);
    else if (kind === "selection") void Haptics.selectionAsync();
    else if (kind === "success") void Haptics.notificationAsync(Haptics.NotificationFeedbackType.Success);
    else if (kind === "error") void Haptics.notificationAsync(Haptics.NotificationFeedbackType.Error);
  } catch {
    // ignore
  }
}

export interface TapProps extends Omit<PressableProps, "style"> {
  style?: StyleProp<ViewStyle>;
  /** How far the element shrinks while pressed. */
  pressScale?: number;
  haptics?: HapticKind;
}

/** Layout keys that must sit on the outer Pressable so the element is placed correctly. */
const OUTER_KEYS = new Set([
  "flex", "flexGrow", "flexShrink", "flexBasis", "alignSelf", "position", "top", "left", "right", "bottom", "start", "end", "zIndex",
  "margin", "marginTop", "marginBottom", "marginLeft", "marginRight", "marginHorizontal", "marginVertical", "marginStart", "marginEnd",
]);

function splitStyle(style: StyleProp<ViewStyle>): [ViewStyle, ViewStyle] {
  const flat = (StyleSheet.flatten(style) ?? {}) as Record<string, unknown>;
  const outer: Record<string, unknown> = {};
  const inner: Record<string, unknown> = {};
  for (const [key, value] of Object.entries(flat)) (OUTER_KEYS.has(key) ? outer : inner)[key] = value;
  if (outer.flex !== undefined || outer.flexGrow !== undefined) inner.flexGrow = 1;
  return [outer as ViewStyle, inner as ViewStyle];
}

export function Tap({ style, pressScale = 0.97, haptics = "light", onPress, onPressIn, onPressOut, disabled, children, ...rest }: TapProps) {
  const scale = useState(() => new Animated.Value(1))[0];
  const to = (value: number) => Animated.spring(scale, { toValue: value, useNativeDriver: true, speed: 40, bounciness: 6 }).start();
  const [outerStyle, innerStyle] = splitStyle(style);

  return (
    <Pressable
      {...rest}
      style={outerStyle}
      disabled={disabled}
      accessibilityRole={rest.accessibilityRole ?? "button"}
      accessibilityState={{ disabled: !!disabled, ...rest.accessibilityState }}
      onPressIn={(e: GestureResponderEvent) => {
        to(pressScale);
        onPressIn?.(e);
      }}
      onPressOut={(e: GestureResponderEvent) => {
        to(1);
        onPressOut?.(e);
      }}
      onPress={(e: GestureResponderEvent) => {
        haptic(haptics);
        onPress?.(e);
      }}
    >
      {(state) => (
        <Animated.View style={[innerStyle, { transform: [{ scale }] }, disabled ? { opacity: 0.5 } : null]}>
          {typeof children === "function" ? children(state) : children}
        </Animated.View>
      )}
    </Pressable>
  );
}
