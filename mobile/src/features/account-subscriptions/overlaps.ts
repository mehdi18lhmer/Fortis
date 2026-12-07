// How the Insights card shows "may be doing the same job" (GET /v1/subscriptions/overlaps). Pure, so it is tested
// without React Native. The backend decides WHAT overlaps (a fixed category list); this only words it.
import type { ApiOverlap } from "@fortis/contracts";
import { formatDecimal } from "./labels";

export interface OverlapRow {
  key: string;
  /** i18n key + params for the heading, e.g. insights.overlapJob.MUSIC_STREAMING */
  heading: { key: string; params?: Record<string, string> };
  names: string[];
  /** The first member, opened when the row is tapped. */
  subscriptionId: string;
  /** i18n key + params for "Together … / month", or null when no amount is known. */
  together: { key: string; params: Record<string, string> } | null;
}

export function overlapRows(overlaps: ApiOverlap[], locale: string): OverlapRow[] {
  return overlaps.filter(o => o.members.length >= 2).map(o => {
    const names = [...new Set(o.members.map(m => m.merchant))];
    const amount = o.monthlyTotals
      .map(t => formatDecimal(t.monthly, t.currency, locale).trim())
      .join(" + ");
    return {
      key: o.key,
      heading: o.kind === "SAME_SERVICE" || !o.category
        ? { key: "insights.overlapSameService", params: { name: names[0] ?? "" } }
        : { key: `insights.overlapJob.${o.category}` },
      names,
      subscriptionId: o.members[0]!.subscriptionId,
      together: amount ? { key: o.totalComplete ? "insights.overlapTogether" : "insights.overlapAtLeast", params: { amount } } : null,
    };
  });
}
