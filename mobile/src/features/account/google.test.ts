import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const fixture = vi.hoisted(() => ({
  platform: { OS: "android" },
  useAuthRequest: vi.fn(),
  prompt: vi.fn(),
  exchange: vi.fn(),
  signIn: vi.fn(),
  fetch: vi.fn(),
}));

vi.mock("expo-auth-session", () => ({
  ResponseType: { Code: "code" },
  useAuthRequest: fixture.useAuthRequest,
  exchangeCodeAsync: fixture.exchange,
}));
vi.mock("react-native", () => ({ Platform: fixture.platform }));
vi.mock("react", () => ({
  useRef: (value: unknown) => ({ current: value }),
  useState: (value: unknown) => [value, vi.fn()],
}));
vi.mock("../../api/session", () => ({
  DEFAULT_BASE_URL: "https://api.fortis.example",
  useApiSession: () => ({ signIn: fixture.signIn }),
}));

const issuer = "https://fortis-test.eu.auth0.com";
const apiUrl = "https://api.fortis.example";
const redirect = "ma.fortis.app://sign-up";

function verifiedSession() {
  return { id: "fortis-user", issuer: `${issuer}/`, audience: [apiUrl], expiresAt: new Date(Date.now() + 300_000).toISOString() };
}

async function googleSignIn() {
  const { useGoogleSignIn } = await import("./google");
  // React's hooks are mocked in this file, so the hook runs as a plain function outside a component.
  // eslint-disable-next-line react-hooks/rules-of-hooks
  return useGoogleSignIn();
}

