import type { ApiProblem } from "@fortis/contracts";
import { describe, expect, it } from "vitest";
import { ApiError } from "../../api/client";
import { CONSENT_REQUIRED_TYPE, consentNeed, RECEIPT_CONSENT } from "./consent";

const required = (overrides: Partial<ApiProblem> = {}) =>
  new ApiError("FORBIDDEN", 403, {
    type: CONSENT_REQUIRED_TYPE,
    status: 403,
    sourceType: "DOCUMENT_UPLOAD",
    purpose: "DISCOVERY",
    policyVersion: "consent-v1-draft",
    ...overrides,
  });

describe("consent before reading a receipt", () => {
  it("asks for exactly the consent whose text the app shows", () => {
    expect(consentNeed(required())).toEqual({ kind: "ask", request: RECEIPT_CONSENT });
  });

  it("never grants a newer consent text it has not shown", () => {
    expect(consentNeed(required({ policyVersion: "consent-v2" }))).toEqual({ kind: "appOutdated" });
  });

  it("never grants another source or purpose", () => {
    expect(consentNeed(required({ purpose: "TRAINING" }))).toEqual({ kind: "appOutdated" });
    expect(consentNeed(required({ sourceType: "EMAIL_RECEIPT" }))).toEqual({ kind: "appOutdated" });
  });

  it("ignores everything that is not a consent problem", () => {
    expect(consentNeed(new ApiError("FORBIDDEN", 403, { type: "https://fortis.app/problems/other" }))).toBeNull();
    expect(consentNeed(new ApiError("FORBIDDEN", 403))).toBeNull();
    expect(consentNeed(new ApiError("CONFLICT", 409, { type: CONSENT_REQUIRED_TYPE }))).toBeNull();
    expect(consentNeed(new Error("boom"))).toBeNull();
  });
});
