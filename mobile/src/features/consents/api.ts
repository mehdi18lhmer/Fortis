import type { ApiConsent, ApiConsentList, ApiConsentRequest } from "@fortis/contracts";
import { apiDelete, apiGet, apiSend, type ApiSession } from "../../api/client";

/** Version of the email-discovery disclosure bundled with the app. */
export const EMAIL_DISCOVERY_CONSENT_POLICY_VERSION = "consent-v1-draft";

export function listConsents(session: ApiSession, signal?: AbortSignal) {
  return apiGet<ApiConsentList>(session, "/v1/consents", { signal });
}

export function grantGmailDiscoveryConsent(session: ApiSession) {
  const request: ApiConsentRequest = {
    sourceType: "EMAIL_RECEIPT",
    purpose: "DISCOVERY",
    scope: { provider: "GMAIL" },
    policyVersion: EMAIL_DISCOVERY_CONSENT_POLICY_VERSION,
  };
  return apiSend<ApiConsent>(session, "POST", "/v1/consents", request);
}

export function grantOutlookDiscoveryConsent(session: ApiSession) {
  const request: ApiConsentRequest = {
    sourceType: "EMAIL_RECEIPT",
    purpose: "DISCOVERY",
    scope: { provider: "OUTLOOK" },
    policyVersion: EMAIL_DISCOVERY_CONSENT_POLICY_VERSION,
  };
  return apiSend<ApiConsent>(session, "POST", "/v1/consents", request);
}

export function grantForwardingConsent(session: ApiSession, policyVersion: string) {
  const request: ApiConsentRequest = {
    sourceType: "EMAIL_RECEIPT",
    purpose: "DISCOVERY",
    scope: { provider: "FORWARDING" },
    policyVersion,
  };
  return apiSend<ApiConsent>(session, "POST", "/v1/consents", request);
}

export function grantPushNotificationConsent(session: ApiSession, policyVersion: string) {
  const request: ApiConsentRequest = {
    sourceType: "PUSH_NOTIFICATION",
    purpose: "NOTIFICATIONS",
    scope: { provider: "EXPO" },
    policyVersion,
  };
  return apiSend<ApiConsent>(session, "POST", "/v1/consents", request);
}

/** The VOICE / CHAT consent for Vapi voice calls with Fori (ADR 0010); the terms live in chat/voice.ts. */
export function grantConsent(session: ApiSession, request: ApiConsentRequest) {
  return apiSend<ApiConsent>(session, "POST", "/v1/consents", request);
}

export function revokeConsent(session: ApiSession, id: string) {
  return apiDelete(session, `/v1/consents/${encodeURIComponent(id)}`);
}
