import { describe, expect, it } from "vitest";
import { groupByNotificationDate } from "./groupByDate";

const at = (day: number, hour: number, month = 11) => new Date(2026, month, day, hour).toISOString();
const createdAt = (item: { createdAt: string }) => item.createdAt;

describe("notification date sections", () => {
  it("groups by local calendar day, with the newest first, regardless of read status", () => {
    const items = [
      { id: "yesterday", createdAt: at(6, 23), read: false },
      { id: "morning", createdAt: at(7, 8), read: true },
      { id: "noon", createdAt: at(7, 12), read: false },
      { id: "last-month", createdAt: at(30, 12, 10), read: true },
    ];
    const groups = groupByNotificationDate(items, createdAt, new Date(2026, 11, 7, 14));
    expect(groups.today.map(item => item.id)).toEqual(["noon", "morning"]);
    expect(groups.recent.map(item => item.id)).toEqual(["yesterday", "last-month"]);
    expect(items.map(item => item.id)).toEqual(["yesterday", "morning", "noon", "last-month"]);
  });

  it("does not confuse yesterday with today just because it was less than 24 hours ago", () => {
    const items = [{ createdAt: at(6, 23) }, { createdAt: at(7, 0) }];
    const groups = groupByNotificationDate(items, createdAt, new Date(2026, 11, 7, 1));
    expect(groups.today).toEqual([items[1]]);
    expect(groups.recent).toEqual([items[0]]);
  });

  it("handles empty results and places an invalid date safely in Most recent", () => {
    expect(groupByNotificationDate([], createdAt)).toEqual({ today: [], recent: [] });
    const invalid = { createdAt: "invalid" };
    expect(groupByNotificationDate([invalid], createdAt, new Date(2026, 11, 7)).recent).toEqual([invalid]);
  });
});
