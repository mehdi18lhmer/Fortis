// Recent news about a subscription's provider (ARCHITECTURE.md §3.2 priority 4, ADR 0018). The server's Research Agent
// finds articles on the provider's own site or an approved news site; Fortis keeps only the title, link, site, date and
// a short quote. News is context: never an official price, never a fact about the user's bill.
import { apiGet, apiSend, type ApiSession } from "../../api/client";
import type { Translate } from "../account-subscriptions/labels";

/** WAITING: queued until the AI's daily limit resets (hours, not seconds); the server runs it by itself. */
export type NewsStatus = "NOT_CHECKED" | "CHECKING" | "WAITING" | "DONE" | "NOT_SUPPORTED" | "FAILED";
export type NewsTopic = "PRICE" | "PLANS" | "FEATURES" | "ACCOUNT_SHARING" | "AVAILABILITY" | "OUTAGE_OR_SECURITY" | "OTHER";

export interface ApiNewsItem {
  title: string;
  url: string;
  sourceDomain: string;
  /** On the provider's own site (its newsroom or blog); otherwise an approved news site. */
  official: boolean;
  /** YYYY-MM-DD, from the search result. */
  publishedOn: string;
  topic: NewsTopic;
  quote: string;
}

export interface ApiNews {
  status: NewsStatus;
  provider: string;
  country: string;
  checkedAt: string | null;
  items: ApiNewsItem[];
  sourcesVersion: string | null;
}

export const fetchNews = (session: ApiSession | null, subscriptionId: string, signal?: AbortSignal) =>
  apiGet<ApiNews>(session, `/v1/subscriptions/${encodeURIComponent(subscriptionId)}/news`, { signal });

export const requestNews = (session: ApiSession | null, subscriptionId: string) =>
  apiSend<ApiNews>(session, "POST", `/v1/subscriptions/${encodeURIComponent(subscriptionId)}/news`);

/** The server searches again only after this long (fortis.news.freshness); before that, a request just joins. */
export const SEARCH_AGAIN_AFTER_MS = 3 * 24 * 60 * 60 * 1000;

/** A search can be started (again) from these states. */
export function canStart(news: ApiNews, now: number = Date.now()): boolean {
  if (news.status === "NOT_CHECKED" || news.status === "FAILED") return true;
  if (news.status !== "DONE" || !news.checkedAt) return false;
  return now - new Date(news.checkedAt).getTime() > SEARCH_AGAIN_AFTER_MS;
}

/** The status line under the title. */
export function statusText(news: ApiNews, t: Translate, day: (iso: string) => string): string {
  switch (news.status) {
    case "NOT_CHECKED": return t("news.notChecked", { provider: news.provider });
    case "CHECKING": return t("news.checking");
    case "WAITING": return t("news.waiting");
    case "NOT_SUPPORTED": return t("news.notSupported", { provider: news.provider });
    case "FAILED": return t("news.failed");
    case "DONE":
      return news.items.length > 0
        ? t("news.found", { provider: news.provider })
        : t("news.none", { date: news.checkedAt ? day(news.checkedAt) : "" });
  }
}

/** "reuters.com · 20 Nov 2026 · Prices" (plus "provider's site" for its own newsroom). */
export function sourceLine(item: ApiNewsItem, t: Translate, day: (iso: string) => string): string {
  const site = item.sourceDomain.replace(/^www\./, "");
  const parts = [site, day(item.publishedOn), t(`news.topic.${item.topic}`)];
  if (item.official) parts.push(t("news.providersSite"));
  return parts.join(" · ");
}
