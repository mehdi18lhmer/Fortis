import { useRouter } from "expo-router";
import { useEffect, useRef } from "react";
import { Alert, Platform } from "react-native";
import { useApiSession } from "../../api/session";
import { EMAIL_DISCOVERY_CONSENT_POLICY_VERSION, listConsents } from "../consents/api";
import { t } from "../../i18n";
import { listConnections, liveOutlook } from "./api";

/** Reminds after successful Fortis sign-ins, but never when a persisted session is merely restored. */
export function OutlookLoginPrompt() {
  const router = useRouter();
  const { session, status, loginGeneration } = useApiSession();
  const handled = useRef(0);

  useEffect(() => {
    if (!session || status !== "signedIn" || Platform.OS === "web"
        || loginGeneration === 0 || handled.current === loginGeneration) {
      return;
    }
    handled.current = loginGeneration;
    let active = true;
    void Promise.all([listConnections(session), listConsents(session)]).then(([connections, consents]) => {
      const permission = consents.consents.some((consent) =>
        consent.active && consent.sourceType === "EMAIL_RECEIPT" && consent.purpose === "DISCOVERY"
          && consent.scope.provider === "OUTLOOK" && consent.policyVersion === EMAIL_DISCOVERY_CONSENT_POLICY_VERSION,
      );
      if (!active || !connections.outlookAvailable || (liveOutlook(connections)?.status === "ACTIVE" && permission)) {
        return;
      }
      Alert.alert(t("outlook.promptTitle"), t("outlook.promptBody"), [
        { text: t("outlook.later"), style: "cancel" },
        { text: t("outlook.promptConnect"), onPress: () => router.push("/connect-outlook") },
      ]);
    }).catch(() => {
      if (active) {
        Alert.alert(t("outlook.promptCheckFailedTitle"), t("outlook.promptCheckFailedBody"));
      }
    });
    return () => {
      active = false;
    };
  }, [session, status, loginGeneration, router]);

  return null;
}
