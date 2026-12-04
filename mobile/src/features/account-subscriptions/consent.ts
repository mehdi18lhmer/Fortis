// Consent before Fortis reads a receipt (ARCHITECTURE.md §13, §19.1). Pure logic, tested in consent.test.ts.
//
// When POST /v1/evidence/receipts answers 403 "consent-required", the problem says which consent is
// missing and which consent TEXT version must be shown. The app may only grant a consent whose text it
// actually showed: it knows exactly one text (RECEIPT_CONSENT, strings receipt.consent*), so it grants
// only that source + purpose + version. Anything else (another purpose, a newer text) is never granted
// blindly: the app says it must be updated.
import type { ApiConsentRequest } from "@fortis/contracts";
import { ApiError } from "../../api/client";

export const CONSENT_REQUIRED_TYPE = "https://fortis.app/problems/consent-required";

/**
 * The consent this app version explains to the user (strings receipt.consentTitle / consentBody).
 * When the wording changes, the backend's fortis.consent.policy-version AND this version change together.
 */
export const RECEIPT_CONSENT: ApiConsentRequest = {
  sourceType: "DOCUMENT_UPLOAD",
  purpose: "DISCOVERY",
  policyVersion: "consent-v1-draft",
};

/** What to do with an error from sending a receipt. */
export type ConsentNeed =
  | { kind: "ask"; request: ApiConsentRequest } // show the text, then grant exactly this
  | { kind: "appOutdated" } // the server wants a consent or text this app cannot show
  | null; // not a consent problem: handle as a normal error

export function consentNeed(error: unknown): ConsentNeed {
  if (!(error instanceof ApiError) || error.kind !== "FORBIDDEN") return null;
  const problem = error.problem;
  if (problem?.type !== CONSENT_REQUIRED_TYPE) return null;
  const same =
    problem.sourceType === RECEIPT_CONSENT.sourceType &&
    problem.purpose === RECEIPT_CONSENT.purpose &&
    problem.policyVersion === RECEIPT_CONSENT.policyVersion;
  return same ? { kind: "ask", request: RECEIPT_CONSENT } : { kind: "appOutdated" };
}
