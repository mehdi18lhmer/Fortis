// Slim glass navigation: Home · Subs · [Fori chat] · Insights · Profile (src/components/GlassDock.tsx).
// Alerts stays a route here; it opens from the bell on Home.
import { Redirect, Tabs } from "expo-router";
import { useApiSession } from "../../src/api/session";
import { ForiWaiting } from "../../src/components/fori/experience";
import { TabBar } from "../../src/components/TabBar";
import { accountAccess } from "../../src/features/account/flow";
import { isRtlLanguage, useLanguage } from "../../src/i18n";
import { colors } from "../../src/theme";

export default function TabsLayout() {
  const language = useLanguage();
  const { status } = useApiSession();
  const access = accountAccess(status);
  if (access === "loading") return <ForiWaiting />;
  if (access === "retry") return <Redirect href="/" />;
  if (access === "signIn") return <Redirect href="/sign-up?mode=login&from=required" />;
  return (
    <Tabs tabBar={(props) => <TabBar {...props} />} screenOptions={{ headerShown: false, sceneStyle: { backgroundColor: colors.canvas, direction: isRtlLanguage(language) ? "rtl" : "ltr" } }}>
      <Tabs.Screen name="home" />
      <Tabs.Screen name="subscriptions" />
      <Tabs.Screen name="insights" />
      <Tabs.Screen name="alerts" />
      <Tabs.Screen name="profile" />
    </Tabs>
  );
}
