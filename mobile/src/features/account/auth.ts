import { exchangeCodeAsync, ResponseType, useAuthRequest } from "expo-auth-session";
import { useRef, useState } from "react";
import { Platform } from "react-native";
import { openOidcSession } from "../../api/client";
import { DEFAULT_BASE_URL, useApiSession } from "../../api/session";
import {
  GOOGLE_CALLBACK,
  OIDC_AUDIENCE,
  OIDC_CLIENT_ID,
  OIDC_DATABASE_CONNECTION,
  OIDC_GOOGLE_CONNECTION,
  OIDC_ISSUER,
} from "./oidcConfig";

const discovery = OIDC_ISSUER ? {
  authorizationEndpoint: `${OIDC_ISSUER}authorize`,
  tokenEndpoint: `${OIDC_ISSUER}oauth/token`,
  userInfoEndpoint: `${OIDC_ISSUER}userinfo`,
} : null;

export type AuthFlowResult = "ok" | "cancelled" | "unsupported" | "unavailable" | "verification-required" | "failed";
type Flow =
  | { provider: "google" }
  | { provider: "email"; mode: "signup" | "login"; email: string };

export function useGoogleSignIn() {
  return useAuth0SignIn({ provider: "google" });
}

export function useEmailPasswordSignIn(mode: "signup" | "login", email: string) {
  return useAuth0SignIn({ provider: "email", mode, email });
}

function useAuth0SignIn(flow: Flow) {
  const { signIn } = useApiSession();
  const configured = Platform.OS !== "web"
    && Boolean(discovery && OIDC_CLIENT_ID && OIDC_AUDIENCE && DEFAULT_BASE_URL.startsWith("https://"));
  const extraParams = flow.provider === "google"
    ? { audience: OIDC_AUDIENCE ?? "", connection: OIDC_GOOGLE_CONNECTION, prompt: "login" }
    : {
      audience: OIDC_AUDIENCE ?? "",
      connection: OIDC_DATABASE_CONNECTION,
      prompt: "login",
      ...(flow.mode === "signup" ? { screen_hint: "signup" } : {}),
      ...(flow.email.trim() ? { login_hint: flow.email.trim() } : {}),
    };
  const [request, , promptAsync] = useAuthRequest({
    clientId: OIDC_CLIENT_ID ?? "",
    redirectUri: GOOGLE_CALLBACK,
    scopes: ["openid", "profile", "email"],
    responseType: ResponseType.Code,
    usePKCE: true,
    extraParams,
  }, configured ? discovery : null);
  const inProgress = useRef(false);
  const [busy, setBusy] = useState(false);

  async function start(): Promise<AuthFlowResult> {
    if (Platform.OS === "web") return "unsupported";
    if (inProgress.current) return "cancelled";
    if (!configured || !OIDC_CLIENT_ID || !discovery || !request?.codeVerifier) return "unavailable";
    inProgress.current = true;
    setBusy(true);
    try {
      const response = await promptAsync();
      if (response.type === "cancel" || response.type === "dismiss") return "cancelled";
      if (response.type === "error") {
        const description = response.error?.description ?? "";
        if (flow.provider === "email" && description.includes("EMAIL_NOT_VERIFIED")) {
          return "verification-required";
        }
        return "failed";
      }
      if (response.type !== "success" || !response.params.code) return "failed";

      const token = await exchangeCodeAsync({
        clientId: OIDC_CLIENT_ID, code: response.params.code, redirectUri: GOOGLE_CALLBACK,
        extraParams: { code_verifier: request.codeVerifier },
      }, discovery);
      if (!token.accessToken || token.tokenType?.toLowerCase() !== "bearer"
          || !token.expiresIn || !Number.isFinite(token.expiresIn) || token.expiresIn <= 0) return "failed";
      const providerExpiry = Date.now() + token.expiresIn * 1000;

      let identity: UserIdentity | null = null;
      if (flow.provider === "email") {
        identity = await fetchUserInfo(discovery.userInfoEndpoint, token.accessToken);
        if (!identity) return "failed";
        if (!identity.emailVerified || !identity.email) return "verification-required";
      }

      // Fortis validates the signature and claims. Only persist a session acknowledged by that API.
      const verified = await openOidcSession(DEFAULT_BASE_URL, token.accessToken);
      if (typeof verified.id !== "string" || !verified.id || verified.issuer !== OIDC_ISSUER
          || !Array.isArray(verified.audience) || !verified.audience.includes(OIDC_AUDIENCE ?? "")
          || typeof verified.expiresAt !== "string") return "failed";
      const expiresAt = Math.min(providerExpiry, Date.parse(verified.expiresAt));
      if (!Number.isFinite(expiresAt) || expiresAt <= Date.now()) return "failed";
      identity ??= await fetchUserInfo(discovery.userInfoEndpoint, token.accessToken);
      await signIn({
        kind: "oidc", baseUrl: DEFAULT_BASE_URL, userId: verified.id,
        accessToken: token.accessToken, expiresAt,
        name: identity?.name ?? "", email: identity?.email ?? "",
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

interface UserIdentity {
  name: string;
  email: string;
  emailVerified: boolean;
}

async function fetchUserInfo(url: string, token: string): Promise<UserIdentity | null> {
  const timeout = new AbortController();
  const timer = setTimeout(() => timeout.abort(), 5000);
  try {
    const response = await fetch(url, {
      headers: { Authorization: `Bearer ${token}` },
      signal: timeout.signal,
    });
    if (!response.ok) return null;
    const info: { name?: unknown; nickname?: unknown; email?: unknown; email_verified?: unknown } = await response.json();
    const emailVerified = info.email_verified === true;
    return {
      name: typeof info.name === "string" ? info.name : typeof info.nickname === "string" ? info.nickname : "",
      email: emailVerified && typeof info.email === "string" ? info.email : "",
      emailVerified,
    };
  } catch {
    return null;
  } finally {
    clearTimeout(timer);
  }
}
