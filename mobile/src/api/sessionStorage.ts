import type { ApiSession } from "./client";

const OIDC_KEY = "fortis.oidc-session.v2";
const DEV_KEY = "fortis.dev-session.v2";
const LEGACY_KEY = "fortis.dev-session.v1";

interface Store {
  getItemAsync(key: string): Promise<string | null>;
  setItemAsync(key: string, value: string): Promise<void>;
  deleteItemAsync(key: string): Promise<void>;
}

interface SessionConfig {
  baseUrl: string;
  issuer?: string;
  audience?: string;
  allowDev: boolean;
}

function decode(raw: string, key: string, config: SessionConfig): ApiSession | null {
  try {
    const value = JSON.parse(raw) as Record<string, unknown>;
    if (typeof value.baseUrl !== "string" || typeof value.userId !== "string" || !value.userId) return null;
    if (key === OIDC_KEY && value.kind === "oidc" && value.baseUrl === config.baseUrl && value.baseUrl.startsWith("https://")
      && config.issuer && config.audience && value.issuer === config.issuer && value.audience === config.audience
      && typeof value.accessToken === "string" && value.accessToken
      && typeof value.expiresAt === "number" && Number.isFinite(value.expiresAt) && value.expiresAt > Date.now()) {
      return {
        kind: "oidc", baseUrl: value.baseUrl, userId: value.userId, accessToken: value.accessToken,
        expiresAt: value.expiresAt, name: typeof value.name === "string" ? value.name : "",
        email: typeof value.email === "string" ? value.email : "",
      };
    }
    if (key === DEV_KEY && config.allowDev && (value.kind === undefined || value.kind === "dev")
      && typeof value.password === "string" && value.password) {
      return { baseUrl: value.baseUrl, userId: value.userId, password: value.password };
    }
  } catch {
    // Invalid JSON is removed by the caller.
  }
  return null;
}

export async function restoreSession(store: Store, config: SessionConfig): Promise<ApiSession | null> {
  if (await store.getItemAsync(LEGACY_KEY) !== null) await store.deleteItemAsync(LEGACY_KEY);
  for (const key of [OIDC_KEY, DEV_KEY]) {
    const raw = await store.getItemAsync(key);
    if (raw === null) continue;
    const session = decode(raw, key, config);
    if (session) return session;
    await store.deleteItemAsync(key);
  }
  return null;
}

export async function persistSession(store: Store, session: ApiSession, config: SessionConfig) {
  await store.deleteItemAsync(LEGACY_KEY);
  if (session.kind === "oidc") {
    await store.deleteItemAsync(DEV_KEY);
    await store.setItemAsync(OIDC_KEY, JSON.stringify({ ...session, issuer: config.issuer, audience: config.audience }));
  } else {
    await store.deleteItemAsync(OIDC_KEY);
    await store.setItemAsync(DEV_KEY, JSON.stringify(session));
  }
}

export async function clearSession(store: Store) {
  await store.deleteItemAsync(LEGACY_KEY);
  await store.deleteItemAsync(DEV_KEY);
  await store.deleteItemAsync(OIDC_KEY);
}
