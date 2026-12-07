import { describe, expect, it } from "vitest";
import { canStart, SEARCH_AGAIN_AFTER_MS, sourceLine, statusText, type ApiNews, type ApiNewsItem } from "./api";

// SYNTHETIC article for the tests.
const t = (key: string, params?: Record<string, string | number>) => (params ? `${key} ${JSON.stringify(params)}` : key);
const day = (iso: string) => `day(${iso})`;

const item: ApiNewsItem = { title: "Netflix raises prices in several markets", url: "https://www.reuters.com/x",
  sourceDomain: "www.reuters.com", official: false, publishedOn: "2026-11-20", topic: "PRICE",
  quote: "Netflix raised subscription prices in several countries." };

const news = (over: Partial<ApiNews>): ApiNews => ({
  status: "DONE", provider: "Netflix", country: "MA", checkedAt: "2026-12-07T10:00:00Z", items: [item],
  sourcesVersion: "news-sources-v1-draft", ...over,
});

describe("news labels", () => {
  it("says what state the search is in", () => {
    expect(statusText(news({ status: "NOT_CHECKED", items: [] }), t, day)).toContain("news.notChecked");
    expect(statusText(news({}), t, day)).toContain("news.found");
    expect(statusText(news({ items: [] }), t, day)).toContain("day(2026-12-07T10:00:00Z)");
    expect(statusText(news({ status: "NOT_SUPPORTED" }), t, day)).toContain("Netflix");
    expect(statusText(news({ status: "FAILED" }), t, day)).toBe("news.failed");
    expect(statusText(news({ status: "WAITING" }), t, day)).toBe("news.waiting");
  });

  it("lets a search start when none ran, it failed, or the last one is old enough to search again", () => {
    const checked = new Date("2026-12-07T10:00:00Z").getTime();
    expect(canStart(news({ status: "NOT_CHECKED", checkedAt: null }), checked)).toBe(true);
    expect(canStart(news({ status: "FAILED" }), checked)).toBe(true);
    expect(canStart(news({ status: "CHECKING" }), checked)).toBe(false);
    expect(canStart(news({ status: "WAITING" }), checked)).toBe(false); // already queued; it runs by itself
    expect(canStart(news({ status: "NOT_SUPPORTED" }), checked)).toBe(false);
    expect(canStart(news({}), checked + 60_000)).toBe(false);
    expect(canStart(news({}), checked + SEARCH_AGAIN_AFTER_MS + 60_000)).toBe(true);
  });

  it("shows the site, the publication date and the topic of every article", () => {
    expect(sourceLine(item, t, day)).toBe("reuters.com · day(2026-11-20) · news.topic.PRICE");
    expect(sourceLine({ ...item, official: true, sourceDomain: "about.netflix.com" }, t, day))
      .toBe("about.netflix.com · day(2026-11-20) · news.topic.PRICE · news.providersSite");
  });
});
