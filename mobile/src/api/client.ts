// Calls to the Fortis Spring Boot API (ARCHITECTURE.md §11). Pure TypeScript: no React Native imports, so
// it is unit-tested in Node (client.test.ts).
//
// Every failure becomes an ApiError with a `kind` the screens can act on:
//   NOT_SIGNED_IN  no session yet                    -> show "connect to Fortis"
//   UNAUTHORIZED   401: wrong or expired credentials -> ask to sign in again
//   NOT_FOUND      404: not this user's, or deleted   -> "not found"
//   OFFLINE        no network, server down, timeout   -> "can't reach Fortis", retry
//   SERVER         any other HTTP error               -> generic error, retry
// The message never contains the response body (it could echo personal data).
import type { ApiProblem } from "@fortis/contracts";

export interface ApiSession {
  /** e.g. http://localhost:8080 (iOS simulator) or http://10.0.2.2:8080 (Android emulator). */
  baseUrl: string;
  /** Dev fixture login (HTTP Basic). The username is the Fortis user id. */
  userId: string;
  password: string;
}

export type ApiErrorKind = "NOT_SIGNED_IN" | "UNAUTHORIZED" | "NOT_FOUND" | "OFFLINE" | "SERVER";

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

/**
 * GET `path` (e.g. "/v1/subscriptions") as the session's user and parse the JSON.
 * `fetchImpl` lets tests pass a fake fetch.
 */
export async function apiGet<T>(session: ApiSession | null, path: string, options: { signal?: AbortSignal; fetchImpl?: Fetch } = {}): Promise<T> {
  if (!session) throw new ApiError("NOT_SIGNED_IN", 0);
  const doFetch = options.fetchImpl ?? fetch;

  // Our own timeout, combined with the caller's signal (e.g. the screen was closed).
  const timeout = new AbortController();
  const timer = setTimeout(() => timeout.abort(), REQUEST_TIMEOUT_MS);
  const onCallerAbort = () => timeout.abort();
  options.signal?.addEventListener("abort", onCallerAbort);

  let response: Response;
  try {
    response = await doFetch(`${normalizeBaseUrl(session.baseUrl)}${path}`, {
      method: "GET",
      headers: { Accept: "application/json", Authorization: basicAuth(session.userId, session.password) },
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
    const kind: ApiErrorKind = response.status === 401 ? "UNAUTHORIZED" : response.status === 404 ? "NOT_FOUND" : "SERVER";
    throw new ApiError(kind, response.status, problem);
  }
  try {
    return (await response.json()) as T;
  } catch {
    throw new ApiError("SERVER", response.status);
  }
}
