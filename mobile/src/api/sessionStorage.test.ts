import { describe, expect, it, vi } from "vitest";
import type { ApiSession } from "./client";
import { clearSession, persistSession, restoreSession } from "./sessionStorage";

const config = {
  baseUrl: "https://api.fortis.example", issuer: "https://fortis-test.eu.auth0.com/",
  audience: "https://api.fortis.example", allowDev: false,
};
const session: ApiSession = {
  kind: "oidc", baseUrl: config.baseUrl, userId: "account-id", accessToken: "test-token",
  expiresAt: Date.now() + 600_000, name: "", email: "",
};

function fixture() {
  const entries = new Map<string, string>();
  return {
    entries,
    getItemAsync: vi.fn(async (key: string) => entries.get(key) ?? null),
    setItemAsync: vi.fn(async (key: string, value: string) => { entries.set(key, value); }),
    deleteItemAsync: vi.fn(async (key: string) => { entries.delete(key); }),
  };
}

describe("native session storage", () => {
  it("round trips the dedicated versioned OIDC session and clears credentials on sign-out", async () => {
    const store = fixture();
    await persistSession(store, session, config);
    expect([...store.entries.keys()]).toEqual(["fortis.oidc-session.v2"]);
    await expect(restoreSession(store, config)).resolves.toEqual(session);
    await clearSession(store);
    await expect(restoreSession(store, config)).resolves.toBeNull();
  });

  it("deletes legacy and invalid entries rather than retrying them on the next launch", async () => {
    const store = fixture();
    store.entries.set("fortis.dev-session.v1", JSON.stringify(session));
    store.entries.set("fortis.oidc-session.v2", "broken");
    await expect(restoreSession(store, config)).resolves.toBeNull();
    expect(store.entries.size).toBe(0);
  });

  it.each([
    { expiresAt: 0 },
    { issuer: "https://other.eu.auth0.com/" },
    { audience: "different-api" },
  ])("purges expired or incompatible credentials %o", async (override) => {
    const store = fixture();
    store.entries.set("fortis.oidc-session.v2", JSON.stringify({
      ...session, issuer: config.issuer, audience: config.audience, ...override,
    }));
    await expect(restoreSession(store, config)).resolves.toBeNull();
    expect(store.entries.size).toBe(0);
  });

  it("never restores a developer password outside a development build", async () => {
    const store = fixture();
    await persistSession(store, { baseUrl: config.baseUrl, userId: "fixture", password: "fixture-password" }, config);
    await expect(restoreSession(store, config)).resolves.toBeNull();
    expect(store.entries.size).toBe(0);
  });

  it("reports SecureStore read and deletion failures to the caller", async () => {
    const store = fixture();
    await persistSession(store, session, config);
    const failure = new Error("SecureStore is unavailable");
    store.getItemAsync.mockRejectedValueOnce(failure);
    await expect(restoreSession(store, config)).rejects.toBe(failure);
    store.deleteItemAsync.mockRejectedValueOnce(failure);
    await expect(clearSession(store)).rejects.toBe(failure);
    await expect(restoreSession(store, config)).resolves.toEqual(session);
  });
});
