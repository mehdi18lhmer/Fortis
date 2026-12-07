import { describe, expect, it } from "vitest";
import { notificationIcon, usesRenewalCopy } from "./present";

describe("server notification presentation", () => {
  it("rebuilds only renewal and trial reminders from the subscription", () => {
    expect(usesRenewalCopy("RENEWAL")).toBe(true);
    expect(usesRenewalCopy("TRIAL")).toBe(true);
    // A possible-overlap notice is linked to a subscription too, but it is not a renewal.
    expect(usesRenewalCopy("POTENTIAL_DUPLICATE")).toBe(false);
    expect(usesRenewalCopy("PRICE_CHANGE")).toBe(false);
    expect(usesRenewalCopy("OTHER")).toBe(false);
  });

  it("gives each kind its own icon", () => {
    expect(notificationIcon("RENEWAL")).toBe("calendar");
    expect(notificationIcon("POTENTIAL_DUPLICATE")).toBe("copy");
    expect(notificationIcon("PRICE_CHANGE")).toBe("wallet");
    expect(notificationIcon("OTHER")).toBe("bell");
  });
});
