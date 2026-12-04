// The subscription endpoints of the Fortis API (backend/core: SubscriptionController, STEP_C.md).
import type {
  ApiConsent, ApiConsentRequest, ApiDiscovery, ApiDiscoveryCorrections, ApiEvidence, ApiQuestionnaire, ApiQuestionnaireAnswers, ApiReceipt, ApiReceiptRequest,
  ApiReviewResult, ApiSubscription, ApiValueAssessment,
} from "@fortis/contracts";
import { apiGet, apiSend, type ApiSession } from "../../api/client";

export const fetchSubscriptions = (session: ApiSession | null, signal?: AbortSignal) =>
  apiGet<ApiSubscription[]>(session, "/v1/subscriptions", { signal });

export const fetchSubscription = (session: ApiSession | null, id: string, signal?: AbortSignal) =>
  apiGet<ApiSubscription>(session, `/v1/subscriptions/${encodeURIComponent(id)}`, { signal });

export const fetchEvidence = (session: ApiSession | null, id: string, signal?: AbortSignal) =>
  apiGet<ApiEvidence[]>(session, `/v1/subscriptions/${encodeURIComponent(id)}/evidence`, { signal });

export const fetchValueAssessment = (session: ApiSession | null, id: string, signal?: AbortSignal) =>
  apiGet<ApiValueAssessment>(session, `/v1/subscriptions/${encodeURIComponent(id)}/value-assessment`, { signal });

// ---- Writing: receipt -> discovery -> confirm; questionnaire ---------------------------------------

/** POST /v1/consents — 201 new, 200 if the same consent was already active. */
export const grantConsent = (session: ApiSession | null, body: ApiConsentRequest) =>
  apiSend<ApiConsent>(session, "POST", "/v1/consents", body);

export const sendReceipt = (session: ApiSession | null, body: ApiReceiptRequest) =>
  apiSend<ApiReceipt>(session, "POST", "/v1/evidence/receipts", body);

export const fetchReceipt = (session: ApiSession | null, id: string, signal?: AbortSignal) =>
  apiGet<ApiReceipt>(session, `/v1/evidence/receipts/${encodeURIComponent(id)}`, { signal });

export const fetchDiscoveries = (session: ApiSession | null, signal?: AbortSignal) =>
  apiGet<ApiDiscovery[]>(session, "/v1/discoveries", { signal });

export const confirmDiscovery = (session: ApiSession | null, id: string, corrections: ApiDiscoveryCorrections) =>
  apiSend<ApiReviewResult>(session, "POST", `/v1/discoveries/${encodeURIComponent(id)}/confirm`, corrections);

export const rejectDiscovery = (session: ApiSession | null, id: string) =>
  apiSend<ApiReviewResult>(session, "POST", `/v1/discoveries/${encodeURIComponent(id)}/reject`);

export const fetchQuestionnaire = (session: ApiSession | null, subscriptionId: string, signal?: AbortSignal) =>
  apiGet<ApiQuestionnaire>(session, `/v1/subscriptions/${encodeURIComponent(subscriptionId)}/questionnaire`, { signal });

export const saveQuestionnaire = (session: ApiSession | null, subscriptionId: string, answers: ApiQuestionnaireAnswers) =>
  apiSend<ApiQuestionnaire>(session, "PUT", `/v1/subscriptions/${encodeURIComponent(subscriptionId)}/questionnaire`, answers);
