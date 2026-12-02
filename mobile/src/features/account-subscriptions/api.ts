// The subscription endpoints of the Fortis API (backend/core: SubscriptionController, STEP_C.md).
import type { ApiEvidence, ApiSubscription, ApiValueAssessment } from "@fortis/contracts";
import { apiGet, type ApiSession } from "../../api/client";

export const fetchSubscriptions = (session: ApiSession | null, signal?: AbortSignal) =>
  apiGet<ApiSubscription[]>(session, "/v1/subscriptions", { signal });

export const fetchSubscription = (session: ApiSession | null, id: string, signal?: AbortSignal) =>
  apiGet<ApiSubscription>(session, `/v1/subscriptions/${encodeURIComponent(id)}`, { signal });

export const fetchEvidence = (session: ApiSession | null, id: string, signal?: AbortSignal) =>
  apiGet<ApiEvidence[]>(session, `/v1/subscriptions/${encodeURIComponent(id)}/evidence`, { signal });

export const fetchValueAssessment = (session: ApiSession | null, id: string, signal?: AbortSignal) =>
  apiGet<ApiValueAssessment>(session, `/v1/subscriptions/${encodeURIComponent(id)}/value-assessment`, { signal });
