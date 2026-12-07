// Slim glass navigation: Home · Subs · Insights · Alerts · Profile; Fori opens from Home.
import { Tabs } from "expo-router";
import { TabBar } from "../../src/components/TabBar";
import { colors } from "../../src/theme";

export default function TabsLayout() {
  return (
    <Tabs tabBar={(props) => <TabBar {...props} />} screenOptions={{ headerShown: false, sceneStyle: { backgroundColor: colors.canvas } }}>
      <Tabs.Screen name="home" />
      <Tabs.Screen name="subscriptions" />
      <Tabs.Screen name="insights" />
      <Tabs.Screen name="alerts" />
      <Tabs.Screen name="profile" />
    </Tabs>
  );
}