describe("Continue with Google", () => {
  beforeEach(() => {
    vi.resetModules();
    vi.resetAllMocks();
    fixture.platform.OS = "android";
    vi.stubEnv("EXPO_PUBLIC_OIDC_ISSUER", `${issuer}/`);
    vi.stubEnv("EXPO_PUBLIC_OIDC_CLIENT_ID", "fortis-native");
    vi.stubEnv("EXPO_PUBLIC_OIDC_AUDIENCE", apiUrl);
    vi.stubEnv("EXPO_PUBLIC_OIDC_GOOGLE_CONNECTION", "");
    vi.stubGlobal("fetch", fixture.fetch);
    fixture.useAuthRequest.mockReturnValue([{ codeVerifier: "pkce-verifier" }, null, fixture.prompt]);
    fixture.prompt.mockResolvedValue({ type: "success", params: { code: "provider-code" } });
    fixture.exchange.mockResolvedValue({ accessToken: "api-token", tokenType: "Bearer", expiresIn: 600 });
    fixture.fetch.mockImplementation(async (url) => {
      if (url === `${apiUrl}/v1/auth/session`) return Response.json(verifiedSession());
      if (url === `${issuer}/userinfo`) {
        return Response.json({ name: "Test User", email: "test@example.com", email_verified: true });
      }
      throw new Error(`Unexpected URL: ${url}`);
    });
  });

  afterEach(() => {
    vi.unstubAllEnvs();
    vi.unstubAllGlobals();
  });

  it("requests a Google authorization code with PKCE and saves the account returned by Fortis", async () => {
    const { start } = await googleSignIn();
    expect(fixture.useAuthRequest).toHaveBeenCalledWith(expect.objectContaining({
      clientId: "fortis-native",
      redirectUri: redirect,
      responseType: "code",
      usePKCE: true,
      scopes: ["openid", "profile", "email"],
      extraParams: { audience: apiUrl, connection: "google-oauth2", prompt: "login" },
    }), expect.objectContaining({ tokenEndpoint: `${issuer}/oauth/token` }));

    await expect(start()).resolves.toBe("ok");
    expect(fixture.exchange).toHaveBeenCalledWith({
      clientId: "fortis-native",
      code: "provider-code",
      redirectUri: redirect,
      extraParams: { code_verifier: "pkce-verifier" },
    }, expect.objectContaining({ tokenEndpoint: `${issuer}/oauth/token` }));
    expect(fixture.fetch).toHaveBeenNthCalledWith(1, `${apiUrl}/v1/auth/session`, expect.objectContaining({
      method: "POST",
      headers: expect.objectContaining({ Authorization: "Bearer api-token" }),
    }));
    expect(fixture.signIn).toHaveBeenCalledExactlyOnceWith({
      kind: "oidc",
      baseUrl: apiUrl,
      userId: "fortis-user",
      accessToken: "api-token",
      expiresAt: expect.any(Number),
      name: "Test User",
      email: "test@example.com",
    });
  });

  it.each(["cancel", "dismiss", "error"])("creates no session when the provider returns %s", async (type) => {
    fixture.prompt.mockResolvedValue({ type });
    const { start } = await googleSignIn();

    await expect(start()).resolves.toBe(type === "error" ? "failed" : "cancelled");
    expect(fixture.exchange).not.toHaveBeenCalled();
    expect(fixture.fetch).not.toHaveBeenCalled();
    expect(fixture.signIn).not.toHaveBeenCalled();
  });

  it("does not open a Fortis account when the provider returns an expired token", async () => {
    fixture.exchange.mockResolvedValue({ accessToken: "expired-token", tokenType: "Bearer", expiresIn: 0 });
    const { start } = await googleSignIn();

    await expect(start()).resolves.toBe("failed");
    expect(fixture.fetch).not.toHaveBeenCalled();
    expect(fixture.signIn).not.toHaveBeenCalled();
  });

  it("saves no local credentials if the Fortis backend rejects the access token", async () => {
    fixture.fetch.mockResolvedValueOnce(Response.json({ status: 401 }, { status: 401 }));
    const { start } = await googleSignIn();

    await expect(start()).resolves.toBe("failed");
    expect(fixture.fetch).toHaveBeenCalledTimes(1);
    expect(fixture.signIn).not.toHaveBeenCalled();
  });

  it("does not display an unverified email as the account email", async () => {
    fixture.fetch.mockResolvedValueOnce(Response.json(verifiedSession()));
    fixture.fetch.mockResolvedValueOnce(Response.json({ email: "test@example.com", email_verified: false }));
    const { start } = await googleSignIn();

    await expect(start()).resolves.toBe("ok");
    expect(fixture.signIn).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({ email: "" }));
  });

  it.each([
    { issuer: "https://different.eu.auth0.com/" },
    { audience: ["mobile-client-id"] },
    { expiresAt: "2000-01-01T00:00:00Z" },
  ])("refuses mismatched or expired verified session metadata %o", async (override) => {
    fixture.fetch.mockResolvedValueOnce(Response.json({ ...verifiedSession(), ...override }));
    const { start } = await googleSignIn();
    await expect(start()).resolves.toBe("failed");
    expect(fixture.fetch).toHaveBeenCalledTimes(1);
    expect(fixture.signIn).not.toHaveBeenCalled();
  });

  it("passes the same callback through on iOS", async () => {
    fixture.platform.OS = "ios";
    const { start } = await googleSignIn();
    await expect(start()).resolves.toBe("ok");
    expect(fixture.useAuthRequest).toHaveBeenCalledWith(expect.objectContaining({ redirectUri: redirect }), expect.anything());
  });

  it("keeps Google sign-in unavailable on web", async () => {
    fixture.platform.OS = "web";
    const { start } = await googleSignIn();
    await expect(start()).resolves.toBe("unsupported");
    expect(fixture.prompt).not.toHaveBeenCalled();
    expect(fixture.signIn).not.toHaveBeenCalled();
  });

  it("requires provider configuration before launching authorization", async () => {
    vi.stubEnv("EXPO_PUBLIC_OIDC_CLIENT_ID", "");
    const { start } = await googleSignIn();

    await expect(start()).resolves.toBe("unavailable");
    expect(fixture.useAuthRequest).toHaveBeenCalledWith(expect.anything(), null);
    expect(fixture.prompt).not.toHaveBeenCalled();
  });
});
