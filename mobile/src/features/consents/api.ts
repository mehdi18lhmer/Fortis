import type { ApiConsent, ApiConsentList, ApiConsentRequest } from "@fortis/contracts";
import { apiDelete, apiGet, apiSend, type ApiSession } from "../../api/client";

/** Version of the Gmail disclosure bundled with the app in the gmail locale keys. */
export const GMAIL_CONSENT_POLICY_VERSION = "consent-v1-draft";

export function listConsents(session: ApiSession, signal?: AbortSignal) {
  return apiGet<ApiConsentList>(session, "/v1/consents", { signal });
}

export function grantGmailDiscoveryConsent(session: ApiSession) {
  const request: ApiConsentRequest = {
    sourceType: "EMAIL_RECEIPT",
    purpose: "DISCOVERY",
    scope: { provider: "GMAIL" },
    policyVersion: GMAIL_CONSENT_POLICY_VERSION,
  };
  return apiSend<ApiConsent>(session, "POST", "/v1/consents", request);
}

export function revokeConsent(session: ApiSession, id: string) {
  return apiDelete(session, `/v1/consents/${encodeURIComponent(id)}`);
}
