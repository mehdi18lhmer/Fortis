import { GlassView, isGlassEffectAPIAvailable, isLiquidGlassAvailable } from "expo-glass-effect";
import { useRouter } from "expo-router";
import { useEffect, useRef, useState } from "react";
import { AccessibilityInfo, StyleSheet, View } from "react-native";
import Animated, { ReduceMotion, useAnimatedStyle, useSharedValue, withSpring } from "react-native-reanimated";
import { t } from "../i18n";
import { colors } from "../theme";
import { Icon, type IconName } from "./Icon";
import { Tap } from "./Tap";

export const DOCK_ITEMS = [
  { name: "home", icon: "home", label: "tabs.home", route: "/(tabs)/home" },
  { name: "subscriptions", icon: "subs", label: "tabs.subs", route: "/(tabs)/subscriptions" },
  { name: "insights", icon: "bulb", label: "tabs.insights", route: "/(tabs)/insights" },
  { name: "alerts", icon: "bell", label: "alerts.title", route: "/(tabs)/alerts" },
  { name: "profile", icon: "user", label: "tabs.profile", route: "/(tabs)/profile" },
] as const;

/** Shared navigation dock; native glass is optional and never sacrifices contrast. */
export function GlassDock({ selected, onSelect }: { selected?: string; onSelect?: (name: string) => void }) {
  const router = useRouter();
  const [width, setWidth] = useState(0);
  const index = DOCK_ITEMS.findIndex(item => item.name === selected);
  const cellWidth = Math.max(0, width - 14) / DOCK_ITEMS.length;
  const position = useSharedValue(0);
  const trailing = useSharedValue(0);
  const previousWidth = useRef(0);
  useEffect(() => {
    if (!width || index < 0) return;
    const target = index * cellWidth;
    // First layout and rotation place the highlight directly; tab presses carry spring velocity.
    position.set(previousWidth.current === width
      ? withSpring(target, { duration: 300, dampingRatio: 0.8, reduceMotion: ReduceMotion.System })
      : target);
    trailing.set(previousWidth.current === width
      ? withSpring(target, { duration: 400, dampingRatio: 1, reduceMotion: ReduceMotion.System })
      : target);
    previousWidth.current = width;
  }, [cellWidth, index, position, trailing, width]);
  const highlightStyle = useAnimatedStyle(() => {
    // The leading edge moves first, stretching the glass; the trailing edge catches up.
    // Limit deformation on long jumps so the selection remains within the dock.
    const end = cellWidth * (DOCK_ITEMS.length - 1);
    const lead = Math.max(0, Math.min(end, position.get()));
    const tail = Math.max(0, Math.min(end, trailing.get()));
    const stretch = Math.min(Math.abs(lead - tail) / Math.max(cellWidth, 1), 0.45);
    return { transform: [
      { translateX: (lead + tail) / 2 },
      { scaleX: 1 + stretch },
      { scaleY: 1 - stretch * 0.12 },
    ] };
  });
  // Start opaque until the accessibility preference is known.
  const [opaque, setOpaque] = useState(true);
  useEffect(() => {
    let mounted = true;
    AccessibilityInfo.isReduceTransparencyEnabled().then(value => { if (mounted) setOpaque(value); }).catch(() => {});
    const listener = AccessibilityInfo.addEventListener("reduceTransparencyChanged", setOpaque);
    return () => { mounted = false; listener.remove(); };
  }, []);
  const glass = !opaque && isLiquidGlassAvailable() && isGlassEffectAPIAvailable();
  const items = DOCK_ITEMS.map(item => <Tap key={item.name} accessibilityRole="tab" accessibilityLabel={t(item.label)}
    accessibilityState={{ selected: selected === item.name }} haptics="selection" pressScale={0.97}
    style={styles.item}
    onPress={() => {
      if (selected === item.name) return;
      if (onSelect) onSelect(item.name);
      else router.replace(item.route);
    }}>
    <Icon name={item.icon as IconName} size={25} strokeWidth={1.9} color={selected === item.name ? colors.primary : colors.ink2} />
  </Tap>);
  const highlight = width > 0 && index >= 0 ? <Animated.View pointerEvents="none"
    style={[styles.highlight, { width: cellWidth }, highlightStyle]}>
    {glass ? <GlassView glassEffectStyle="clear" tintColor="#9BCCFF88" colorScheme="light" style={styles.highlightFill} />
      : <View style={[styles.highlightFill, styles.selected]} />}
  </Animated.View> : null;
  const onLayout = (event: import("react-native").LayoutChangeEvent) => setWidth(event.nativeEvent.layout.width);
  return glass ? <GlassView onLayout={onLayout} glassEffectStyle="regular" colorScheme="light" style={styles.dock}>{highlight}{items}</GlassView>
    : <View onLayout={onLayout} style={[styles.dock, styles.solid]}>{highlight}{items}</View>;
}

const styles = StyleSheet.create({
  dock: { height: 60, borderRadius: 32, borderCurve: "continuous", flexDirection: "row", alignItems: "center", padding: 6,
    borderWidth: 1, borderColor: "#E7EDF5", boxShadow: "0 8px 28px rgba(30, 65, 110, 0.08)" },
  solid: { backgroundColor: colors.white },
  item: { flex: 1, height: 46, borderRadius: 24, alignItems: "center", justifyContent: "center" },
  highlight: { position: "absolute", left: 7, top: 6, height: 46 },
  highlightFill: { flex: 1, borderRadius: 24, borderCurve: "continuous" },
  selected: { backgroundColor: "#E7F1FF" },
});
