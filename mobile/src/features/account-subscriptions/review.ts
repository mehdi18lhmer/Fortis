// Logic for "send a receipt -> wait for Fortis to read it -> review -> confirm" (ARCHITECTURE.md §3.1,
// §8.1, §18). Pure functions, tested in review.test.ts.
import type { ApiBillingCycle, ApiDiscovery, ApiDiscoveryCorrections, ApiDiscoveryField, ApiProblem, ApiQuestionnaireAnswers, ApiReceipt } from "@fortis/contracts";

// ---- Sending ---------------------------------------------------------------------------------------

/**
 * A fresh idempotency key for ONE receipt text (backend rule: 8–100 chars of [A-Za-z0-9._:-]).
 * The screen keeps it while the text stays the same, so a retry after a network error sends the SAME
 * key and the backend answers "already have it" instead of saving the receipt twice.
 */
export function newIdempotencyKey(now: number = Date.now(), random: () => number = Math.random): string {
  const part = () => Math.floor(random() * 36 ** 6).toString(36).padStart(6, "0");
  return `app-${now.toString(36)}-${part()}${part()}`;
}

// ---- Waiting for the Discovery Agent ---------------------------------------------------------------

export const WAIT_TIMEOUT_MS = 90_000;
export const POLL_EVERY_MS = 2_000;

export type WaitStep =
  | { kind: "WAIT" }
  | { kind: "REVIEW"; discoveryId: string }
  | { kind: "NOT_A_RECEIPT" }
  | { kind: "TIMEOUT" };

/**
 * What to do after one poll. The receipt is read in the background (outbox worker + LLM), usually in a
 * few seconds. EXTRACTED / NEEDS_REVIEW mean a proposal exists; INVALID means the agent said this is not
 * a subscription receipt. Waiting too long is said honestly: the proposal will appear in "To review".
 */
export function waitStep(receipt: ApiReceipt | undefined, discoveries: ApiDiscovery[] | undefined, elapsedMs: number): WaitStep {
  if (receipt?.status === "INVALID" || receipt?.status === "REDACTED") return { kind: "NOT_A_RECEIPT" };
  const proposal = discoveries?.find((d) => d.evidenceId === receipt?.receiptId && d.reviewStatus === "PENDING_USER_REVIEW");
  if (proposal) return { kind: "REVIEW", discoveryId: proposal.id };
  return elapsedMs >= WAIT_TIMEOUT_MS ? { kind: "TIMEOUT" } : { kind: "WAIT" };
}

// ---- Reviewing a proposal --------------------------------------------------------------------------

export const FIELDS: ApiDiscoveryField[] = ["merchant", "plan", "amount", "currency", "billingCycle", "renewalDate"];
export const CYCLES: ApiBillingCycle[] = ["WEEKLY", "MONTHLY", "QUARTERLY", "SEMIANNUAL", "ANNUAL", "BIENNIAL", "IRREGULAR"];

/** What the user sees and edits: every field as text ("" = empty). */
export type ReviewDraft = Record<ApiDiscoveryField, string>;

export function draftFrom(discovery: ApiDiscovery): ReviewDraft {
  const f = discovery.fields;
  return {
    merchant: f.merchant ?? "",
    plan: f.plan ?? "",
    amount: f.amount ?? "",
    currency: f.currency ?? "",
    billingCycle: f.billingCycle ?? "",
    renewalDate: f.renewalDate ?? "",
  };
}

/** Typed input -> the backend's format: "59,99" -> "59.99", " mad " -> "MAD". */
export function normalize(field: ApiDiscoveryField, value: string): string {
  const v = value.trim();
  if (field === "amount") return v.replace(",", ".");
  if (field === "currency") return v.toUpperCase();
  return v;
}

const AMOUNT = /^\d{1,15}(\.\d{1,4})?$/;
const CURRENCY = /^[A-Z]{3}$/;

function isRealDate(value: string): boolean {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
  if (!m) return false;
  const d = new Date(Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3])));
  return d.getUTCFullYear() === Number(m[1]) && d.getUTCMonth() === Number(m[2]) - 1 && d.getUTCDate() === Number(m[3]);
}

/** A field problem, as an i18n key under account.review.error. */
export type FieldErrors = Partial<Record<ApiDiscoveryField, "required" | "amount" | "currency" | "date" | "cycle" | "pair" | "cannotClear">>;

/**
 * The same rules as the backend (SubscriptionFields / DiscoveryCorrections), checked before sending so
 * the user sees them next to the field. The backend checks again; it is the authority.
 */
export function validateDraft(discovery: ApiDiscovery, draft: ReviewDraft): FieldErrors {
  const errors: FieldErrors = {};
  const v = (f: ApiDiscoveryField) => normalize(f, draft[f]);

  for (const f of FIELDS) {
    // The confirm API can correct a value but not erase one; erasing a proposed value would be ignored.
    if (discovery.fields[f] !== undefined && v(f) === "") errors[f] = "cannotClear";
  }
  if (!v("merchant") && !errors.merchant) errors.merchant = "required";
  if (v("amount") && !AMOUNT.test(v("amount"))) errors.amount = "amount";
  if (v("currency") && !CURRENCY.test(v("currency"))) errors.currency = "currency";
  if (v("renewalDate") && !isRealDate(v("renewalDate"))) errors.renewalDate = "date";
  if (v("billingCycle") && !CYCLES.includes(v("billingCycle") as ApiBillingCycle)) errors.billingCycle = "cycle";
  if (!errors.amount && !errors.currency && Boolean(v("amount")) !== Boolean(v("currency"))) {
    errors[v("amount") ? "currency" : "amount"] = "pair";
  }
  return errors;
}

/** Only what the user CHANGED (the backend keeps the proposed value for anything not sent). */
export function correctionsFor(discovery: ApiDiscovery, draft: ReviewDraft): ApiDiscoveryCorrections {
  const out: ApiDiscoveryCorrections = {};
  for (const f of FIELDS) {
    const value = normalize(f, draft[f]);
    if (value !== "" && value !== (discovery.fields[f] ?? "")) {
      (out as Record<string, string>)[f] = value;
    }
  }
  return out;
}

/** The backend's 400 "errors" list -> the field names the review screen shows (unknown names are dropped). */
export function serverFieldErrors(problem: ApiProblem | undefined): Partial<Record<ApiDiscoveryField, string>> {
  const out: Partial<Record<ApiDiscoveryField, string>> = {};
  for (const e of problem?.errors ?? []) {
    if ((FIELDS as string[]).includes(e.field)) out[e.field as ApiDiscoveryField] = e.message;
  }
  return out;
}

// ---- Questionnaire ---------------------------------------------------------------------------------

export const EMPTY_ANSWERS: ApiQuestionnaireAnswers = {
  importance: null, satisfaction: null, affordability: null, replaceability: null, purpose: null, notes: null,
};

/** How many of the 4 answers the value check needs are given (§9: fewer = INSUFFICIENT_EVIDENCE). */
export function coreAnswered(a: ApiQuestionnaireAnswers): number {
  return [a.importance, a.satisfaction, a.affordability, a.replaceability].filter((x) => x !== null).length;
}

/** The PUT body: blank notes become null ("not answered"), never "". */
export function answersBody(a: ApiQuestionnaireAnswers): ApiQuestionnaireAnswers {
  const notes = a.notes?.trim();
  return { ...a, notes: notes ? notes : null };
}
