import * as Notifications from "expo-notifications";
import { useRouter } from "expo-router";
import { useEffect, useRef } from "react";

Notifications.setNotificationHandler({
  handleNotification: async () => ({
    shouldShowBanner: true,
    shouldShowList: true,
    shouldPlaySound: true,
    shouldSetBadge: false,
  }),
});

export function PushNotificationRouter() {
  const router = useRouter();
  const lastHandled = useRef<string | null>(null);

  useEffect(() => {
    const openAlerts = (response: Notifications.NotificationResponse) => {
      const requestId = response.notification.request.identifier;
      if (lastHandled.current === requestId) return;
      lastHandled.current = requestId;
      router.push("/alerts");
    };

    const lastResponse = Notifications.getLastNotificationResponse();
    if (lastResponse) openAlerts(lastResponse);
    const subscription = Notifications.addNotificationResponseReceivedListener(openAlerts);
    return () => subscription.remove();
  }, [router]);

  return null;
}
