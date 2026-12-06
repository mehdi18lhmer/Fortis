import { GlassView, isGlassEffectAPIAvailable, isLiquidGlassAvailable } from "expo-glass-effect";
import { useRouter } from "expo-router";
import { useEffect, useState } from "react";
import { AccessibilityInfo, StyleSheet, View } from "react-native";
import { t } from "../i18n";
import { colors } from "../theme";
import { Icon, type IconName } from "./Icon";
import { Tap } from "./Tap";

export const DOCK_ITEMS = [
  { name: "home", icon: "home", label: "tabs.home", route: "/(tabs)/home" },
  { name: "chat", icon: "chat", label: "tabs.chat", route: "/chat" },
  { name: "subscriptions", icon: "subs", label: "tabs.subs", route: "/(tabs)/subscriptions" },
  { name: "insights", icon: "bulb", label: "tabs.insights", route: "/(tabs)/insights" },
  { name: "alerts", icon: "bell", label: "alerts.title", route: "/alerts" },
  { name: "profile", icon: "user", label: "tabs.profile", route: "/(tabs)/profile" },
] as const;

/** Shared navigation dock; native glass is optional and never sacrifices contrast. */
export function GlassDock({ selected, onSelect }: { selected?: string; onSelect?: (name: string) => void }) {
  const router = useRouter();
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
    style={[styles.item, selected === item.name && styles.selected]}
    onPress={() => {
      if (selected === item.name) return;
      if (onSelect) onSelect(item.name);
      else router.replace(item.route);
    }}>
    <Icon name={item.icon as IconName} size={25} strokeWidth={1.9} color={selected === item.name ? colors.primary : colors.ink2} />
  </Tap>);
  return glass ? <GlassView glassEffectStyle="regular" colorScheme="light" style={styles.dock}>{items}</GlassView>
    : <View style={[styles.dock, styles.solid]}>{items}</View>;
}

const styles = StyleSheet.create({
  dock: { height: 70, borderRadius: 36, borderCurve: "continuous", flexDirection: "row", alignItems: "center", padding: 7,
    borderWidth: 1, borderColor: "#E7EDF5", boxShadow: "0 8px 28px rgba(30, 65, 110, 0.08)" },
  solid: { backgroundColor: colors.white },
  item: { flex: 1, height: 54, borderRadius: 28, alignItems: "center", justifyContent: "center" },
  selected: { backgroundColor: "#E7F1FF" },
});
