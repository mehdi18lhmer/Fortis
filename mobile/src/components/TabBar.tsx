// The design's tab bar: a white sheet with a notch in the middle, cradling a
// floating "Add receipt" button. Shape scales to any screen width.
import { useRouter } from "expo-router";
import type { BottomTabBarProps } from "expo-router/tabs";
import { LinearGradient } from "expo-linear-gradient";
import { StyleSheet, useWindowDimensions, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import Svg, { Defs, FeGaussianBlur, Filter, Path } from "react-native-svg";
import { t } from "../i18n";
import { colors, gradients, shadow, TAB_BAR_BASE } from "../theme";
import { Icon, type IconName } from "./Icon";
import { Tap } from "./Tap";
import { T } from "./Text";

const TABS: Record<string, { icon: IconName; label: string }> = {
  home: { icon: "home", label: "tabs.home" },
  subscriptions: { icon: "subs", label: "tabs.subs" },
  insights: { icon: "bulb", label: "tabs.insights" },
  profile: { icon: "user", label: "tabs.profile" },
};

/**
 * The "+" button rises 16pt above the bar's box (design: `top: -16px`). The bar view is grown by this much
 * at the top so the whole button stays inside it — iOS ignores touches outside a parent's bounds.
 */
const RISE = 16;
/** "+" button: 60pt circle centred on the notch arc's centre (390pt design: x 195, y 14.5), leaving a 6pt cradle. */
const FAB = 60;
const FAB_CENTER_Y = 14.5;

/** Vertical space a tab screen must leave free at the bottom. */
export function useTabBarSpace(): number {
  const insets = useSafeAreaInsets();
  return TAB_BAR_BASE + Math.max(insets.bottom, 12) + 16;
}

/** Notched outline from the design (drawn at 390pt), re-centred for width `w`. */
function notchPath(w: number, h: number): string {
  const c = w / 2;
  return [
    `M0 50 Q0 20 30 20`,
    `H${c - 50} C${c - 39} 20 ${c - 35} 24 ${c - 32} 31`,
    `A36 36 0 0 0 ${c + 32} 31`,
    `C${c + 35} 24 ${c + 39} 20 ${c + 50} 20`,
    `H${w - 30} Q${w} 20 ${w} 50 V${h} H0 Z`,
  ].join(" ");
}

export function TabBar({ state, navigation }: BottomTabBarProps) {
  const router = useRouter();
  const { width } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  // 66 = 20pt transparent band above the sheet + 46pt sheet; the design's 100pt bar includes a 34pt home indicator.
  const height = TAB_BAR_BASE + Math.max(insets.bottom, 12);
  const path = notchPath(width, height);
  const svgHeight = height + RISE;

  const items = state.routes.map((route, index) => {
    const meta = TABS[route.name];
    if (!meta) return null;
    const focused = state.index === index;
    const open = () => {
      const event = navigation.emit({ type: "tabPress", target: route.key, canPreventDefault: true });
      if (!focused && !event.defaultPrevented) navigation.navigate(route.name, route.params);
    };
    return (
      <Tap
        key={route.key}
        haptics="selection"
        pressScale={0.9}
        style={styles.item}
        accessibilityRole="tab"
        accessibilityState={{ selected: focused }}
        accessibilityLabel={t(meta.label)}
        onPress={open}
        // A press held past React Native's long-press delay (0.5 s) never fires onPress. Like the system tab
        // bar, a slow press still opens the tab, so people who tap slowly are not stuck on the current one.
        onLongPress={() => {
          navigation.emit({ type: "tabLongPress", target: route.key });
          open();
        }}
      >
        <Icon
          name={meta.icon}
          size={24}
          color={focused ? colors.primary : colors.muted}
          fill={focused ? colors.primaryFill : "none"}
          strokeWidth={focused ? 2.2 : 1.8}
        />
        <T size={12} weight={focused ? "semibold" : "medium"} color={focused ? colors.primary : colors.muted}>
          {t(meta.label)}
        </T>
      </Tap>
    );
  });

  // Two tabs, the notch, two tabs.
  const half = Math.ceil(items.length / 2);

  return (
    <View style={[styles.bar, { height: svgHeight }]} pointerEvents="box-none">
      <Svg width={width} height={svgHeight} style={StyleSheet.absoluteFill}>
        <Defs>
          {/* Design: filter: drop-shadow(0 -4px 14px rgba(17, 24, 39, 0.08)). CSS blur 14px = stdDeviation 7. */}
          <Filter id="barShadow" x="-10%" y="-60%" width="120%" height="220%">
            <FeGaussianBlur stdDeviation={7} />
          </Filter>
        </Defs>
        <Path d={path} fill="rgba(17,24,39,0.08)" filter="url(#barShadow)" transform={`translate(0,${RISE - 4})`} />
        <Path d={path} fill={colors.white} transform={`translate(0,${RISE})`} />
      </Svg>
      <View style={styles.row}>
        {items.slice(0, half)}
        <View style={styles.item} />
        {items.slice(half)}
      </View>
      <Tap
        haptics="medium"
        pressScale={0.9}
        onPress={() => router.push("/add-receipt")}
        accessibilityLabel={t("tabs.addReceipt")}
        style={[styles.fab, { left: width / 2 - FAB / 2, top: RISE + FAB_CENTER_Y - FAB / 2 }]}
      >
        <LinearGradient colors={gradients.primary} style={styles.fabFill}>
          <Icon name="plus" size={28} color={colors.white} strokeWidth={2.4} />
        </LinearGradient>
      </Tap>
    </View>
  );
}

const styles = StyleSheet.create({
  bar: { position: "absolute", left: 0, right: 0, bottom: 0 },
  row: { position: "absolute", left: 8, right: 8, top: RISE + 34, flexDirection: "row", alignItems: "flex-start" },
  item: { flex: 1, alignItems: "center", gap: 4, minHeight: 44 },
  fab: { position: "absolute", width: FAB, height: FAB, borderRadius: FAB / 2, boxShadow: shadow.fab },
  fabFill: { width: FAB, height: FAB, borderRadius: FAB / 2, alignItems: "center", justifyContent: "center" },
});
