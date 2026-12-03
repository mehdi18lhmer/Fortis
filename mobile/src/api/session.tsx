// The signed-in Fortis session (development fixture login for now: ARCHITECTURE.md §18 step 2, §20).
//
// Stored with expo-secure-store (iOS Keychain / Android Keystore), never in plain storage and never in an
// EXPO_PUBLIC_ variable (those are bundled into the app for anyone to read). When the real identity flow
// arrives (OIDC tokens), only this file and the dev sign-in screen change: screens use useApiSession().
import * as SecureStore from "expo-secure-store";
import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from "react";
import { normalizeBaseUrl, type ApiSession } from "./client";

const KEY = "fortis.dev-session.v1";

/** Default backend address for a simulator on this computer (Android emulators use 10.0.2.2). */
export const DEFAULT_BASE_URL = process.env.EXPO_PUBLIC_API_URL ?? "http://localhost:8080";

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
    const value = JSON.parse(raw) as Partial<ApiSession>;
    return value.baseUrl && value.userId && value.password
      ? { baseUrl: value.baseUrl, userId: value.userId, password: value.password }
      : null;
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
    SecureStore.getItemAsync(KEY)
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
    await SecureStore.setItemAsync(KEY, JSON.stringify(clean));
    setSession(clean);
    setStatus("signedIn");
  }, []);

  const signOut = useCallback(async () => {
    await SecureStore.deleteItemAsync(KEY).catch(() => {});
    setSession(null);
    setStatus("signedOut");
  }, []);

  const value = useMemo(() => ({ status, session, signIn, signOut }), [status, session, signIn, signOut]);
  return <SessionContext.Provider value={value}>{children}</SessionContext.Provider>;
}

export function useApiSession(): SessionStore {
  const store = useContext(SessionContext);
  if (!store) throw new Error("useApiSession must be used inside <ApiSessionProvider>");
  return store;
}
