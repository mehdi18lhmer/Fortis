import { apiDelete, apiGet, apiSend, type ApiSession } from "../../api/client";

export interface ApiNotification {
  id: string;
  type: "RENEWAL" | "TRIAL" | "PRICE_CHANGE" | "CONNECTION_STALE" | "RECOMMENDATION" |
    "DISCOVERY_REVIEW" | "POTENTIAL_DUPLICATE" | "INSUFFICIENT_COVERAGE" | "OTHER";
  dueAt: string;
  createdAt: string;
  readAt: string | null;
  title: string;
  body: string;
  subscriptionId: string | null;
  deliveryStatus: "PENDING" | "SENT" | "FAILED" | "CANCELLED" | "SUPPRESSED";
}

export interface ApiNotificationList {
  notifications: ApiNotification[];
}

export interface ApiPushStatus {
  enabled: boolean;
}

export interface ApiReminderPreferences {
  renewalLeadDays: number;
}

export const fetchNotifications = (session: ApiSession, signal?: AbortSignal) =>
  apiGet<ApiNotificationList>(session, "/v1/notifications?limit=100", { signal });

export const markNotificationRead = (session: ApiSession, id: string) =>
  apiSend<{ read: boolean }>(session, "POST", `/v1/notifications/${encodeURIComponent(id)}/read`);

export const markAllNotificationsRead = (session: ApiSession) =>
  apiSend<{ updated: number }>(session, "POST", "/v1/notifications/read-all");

export const fetchPushStatus = (session: ApiSession, signal?: AbortSignal) =>
  apiGet<ApiPushStatus>(session, "/v1/notifications/push-status", { signal });

export const registerPushToken = (session: ApiSession, token: string, platform: "IOS" | "ANDROID") =>
  apiSend<ApiPushStatus>(session, "PUT", "/v1/notifications/push-token", { token, platform });

export const disablePush = (session: ApiSession) =>
  apiDelete(session, "/v1/notifications/push-token");

export const fetchReminderPreferences = (session: ApiSession, signal?: AbortSignal) =>
  apiGet<ApiReminderPreferences>(session, "/v1/reminder-preferences", { signal });

export const updateReminderPreferences = (session: ApiSession, renewalLeadDays: number) =>
  apiSend<ApiReminderPreferences>(session, "PUT", "/v1/reminder-preferences", { renewalLeadDays });
