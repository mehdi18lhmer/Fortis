import {
  Inter_400Regular,
  Inter_500Medium,
  Inter_600SemiBold,
  Inter_700Bold,
  Inter_700Bold_Italic,
  useFonts,
} from "@expo-google-fonts/inter";
import { Stack } from "expo-router";
import * as SplashScreen from "expo-splash-screen";
import { StatusBar } from "expo-status-bar";
import { useCallback, useEffect, useState } from "react";
import { StyleSheet, View } from "react-native";
import { ApiSessionProvider } from "../src/api/session";
import { LaunchIntro } from "../src/components/LaunchIntro";
import { AccountProvider } from "../src/features/account/store";
import { OutlookLoginPrompt } from "../src/features/connections/OutlookLoginPrompt";
import { PushNotificationRouter } from "../src/features/notifications/PushNotificationRouter";
import { SubscriptionsProvider } from "../src/features/subscriptions/store";
import { initializeLanguage, isRtlLanguage, useLanguage, useLanguageReady } from "../src/i18n";
import { colors } from "../src/theme";

SplashScreen.preventAutoHideAsync().catch(() => {
  // Already hidden (e.g. fast refresh) — nothing to do.
});

export default function RootLayout() {
  const [fontsLoaded, fontError] = useFonts({
    Inter_400Regular,
    Inter_500Medium,
    Inter_600SemiBold,
    Inter_700Bold,
    Inter_700Bold_Italic,
  });
  const languageReady = useLanguageReady();
  useEffect(() => { void initializeLanguage(); }, []);
  const ready = (fontsLoaded || fontError !== null) && languageReady;
  // The animated logo plays once per launch, over the app as it loads underneath.
  const [intro, setIntro] = useState(true);
  const endIntro = useCallback(() => setIntro(false), []);
  // Changing the language in Profile settings flips the whole layout at once for Arabic.
  const language = useLanguage();

  // Keep the splash screen up until Inter is ready, so text never reflows. LaunchIntro hides it once it is
  // drawn in the same spot. If the font fails to load, the app still opens with the system font.
  if (!ready) return null;

  return (
    <View style={[styles.root, { direction: isRtlLanguage(language) ? "rtl" : "ltr" }]}>
      <ApiSessionProvider>
        <AccountProvider>
          <SubscriptionsProvider>
            <PushNotificationRouter />
            <OutlookLoginPrompt />
            <StatusBar style="dark" />
            <Stack
              screenOptions={{
                headerShown: false,
                contentStyle: { backgroundColor: colors.canvas, direction: isRtlLanguage(language) ? "rtl" : "ltr" },
              }}
            >
              <Stack.Screen name="index" />
              <Stack.Screen
                name="onboarding"
                options={{
                  animation: "fade",
                  contentStyle: { backgroundColor: colors.white },
                }}
              />
              <Stack.Screen name="language" options={{ animation: "slide_from_right" }} />
              <Stack.Screen
                name="sign-up"
                options={{ animation: "slide_from_right" }}
              />
              <Stack.Screen name="(setup)/interests" />
              <Stack.Screen name="connect" />
              <Stack.Screen name="(setup)/all-set" options={{ animation: "fade", gestureEnabled: false }} />
              <Stack.Screen name="connect-gmail" />
              <Stack.Screen name="connect-outlook" />
              <Stack.Screen name="app-usage" />
              <Stack.Screen name="(tabs)" options={{ animation: "fade" }} />
              <Stack.Screen name="subscription/[id]" />
              <Stack.Screen name="account-subscription/[id]" />
              <Stack.Screen name="chat" options={{ presentation: "fullScreenModal", animation: "slide_from_bottom" }} />
              {/* Calm one-question screens slide up as a card over the screen below (rating, privacy). */}
              <Stack.Screen name="fori-rating" options={{ presentation: "modal" }} />
              <Stack.Screen name="privacy" options={{ presentation: "modal" }} />
              <Stack.Screen
                name="add-receipt"
                options={{
                  presentation: "fullScreenModal",
                  animation: "slide_from_bottom",
                }}
              />
              <Stack.Screen
                name="choose-plan/[id]"
                options={{
                  presentation: "formSheet",
                  sheetAllowedDetents: "fitToContents",
                  sheetGrabberVisible: true,
                  sheetCornerRadius: 28,
                  contentStyle: { backgroundColor: colors.white },
                }}
              />
            </Stack>
          </SubscriptionsProvider>
        </AccountProvider>
      </ApiSessionProvider>
      {intro ? <LaunchIntro onDone={endIntro} /> : null}
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: colors.white },
});
