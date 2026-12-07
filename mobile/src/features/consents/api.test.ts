import { afterEach, describe, expect, it, vi } from "vitest";
import type { ApiSession } from "../../api/client";
import { grantGmailDiscoveryConsent, grantOutlookDiscoveryConsent, listConsents, revokeConsent } from "./api";

const session: ApiSession = {
  kind: "oidc",
  baseUrl: "https://api.fortis.example",
  userId: "fortis-user",
  accessToken: "test-token",
  expiresAt: Date.now() + 600_000,
  name: "",
  email: "",
};
const url = `${session.baseUrl}/v1/consents`;
const terms = {
  sourceType: "EMAIL_RECEIPT",
  purpose: "DISCOVERY",
  scope: { provider: "GMAIL" },
  policyVersion: "consent-v1-draft",
};
const outlookTerms = {
  ...terms,
  scope: { provider: "OUTLOOK" },
};
const consent = { ...terms, id: "consent-1", active: true, revokedAt: null, grantedAt: "2026-12-01T09:00:00Z" };

function respond(response: Response) {
  const fetchImpl = vi.fn().mockResolvedValue(response);
  vi.stubGlobal("fetch", fetchImpl);
  return fetchImpl;
}

afterEach(() => vi.unstubAllGlobals());

describe("Gmail discovery consent API", () => {
  it("loads the signed-in user's consent records and current policy version", async () => {
    const list = { policyVersion: terms.policyVersion, consents: [consent] };
    const fetchImpl = respond(Response.json(list));

    await expect(listConsents(session)).resolves.toEqual(list);
    expect(fetchImpl).toHaveBeenCalledExactlyOnceWith(url, expect.objectContaining({
      method: "GET",
      headers: expect.objectContaining({ Authorization: "Bearer test-token" }),
    }));
  });

  describe("Outlook discovery consent API", () => {
    it("submits a separate Outlook-scoped consent", async () => {
      const fetchImpl = respond(Response.json({ ...consent, scope: outlookTerms.scope }, { status: 201 }));

      await grantOutlookDiscoveryConsent(session);
      expect(fetchImpl).toHaveBeenCalledExactlyOnceWith(url, expect.objectContaining({
        method: "POST",
        body: JSON.stringify(outlookTerms),
      }));
    });
  });

  it("submits the exact Gmail discovery terms shown by the app", async () => {
    const fetchImpl = respond(Response.json(consent, { status: 201 }));

    await expect(grantGmailDiscoveryConsent(session)).resolves.toEqual(consent);
    expect(fetchImpl).toHaveBeenCalledExactlyOnceWith(url, expect.objectContaining({
      method: "POST",
      headers: expect.objectContaining({ Authorization: "Bearer test-token", "Content-Type": "application/json" }),
      body: JSON.stringify(terms),
    }));
  });

  it("surfaces a changed policy so the screen can reload without silently granting new terms", async () => {
    const fetchImpl = respond(Response.json({ status: 409 }, { status: 409 }));

    await expect(grantGmailDiscoveryConsent(session)).rejects.toMatchObject({ kind: "CONFLICT" });
    expect(fetchImpl).toHaveBeenCalledTimes(1);
  });

  it("revokes only the selected consent and accepts an empty 204 response", async () => {
    const fetchImpl = respond(new Response(null, { status: 204 }));

    await expect(revokeConsent(session, consent.id)).resolves.toBeUndefined();
    expect(fetchImpl).toHaveBeenCalledExactlyOnceWith(`${url}/${consent.id}`, expect.objectContaining({
      method: "DELETE",
      headers: expect.objectContaining({ Authorization: "Bearer test-token" }),
      body: undefined,
    }));
  });

  it("reports an inaccessible consent instead of showing revocation as successful", async () => {
    respond(Response.json({ status: 404 }, { status: 404 }));

    await expect(revokeConsent(session, consent.id)).rejects.toMatchObject({ kind: "NOT_FOUND" });
  });
});
