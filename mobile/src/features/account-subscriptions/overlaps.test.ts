import type { ApiOverlap } from "@fortis/contracts";
import { describe, expect, it } from "vitest";
import { overlapRows } from "./overlaps";

const member = (merchant: string, monthly: string | null, currency: string | null = "MAD") =>
  ({ subscriptionId: `id-${merchant}-${monthly}`, merchant, plan: null, monthly, currency });

const music: ApiOverlap = {
  kind: "SAME_JOB", category: "MUSIC_STREAMING", job: "music streaming", key: "k1", totalComplete: true,
  members: [member("Deezer", "64.99"), member("Spotify", "59.99")],
  monthlyTotals: [{ currency: "MAD", monthly: "124.98" }],
};

describe("overlapRows", () => {
  it("names the job and the cost together", () => {
    const [row] = overlapRows([music], "en");
    expect(row!.heading).toEqual({ key: "insights.overlapJob.MUSIC_STREAMING" });
    expect(row!.names).toEqual(["Deezer", "Spotify"]);
    expect(row!.subscriptionId).toBe("id-Deezer-64.99");
    expect(row!.together?.key).toBe("insights.overlapTogether");
    expect(row!.together?.params.amount).toContain("124.98");
  });

  it("says 'at least' when an amount is unknown, and never mixes currencies", () => {
    const [row] = overlapRows([{ ...music, totalComplete: false,
      monthlyTotals: [{ currency: "EUR", monthly: "9.99" }, { currency: "MAD", monthly: "64.99" }] }], "en");
    expect(row!.together?.key).toBe("insights.overlapAtLeast");
    expect(row!.together?.params.amount).toMatch(/9\.99.*\+.*64\.99/);
  });

  it("shows several plans of one service once by name", () => {
    const [row] = overlapRows([{ ...music, kind: "SAME_SERVICE", category: "VIDEO_STREAMING",
      members: [member("Netflix", "65.00"), member("Netflix", "45.00")] }], "en");
    expect(row!.heading).toEqual({ key: "insights.overlapSameService", params: { name: "Netflix" } });
    expect(row!.names).toEqual(["Netflix"]);
  });

  it("has no amount line when nothing is known, and skips a malformed one-member group", () => {
    const rows = overlapRows([
      { ...music, monthlyTotals: [], totalComplete: false, members: [member("Deezer", null, null), member("Spotify", null, null)] },
      { ...music, key: "k2", members: [member("Spotify", "59.99")] },
    ], "en");
    expect(rows).toHaveLength(1);
    expect(rows[0]!.together).toBeNull();
  });
});
