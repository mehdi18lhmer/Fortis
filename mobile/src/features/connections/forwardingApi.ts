import { apiDelete, apiGet, apiSend, type ApiSession } from "../../api/client";

export interface ForwardingStatus {
  available: boolean;
  enabled: boolean;
  address: string | null;
}

export const getForwardingStatus = (session: ApiSession, signal?: AbortSignal) =>
  apiGet<ForwardingStatus>(session, "/v1/connections/forwarding", { signal });

export const enableForwarding = (session: ApiSession) =>
  apiSend<ForwardingStatus>(session, "POST", "/v1/connections/forwarding");

export const disableForwarding = (session: ApiSession) =>
  apiDelete(session, "/v1/connections/forwarding");
