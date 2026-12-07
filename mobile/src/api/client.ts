// Calls to the Fortis Spring Boot API (ARCHITECTURE.md §11). Pure TypeScript: no React Native imports, so
// it is unit-tested in Node (client.test.ts).
//
// Every failure becomes an ApiError with a `kind` the screens can act on:
//   NOT_SIGNED_IN  no session yet                    -> show "connect to Fortis"
//   UNAUTHORIZED   401: wrong or expired credentials -> ask to sign in again
//   FORBIDDEN      403: e.g. consent required         -> ask for it (problem says which), then retry
//   NOT_FOUND      404: not this user's, or deleted   -> "not found"
//   INVALID        400: the server refused the input  -> show problem.errors next to the fields
//   CONFLICT       409: e.g. already reviewed         -> refresh, the state changed
//   OFFLINE        no network, server down, timeout   -> "can't reach Fortis", retry
//   SERVER         any other HTTP error               -> generic error, retry
// The message never contains the response body (it could echo personal data).
import type { ApiProblem } from "@fortis/contracts";

export type ApiSession = { baseUrl: string; userId: string } & (
  | { kind?: "dev"; password: string }
  | { kind: "oidc"; accessToken: string; expiresAt: number; name: string; email: string }
);

export type ApiErrorKind = "NOT_SIGNED_IN" | "UNAUTHORIZED" | "FORBIDDEN" | "NOT_FOUND" | "INVALID" | "CONFLICT" | "OFFLINE" | "SERVER";

export class ApiError extends Error {
  constructor(
    readonly kind: ApiErrorKind,
    readonly status: number,
    readonly problem?: ApiProblem,
  ) {
    super(`Fortis API error: ${kind}${status ? ` (${status})` : ""}`);
    this.name = "ApiError";
  }
}

export const REQUEST_TIMEOUT_MS = 15_000;

/** "Basic base64(user:password)", UTF-8 safe (btoa alone only accepts Latin-1). */
export function basicAuth(userId: string, password: string): string {
  const bytes = new TextEncoder().encode(`${userId}:${password}`);
  let binary = "";
  bytes.forEach((b) => (binary += String.fromCharCode(b)));
  return `Basic ${btoa(binary)}`;
}

/** Removes a trailing slash so `${base}${path}` never has "//". */
export function normalizeBaseUrl(url: string): string {
  return url.trim().replace(/\/+$/, "");
}

type Fetch = typeof fetch;

interface RequestOptions {
  signal?: AbortSignal;
  fetchImpl?: Fetch;
}

/** GET `path` (e.g. "/v1/subscriptions") as the session's user and parse the JSON. */
export function apiGet<T>(session: ApiSession | null, path: string, options: RequestOptions = {}): Promise<T> {
  return request<T>(session, "GET", path, undefined, options);
}

/**
 * POST or PUT a JSON body (or no body). NOT retried automatically: a write is only safe to repeat when
 * the endpoint is idempotent (e.g. a receipt with the same idempotency key) — the caller decides.
 */
export function apiSend<T>(session: ApiSession | null, method: "POST" | "PUT", path: string, body?: unknown, options: RequestOptions = {}): Promise<T> {
  return request<T>(session, method, path, body, options);
}

/** DELETE an existing resource. Fortis DELETE endpoints respond with 204. */
export function apiDelete(session: ApiSession | null, path: string, options: RequestOptions = {}): Promise<void> {
  return request<void>(session, "DELETE", path, undefined, options);
}

function kindFor(status: number): ApiErrorKind {
  if (status === 401) return "UNAUTHORIZED";
  if (status === 403) return "FORBIDDEN";
  if (status === 404) return "NOT_FOUND";
  if (status === 400) return "INVALID";
  if (status === 409) return "CONFLICT";
  return "SERVER";
}

/** `fetchImpl` lets tests pass a fake fetch. */
async function request<T>(session: ApiSession | null, method: string, path: string, body: unknown, options: RequestOptions): Promise<T> {
  if (!session) throw new ApiError("NOT_SIGNED_IN", 0);
  if (session.kind === "oidc" && session.expiresAt <= Date.now()) throw new ApiError("UNAUTHORIZED", 401);
  const authorization = session.kind === "oidc"
    ? `Bearer ${session.accessToken}`
    : basicAuth(session.userId, session.password);
  return apiRequest<T>(session.baseUrl, path, method, authorization, body, options);
}

export function openOidcSession(baseUrl: string, accessToken: string) {
  return apiRequest<{ id: string; issuer: string; audience: string[]; expiresAt: string }>(
    baseUrl, "/v1/auth/session", "POST", `Bearer ${accessToken}`,
  );
}

async function apiRequest<T>(
  baseUrl: string,
  path: string,
  method: string,
  authorization: string,
  body?: unknown,
  options: RequestOptions = {},
): Promise<T> {
  const doFetch = options.fetchImpl ?? fetch;

  // Our own timeout, combined with the caller's signal (e.g. the screen was closed).
  const timeout = new AbortController();
  const timer = setTimeout(() => timeout.abort(), REQUEST_TIMEOUT_MS);
  const onCallerAbort = () => timeout.abort();
  options.signal?.addEventListener("abort", onCallerAbort);

  const headers: Record<string, string> = { Accept: "application/json", Authorization: authorization };
  if (body !== undefined) headers["Content-Type"] = "application/json";

  let response: Response;
  try {
    response = await doFetch(`${normalizeBaseUrl(baseUrl)}${path}`, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: timeout.signal,
    });
  } catch (error) {
    if (options.signal?.aborted) throw error; // the caller cancelled: not an error to show
    throw new ApiError("OFFLINE", 0);
  } finally {
    clearTimeout(timer);
    options.signal?.removeEventListener("abort", onCallerAbort);
  }

  if (!response.ok) {
    const problem = (await response.json().catch(() => undefined)) as ApiProblem | undefined;
    throw new ApiError(kindFor(response.status), response.status, problem);
  }
  if (method === "DELETE" && response.status === 204) return undefined as T;
  try {
    return (await response.json()) as T;
  } catch {
    throw new ApiError("SERVER", response.status);
  }
}
