import { useRouter } from "expo-router";
import type { BottomTabBarProps } from "expo-router/tabs";
import { StyleSheet, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { DOCK_ITEMS, GlassDock } from "./GlassDock";

/** Reserve the floating dock and safe area in scrollable tab screens. */
export function useTabBarSpace(): number {
  const insets = useSafeAreaInsets();
  return 70 + Math.max(insets.bottom, 12) + 24;
}

export function TabBar({ state, emitter, navigateToTab }: BottomTabBarProps) {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  return <View pointerEvents="box-none" style={[styles.host, { bottom: Math.max(insets.bottom, 12) }]}>
    <GlassDock selected={state.routes[state.index]?.name} onSelect={name => {
      const route = state.routes.find(candidate => candidate.name === name);
      if (route) {
        const event = emitter.emit({ type: "tabPress", target: route.key, canPreventDefault: true });
        if (!event.defaultPrevented) navigateToTab(route.key);
      } else {
        const item = DOCK_ITEMS.find(candidate => candidate.name === name);
        if (item) router.push(item.route);
      }
    }} />
  </View>;
}
const styles = StyleSheet.create({ host: { position: "absolute", left: 18, right: 18 } });
