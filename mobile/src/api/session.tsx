// Native credentials stay in SecureStore. On web, the session lives in memory.
import * as SecureStore from "expo-secure-store";
import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from "react";
import { Platform } from "react-native";
import { normalizeBaseUrl, type ApiSession } from "./client";

const KEY = "fortis.dev-session.v1";

/** Default backend address for a simulator on this computer (Android emulators use 10.0.2.2). */
export const DEFAULT_BASE_URL = process.env.EXPO_PUBLIC_API_URL?.trim() || "http://localhost:8080";

type Status = "loading" | "signedOut" | "signedIn";

interface SessionStore {
  status: Status;
  session: ApiSession | null;
  signIn(session: ApiSession): Promise<void>;
  signOut(): Promise<void>;
}

const SessionContext = createContext<SessionStore | null>(null);

function parse(raw: string | null): ApiSession | null {
  if (!raw) return null;
  try {
    const value = JSON.parse(raw) as Record<string, unknown>;
    if (typeof value.baseUrl !== "string" || typeof value.userId !== "string") return null;
    if (value.kind === "oidc") {
      if (value.baseUrl !== normalizeBaseUrl(DEFAULT_BASE_URL) || !value.baseUrl.startsWith("https://")
          || typeof value.accessToken !== "string" || !value.accessToken
          || typeof value.expiresAt !== "number" || !Number.isFinite(value.expiresAt) || value.expiresAt <= Date.now()) {
        return null;
      }
      return {
        kind: "oidc", baseUrl: value.baseUrl, userId: value.userId,
        accessToken: value.accessToken, expiresAt: value.expiresAt,
        name: typeof value.name === "string" ? value.name : "",
        email: typeof value.email === "string" ? value.email : "",
      };
    }
    return typeof value.password === "string" && value.password
      ? { baseUrl: value.baseUrl, userId: value.userId, password: value.password } : null;
  } catch {
    return null;
  }
}

export function ApiSessionProvider({ children }: { children: ReactNode }) {
  const [status, setStatus] = useState<Status>("loading");
  const [session, setSession] = useState<ApiSession | null>(null);

  // Hydrate once at launch. Until it finishes, status is "loading": screens must not decide
  // "signed out" before the stored session has been read.
  useEffect(() => {
    let alive = true;
    const read = Platform.OS === "web" ? Promise.resolve(null) : SecureStore.getItemAsync(KEY);
    read
      .then(parse)
      .catch(() => null)
      .then((stored) => {
        if (!alive) return;
        setSession(stored);
        setStatus(stored ? "signedIn" : "signedOut");
      });
    return () => {
      alive = false;
    };
  }, []);

  const signIn = useCallback(async (next: ApiSession) => {
    const clean = { ...next, baseUrl: normalizeBaseUrl(next.baseUrl), userId: next.userId.trim() };
    if (Platform.OS !== "web") await SecureStore.setItemAsync(KEY, JSON.stringify(clean));
    setSession(clean);
    setStatus("signedIn");
  }, []);

  const signOut = useCallback(async () => {
    setSession(null);
    setStatus("signedOut");
    if (Platform.OS !== "web") await SecureStore.deleteItemAsync(KEY);
  }, []);

  useEffect(() => {
    if (session?.kind !== "oidc") return;
    const elapsed = () => {
      if (session.expiresAt <= Date.now()) void signOut().catch(() => {});
    };
    const timer = setTimeout(elapsed, Math.max(0, session.expiresAt - Date.now()));
    return () => clearTimeout(timer);
  }, [session, signOut]);

  const value = useMemo(() => ({ status, session, signIn, signOut }), [status, session, signIn, signOut]);
  return <SessionContext.Provider value={value}>{children}</SessionContext.Provider>;
}

export function useApiSession(): SessionStore {
  const store = useContext(SessionContext);
  if (!store) throw new Error("useApiSession must be used inside <ApiSessionProvider>");
  return store;
}
