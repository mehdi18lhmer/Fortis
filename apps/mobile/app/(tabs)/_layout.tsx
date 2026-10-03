// Exactly 4 tabs — ARCHITECTURE.md §2.2.
import { Ionicons } from "@expo/vector-icons";
import { Tabs } from "expo-router";
import type { ColorValue } from "react-native";
import { t } from "../../src/i18n";

type IconName = keyof typeof Ionicons.glyphMap;
const icon = (name: IconName) => ({ color, size }: { color: ColorValue; size: number }) => (
  <Ionicons name={name} color={color} size={size} />
);

export default function TabsLayout() {
  return (
    <Tabs>
      <Tabs.Screen name="index" options={{ title: t("tabs.home"), tabBarIcon: icon("home") }} />
      <Tabs.Screen name="cards" options={{ title: t("tabs.cards"), tabBarIcon: icon("card") }} />
      <Tabs.Screen name="pay" options={{ title: t("tabs.pay"), tabBarIcon: icon("swap-horizontal") }} />
      <Tabs.Screen name="profile" options={{ title: t("tabs.profile"), tabBarIcon: icon("person") }} />
    </Tabs>
  );
}
