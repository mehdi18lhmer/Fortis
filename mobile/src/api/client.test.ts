import { describe, expect, it, vi } from "vitest";
import { ApiError, apiGet, apiSend, basicAuth, normalizeBaseUrl, type ApiSession } from "./client";

const SESSION: ApiSession = { baseUrl: "http://localhost:8080/", userId: "00000000-0000-4000-8000-00000000d0e5", password: "pässwörd" };

function respond(status: number, body: unknown): typeof fetch {
  return vi.fn(async () => new Response(typeof body === "string" ? body : JSON.stringify(body), { status })) as unknown as typeof fetch;
}

describe("apiGet", () => {
  it("sends HTTP Basic to the right URL and parses the JSON", async () => {
    const fetchImpl = respond(200, [{ id: "sub-1" }]);
    const data = await apiGet<{ id: string }[]>(SESSION, "/v1/subscriptions", { fetchImpl });

    expect(data).toEqual([{ id: "sub-1" }]);
    const [url, init] = (fetchImpl as unknown as ReturnType<typeof vi.fn>).mock.calls[0] as [string, RequestInit];
    expect(url).toBe("http://localhost:8080/v1/subscriptions"); // no double slash
    expect((init.headers as Record<string, string>).Authorization).toBe(basicAuth(SESSION.userId, SESSION.password));
  });

  it("uses the OIDC access token for reads and writes and rejects an expired session", async () => {
    const session: ApiSession = {
      kind: "oidc", baseUrl: "https://api.example.com", userId: "user",
      accessToken: "access-token", expiresAt: Date.now() + 60_000, name: "", email: "",
    };
    const fetchImpl = respond(200, { id: "user" });
    await apiGet(session, "/v1/me", { fetchImpl });
    expect(fetchImpl).toHaveBeenCalledWith("https://api.example.com/v1/me",
      expect.objectContaining({ headers: expect.objectContaining({ Authorization: "Bearer access-token" }) }));
    const body = { declaredInterests: ["Music"] };
    await apiSend(session, "PUT", "/v1/me/preferences", body, { fetchImpl });
    expect(fetchImpl).toHaveBeenCalledWith("https://api.example.com/v1/me/preferences",
      expect.objectContaining({
        method: "PUT",
        headers: expect.objectContaining({
          Authorization: "Bearer access-token",
          "Content-Type": "application/json",
        }),
        body: JSON.stringify(body),
      }));
    await expect(apiGet({ ...session, expiresAt: 0 }, "/v1/me", { fetchImpl }))
      .rejects.toMatchObject({ kind: "UNAUTHORIZED" });
    expect(fetchImpl).toHaveBeenCalledTimes(2);
  });

  it("refuses to call without a session", async () => {
    await expect(apiGet(null, "/v1/subscriptions")).rejects.toMatchObject({ kind: "NOT_SIGNED_IN" });
  });

  it.each([
    [401, "UNAUTHORIZED"],
    [403, "FORBIDDEN"],
    [404, "NOT_FOUND"],
    [500, "SERVER"],
    [503, "SERVER"],
  ])("maps HTTP %i to %s and keeps the problem details", async (status, kind) => {
    const error = await apiGet(SESSION, "/x", { fetchImpl: respond(status, { title: "t", status }) }).catch((e: unknown) => e);
    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({ kind, status, problem: { status } });
  });

  it("a network failure is OFFLINE, and the message never contains the URL or a body", async () => {
    const fetchImpl = vi.fn(async () => {
      throw new TypeError("Network request failed");
    }) as unknown as typeof fetch;
    const error = (await apiGet(SESSION, "/x", { fetchImpl }).catch((e: unknown) => e)) as ApiError;
    expect(error.kind).toBe("OFFLINE");
    expect(error.message).not.toContain("localhost");
  });

  it("a body that is not JSON is a SERVER error", async () => {
    await expect(apiGet(SESSION, "/x", { fetchImpl: respond(200, "<html>") })).rejects.toMatchObject({ kind: "SERVER" });
  });
});

describe("helpers", () => {
  it("basicAuth encodes UTF-8 (btoa alone would throw on ä)", () => {
    expect(basicAuth("u", "pässwörd")).toBe(`Basic ${Buffer.from("u:pässwörd", "utf8").toString("base64")}`);
  });

  it("normalizeBaseUrl trims spaces and trailing slashes", () => {
    expect(normalizeBaseUrl(" http://10.0.2.2:8080// ")).toBe("http://10.0.2.2:8080");
  });
});
