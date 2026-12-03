import { exchangeCodeAsync, makeRedirectUri, ResponseType, useAuthRequest } from "expo-auth-session";
import { maybeCompleteAuthSession } from "expo-web-browser";
import { useRef, useState } from "react";
import { openOidcSession } from "../../api/client";
import { DEFAULT_BASE_URL, useApiSession } from "../../api/session";

maybeCompleteAuthSession();

const issuer = process.env.EXPO_PUBLIC_OIDC_ISSUER?.trim().replace(/\/+$/, "");
const clientId = process.env.EXPO_PUBLIC_OIDC_CLIENT_ID?.trim();
const audience = process.env.EXPO_PUBLIC_OIDC_AUDIENCE?.trim();
const connection = process.env.EXPO_PUBLIC_OIDC_GOOGLE_CONNECTION?.trim() || "google-oauth2";
const discovery = issuer?.startsWith("https://") ? {
  authorizationEndpoint: `${issuer}/authorize`,
  tokenEndpoint: `${issuer}/oauth/token`,
  userInfoEndpoint: `${issuer}/userinfo`,
} : null;

export function useGoogleSignIn() {
  const { signIn } = useApiSession();
  const redirectUri = makeRedirectUri({ scheme: "ma.fortis.app", path: "sign-up" });
  const configured = Boolean(discovery && clientId && audience && DEFAULT_BASE_URL.startsWith("https://"));
  const [request, , promptAsync] = useAuthRequest({
    clientId: clientId ?? "",
    redirectUri,
    scopes: ["openid", "profile", "email"],
    responseType: ResponseType.Code,
    usePKCE: true,
    extraParams: { audience: audience ?? "", connection, prompt: "login" },
  }, configured ? discovery : null);
  const inProgress = useRef(false);
  const [busy, setBusy] = useState(false);

  async function start() {
    if (inProgress.current) return "cancelled";
    if (!configured || !clientId || !discovery || !request?.codeVerifier) return "unavailable";
    inProgress.current = true;
    setBusy(true);
    try {
      const response = await promptAsync();
      if (response.type === "cancel" || response.type === "dismiss") return "cancelled";
      if (response.type !== "success" || !response.params.code) return "failed";

      const token = await exchangeCodeAsync({
        clientId, code: response.params.code, redirectUri,
        extraParams: { code_verifier: request.codeVerifier },
      }, discovery);
      if (!token.accessToken || !token.expiresIn || token.expiresIn <= 0) return "failed";
      const expiresAt = Date.now() + token.expiresIn * 1000;
      const profile = await openOidcSession(DEFAULT_BASE_URL, token.accessToken);
      if (typeof profile.id !== "string" || !profile.id) return "failed";
      const identity = await fetchUserInfo(discovery.userInfoEndpoint, token.accessToken);
      await signIn({
        kind: "oidc", baseUrl: DEFAULT_BASE_URL, userId: profile.id,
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
