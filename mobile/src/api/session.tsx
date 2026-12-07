import * as SecureStore from "expo-secure-store";
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { Platform } from "react-native";
import { OIDC_AUDIENCE, OIDC_ISSUER } from "../features/account/oidcConfig";
import { normalizeBaseUrl, type ApiSession } from "./client";
import { clearSession, persistSession, restoreSession } from "./sessionStorage";

/** Default backend address for a simulator on this computer (Android emulators use 10.0.2.2). */
export const DEFAULT_BASE_URL = normalizeBaseUrl(process.env.EXPO_PUBLIC_API_URL?.trim() || "http://localhost:8080");

const config = { baseUrl: DEFAULT_BASE_URL, issuer: OIDC_ISSUER, audience: OIDC_AUDIENCE, allowDev: __DEV__ };
type Status = "loading" | "signedOut" | "signedIn" | "storageError";

interface SessionStore {
  status: Status;
  session: ApiSession | null;
  loginGeneration: number;
  signIn(session: ApiSession): Promise<void>;
  signOut(): Promise<void>;
  retryStorage(): void;
}

const SessionContext = createContext<SessionStore | null>(null);

export function ApiSessionProvider({ children }: { children: ReactNode }) {
  const [status, setStatus] = useState<Status>("loading");
  const [session, setSession] = useState<ApiSession | null>(null);
  const [loginGeneration, setLoginGeneration] = useState(0);
  const currentSession = useRef<ApiSession | null>(null);
  const queue = useRef(Promise.resolve());
  const updateSession = useCallback((next: ApiSession | null) => {
    currentSession.current = next;
    setSession(next);
  }, []);

  const enqueue = useCallback((action: () => Promise<void>) => {
    const task = queue.current.then(action);
    queue.current = task.catch(() => {});
    return task;
  }, []);

  const loadStorage = useCallback(() => enqueue(async () => {
    try {
      const stored = Platform.OS === "web" ? null : await restoreSession(SecureStore, config);
      updateSession(stored);
      setStatus(stored ? "signedIn" : "signedOut");
    } catch {
      setStatus("storageError");
    }
  }), [enqueue, updateSession]);

  useEffect(() => {
    void loadStorage();
  }, [loadStorage]);

  const retryStorage = useCallback(() => {
    setStatus("loading");
    void loadStorage();
  }, [loadStorage]);

  const signIn = useCallback((next: ApiSession) => enqueue(async () => {
    const clean = { ...next, baseUrl: normalizeBaseUrl(next.baseUrl), userId: next.userId.trim() };
    if (clean.kind === "oidc" && (Platform.OS === "web" || !config.issuer || !config.audience
      || clean.baseUrl !== config.baseUrl || !clean.baseUrl.startsWith("https://")
      || !Number.isFinite(clean.expiresAt) || clean.expiresAt <= Date.now())) {
      throw new Error("Google sign-in requires a configured native build");
    }
    if (clean.kind !== "oidc" && !config.allowDev) throw new Error("Developer credentials require a development build");
    if (Platform.OS !== "web") await persistSession(SecureStore, clean, config);
    updateSession(clean);
    setStatus("signedIn");
    setLoginGeneration((generation) => generation + 1);
  }), [enqueue, updateSession]);

  const signOut = useCallback(() => enqueue(async () => {
    if (Platform.OS !== "web") await clearSession(SecureStore);
    updateSession(null);
    setStatus("signedOut");
  }), [enqueue, updateSession]);

  useEffect(() => {
    if (session?.kind !== "oidc") return;
    let timer: ReturnType<typeof setTimeout>;
    function scheduleExpiry(expiresAt: number) {
      timer = setTimeout(() => {
        if (currentSession.current !== session) return;
        if (expiresAt > Date.now()) {
          scheduleExpiry(expiresAt);
          return;
        }
        void enqueue(async () => {
          if (currentSession.current !== session) return;
          try {
            await clearSession(SecureStore);
            updateSession(null);
            setStatus("signedOut");
          } catch {
            setStatus("storageError");
          }
        });
      }, Math.min(2_147_483_647, Math.max(0, expiresAt - Date.now())));
    }
    scheduleExpiry(session.expiresAt);
    return () => clearTimeout(timer);
  }, [session, enqueue, updateSession]);

  const value = useMemo(() => ({ status, session, loginGeneration, signIn, signOut, retryStorage }),
    [status, session, loginGeneration, signIn, signOut, retryStorage]);
  return <SessionContext.Provider value={value}>{children}</SessionContext.Provider>;
}

export function useApiSession(): SessionStore {
  const store = useContext(SessionContext);
  if (!store) throw new Error("useApiSession must be used inside <ApiSessionProvider>");
  return store;
}
