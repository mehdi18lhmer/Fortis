import type { ApiDiscovery, ApiReceipt } from "@fortis/contracts";
import { describe, expect, it } from "vitest";
import {
  answersBody, coreAnswered, correctionsFor, draftFrom, EMPTY_ANSWERS, newIdempotencyKey, normalize,
  serverFieldErrors, validateDraft, waitStep, WAIT_TIMEOUT_MS,
} from "./review";

const DISCOVERY: ApiDiscovery = {
  id: "d-1",
  evidenceId: "ev-1",
  fields: { merchant: "Synthetic receipt - Spotify", plan: "Premium", amount: "59.99", currency: "MAD", billingCycle: "MONTHLY" },
  evidenceQuotes: { merchant: "Synthetic receipt - Spotify", amount: "Total paid: 59.99 MAD" },
  unknownFields: ["renewalDate"],
  quality: "PARTIAL",
  reviewStatus: "PENDING_USER_REVIEW",
  createdAt: "2026-12-02T10:00:00Z",
};

describe("idempotency key", () => {
  it("matches the backend rule", () => {
    for (let i = 0; i < 50; i++) expect(newIdempotencyKey()).toMatch(/^[A-Za-z0-9._:-]{8,100}$/);
  });
  it("is deterministic for the same clock and randomness (tests) and differs otherwise", () => {
    expect(newIdempotencyKey(1, () => 0.5)).toBe(newIdempotencyKey(1, () => 0.5));
    expect(newIdempotencyKey(1, () => 0.1)).not.toBe(newIdempotencyKey(1, () => 0.9));
  });
});

describe("waiting for the Discovery Agent", () => {
  const receipt = (status: ApiReceipt["status"]): ApiReceipt => ({ receiptId: "ev-1", status, receivedAt: "2026-12-02T10:00:00Z" });

  it("waits while the receipt is not read yet", () => {
    expect(waitStep(receipt("RECEIVED"), [], 2_000)).toEqual({ kind: "WAIT" });
    expect(waitStep(undefined, undefined, 0)).toEqual({ kind: "WAIT" });
  });
  it("opens the review as soon as ITS proposal exists", () => {
    const other = { ...DISCOVERY, id: "d-0", evidenceId: "someone-else" };
    expect(waitStep(receipt("EXTRACTED"), [other, DISCOVERY], 4_000)).toEqual({ kind: "REVIEW", discoveryId: "d-1" });
    expect(waitStep(receipt("EXTRACTED"), [other], 4_000)).toEqual({ kind: "WAIT" }); // read, but list not refreshed yet
  });
  it("says so when it is not a subscription receipt", () => {
    expect(waitStep(receipt("INVALID"), [], 4_000)).toEqual({ kind: "NOT_A_RECEIPT" });
  });
  it("stops waiting honestly after the timeout", () => {
    expect(waitStep(receipt("RECEIVED"), [], WAIT_TIMEOUT_MS)).toEqual({ kind: "TIMEOUT" });
  });
});

describe("reviewing", () => {
  it("an untouched proposal sends no corrections (CONFIRMED, not CORRECTED)", () => {
    const draft = draftFrom(DISCOVERY);
    expect(validateDraft(DISCOVERY, { ...draft, renewalDate: "" })).toEqual({});
    expect(correctionsFor(DISCOVERY, draft)).toEqual({});
  });

  it("sends only what changed, in the backend's format", () => {
    const draft = { ...draftFrom(DISCOVERY), merchant: "Spotify", amount: "59,99", renewalDate: "2026-12-05", currency: "mad" };
    expect(correctionsFor(DISCOVERY, draft)).toEqual({ merchant: "Spotify", renewalDate: "2026-12-05" });
  });

  it("checks fields like the backend", () => {
    const draft = { ...draftFrom(DISCOVERY), amount: "-5", currency: "DH", renewalDate: "2026-02-30" };
    expect(validateDraft(DISCOVERY, draft)).toEqual({ amount: "amount", currency: "currency", renewalDate: "date" });
  });

  it("a merchant is required, and a proposed value cannot be erased", () => {
    const noMerchant: ApiDiscovery = { ...DISCOVERY, fields: {}, unknownFields: ["merchant"] };
    expect(validateDraft(noMerchant, draftFrom(noMerchant)).merchant).toBe("required");
    expect(validateDraft(DISCOVERY, { ...draftFrom(DISCOVERY), plan: "  " }).plan).toBe("cannotClear");
  });

  it("amount and currency go together", () => {
    const onlyAmount: ApiDiscovery = { ...DISCOVERY, fields: { merchant: "Canva" } };
    expect(validateDraft(onlyAmount, { ...draftFrom(onlyAmount), amount: "110" }).currency).toBe("pair");
  });

  it("normalize", () => {
    expect(normalize("amount", " 1299,5 ")).toBe("1299.5");
    expect(normalize("currency", "eur")).toBe("EUR");
  });

  it("server errors are mapped to known fields only", () => {
    expect(serverFieldErrors({ errors: [{ field: "merchant", message: "merchant is required" }, { field: "x", message: "?" }] }))
      .toEqual({ merchant: "merchant is required" });
    expect(serverFieldErrors(undefined)).toEqual({});
  });
});

describe("questionnaire", () => {
  it("counts the 4 answers the value check needs", () => {
    expect(coreAnswered(EMPTY_ANSWERS)).toBe(0);
    expect(coreAnswered({ ...EMPTY_ANSWERS, importance: 5, affordability: "MANAGEABLE", purpose: "WORK" })).toBe(2);
  });
  it("blank notes are null, not empty text", () => {
    expect(answersBody({ ...EMPTY_ANSWERS, notes: "   " }).notes).toBeNull();
    expect(answersBody({ ...EMPTY_ANSWERS, notes: " shared " }).notes).toBe("shared");
  });
});
