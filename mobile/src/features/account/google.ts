import { exchangeCodeAsync, ResponseType, useAuthRequest } from "expo-auth-session";
import { useRef, useState } from "react";
import { Platform } from "react-native";
import { openOidcSession } from "../../api/client";
import { DEFAULT_BASE_URL, useApiSession } from "../../api/session";
import { GOOGLE_CALLBACK, OIDC_AUDIENCE, OIDC_CLIENT_ID, OIDC_ISSUER } from "./oidcConfig";

const connection = process.env.EXPO_PUBLIC_OIDC_GOOGLE_CONNECTION?.trim() || "google-oauth2";
const discovery = OIDC_ISSUER ? {
  authorizationEndpoint: `${OIDC_ISSUER}authorize`,
  tokenEndpoint: `${OIDC_ISSUER}oauth/token`,
  userInfoEndpoint: `${OIDC_ISSUER}userinfo`,
} : null;

export function useGoogleSignIn() {
  const { signIn } = useApiSession();
  const configured = Platform.OS !== "web"
    && Boolean(discovery && OIDC_CLIENT_ID && OIDC_AUDIENCE && DEFAULT_BASE_URL.startsWith("https://"));
  const [request, , promptAsync] = useAuthRequest({
    clientId: OIDC_CLIENT_ID ?? "",
    redirectUri: GOOGLE_CALLBACK,
    scopes: ["openid", "profile", "email"],
    responseType: ResponseType.Code,
    usePKCE: true,
    extraParams: { audience: OIDC_AUDIENCE ?? "", connection, prompt: "login" },
  }, configured ? discovery : null);
  const inProgress = useRef(false);
  const [busy, setBusy] = useState(false);

  async function start() {
    if (Platform.OS === "web") return "unsupported";
    if (inProgress.current) return "cancelled";
    if (!configured || !OIDC_CLIENT_ID || !discovery || !request?.codeVerifier) return "unavailable";
    inProgress.current = true;
    setBusy(true);
    try {
      const response = await promptAsync();
      if (response.type === "cancel" || response.type === "dismiss") return "cancelled";
      if (response.type !== "success" || !response.params.code) return "failed";

      const token = await exchangeCodeAsync({
        clientId: OIDC_CLIENT_ID, code: response.params.code, redirectUri: GOOGLE_CALLBACK,
        extraParams: { code_verifier: request.codeVerifier },
      }, discovery);
      if (!token.accessToken || token.tokenType?.toLowerCase() !== "bearer"
          || !token.expiresIn || !Number.isFinite(token.expiresIn) || token.expiresIn <= 0) return "failed";
      const providerExpiry = Date.now() + token.expiresIn * 1000;
      // Fortis validates the signature and claims. Only persist a session acknowledged by that API.
      const verified = await openOidcSession(DEFAULT_BASE_URL, token.accessToken);
      if (typeof verified.id !== "string" || !verified.id || verified.issuer !== OIDC_ISSUER
          || !Array.isArray(verified.audience) || !verified.audience.includes(OIDC_AUDIENCE ?? "")
          || typeof verified.expiresAt !== "string") return "failed";
      const expiresAt = Math.min(providerExpiry, Date.parse(verified.expiresAt));
      if (!Number.isFinite(expiresAt) || expiresAt <= Date.now()) return "failed";
      const identity = await fetchUserInfo(discovery.userInfoEndpoint, token.accessToken);
      await signIn({
        kind: "oidc", baseUrl: DEFAULT_BASE_URL, userId: verified.id,
        accessToken: token.accessToken, expiresAt, ...identity,
      });
      return "ok";
    } catch {
      return "failed";
    } finally {
      inProgress.current = false;
      setBusy(false);
    }
  }

  return { busy, preparing: configured && !request, start };
}

async function fetchUserInfo(url: string, token: string): Promise<{ name: string; email: string }> {
  const timeout = new AbortController();
  const timer = setTimeout(() => timeout.abort(), 5000);
  try {
    const response = await fetch(url, {
      headers: { Authorization: `Bearer ${token}` },
      signal: timeout.signal,
    });
    if (response.ok) {
      const info: { name?: unknown; email?: unknown; email_verified?: unknown } = await response.json();
      return {
        name: typeof info.name === "string" ? info.name : "",
        email: info.email_verified === true && typeof info.email === "string" ? info.email : "",
      };
    }
  } catch {
    // A display name is optional once Fortis has accepted the access token.
  } finally {
    clearTimeout(timer);
  }
  return { name: "", email: "" };
}
