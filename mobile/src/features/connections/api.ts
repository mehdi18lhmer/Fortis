// Gmail connection (ARCHITECTURE.md §11.1, ADR 0006). The app never sees a Google token: it asks the
// backend for Google's consent page, opens it in the system browser, and Google -> backend -> app ends
// with only ?gmail=connected|denied|failed in the return link.
import { apiDelete, apiGet, apiSend, type ApiSession } from "../../api/client";

export type ConnectionStatus = "PENDING" | "ACTIVE" | "STALE" | "REVOKED" | "ERROR";

export interface ApiLastScan {
  status: "RUNNING" | "COMPLETED" | "FAILED" | "CANCELLED";
  messagesSeen: number;
  receiptsFound: number;
  startedAt: string;
  completedAt: string | null;
  errorCode: string | null;
}

export interface ApiConnection {
  id: string;
  provider: "GMAIL";
  account: string | null;
  status: ConnectionStatus;
  scopes: string[];
  createdAt: string;
  lastSyncAt: string | null;
  revokedAt: string | null;
  lastScan: ApiLastScan | null;
}

export interface ApiConnectionList {
  gmailAvailable: boolean;
  connections: ApiConnection[];
}

export type GmailResult = "connected" | "denied" | "failed";

export function listConnections(session: ApiSession, signal?: AbortSignal) {
  return apiGet<ApiConnectionList>(session, "/v1/connections", { signal });
}

export function startGmailConnection(session: ApiSession, returnUri: string) {
  return apiSend<{ authorizationUrl: string }>(session, "POST", "/v1/connections/email/start", { returnUri });
}

export function scanGmail(session: ApiSession) {
  return apiSend<{ connectionId: string }>(session, "POST", "/v1/connections/email/scan");
}

export function disconnect(session: ApiSession, id: string) {
  return apiDelete(session, `/v1/connections/${encodeURIComponent(id)}`);
}

/** The user's current (not disconnected) Gmail connection, if any. */
export function liveGmail(list: ApiConnectionList | undefined): ApiConnection | undefined {
  return list?.connections.find((c) => c.provider === "GMAIL" && c.revokedAt === null && c.status !== "REVOKED");
}

/** True while the latest scan is still running (the screen checks again shortly). */
export function scanRunning(connection: ApiConnection | undefined): boolean {
  return connection?.lastScan?.status === "RUNNING";
}

/** The result the backend put in the return link; anything unexpected counts as failed. */
export function gmailResult(url: string): GmailResult {
  const match = /[?&]gmail=([a-z]+)/.exec(url);
  const value = match?.[1];
  return value === "connected" || value === "denied" ? value : "failed";
}
