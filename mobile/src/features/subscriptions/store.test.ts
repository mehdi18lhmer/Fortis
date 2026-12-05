import { describe, expect, it, vi } from "vitest";
import type { SubscriptionsState } from "./store";
import { subscriptionsProfileKey, subscriptionsProfilesReducer } from "./store";

vi.mock("../../api/session", () => ({ useApiSession: () => ({ session: null }) }));

function emptyState(): SubscriptionsState {
  return {
    subscriptions: [],
    alerts: [],
    spendHistory: [],
    sources: { forwarding: false, gmail: false, appUsage: false },
    monitoringPaused: false,
    hideAmounts: false,
    reminderDays: 3,
    dismissedInsights: [],
  };
}

describe("subscription state profiles", () => {
  it("preserves guest receipts while isolating signed-in users' local state", () => {
    const guest = subscriptionsProfilesReducer(
      { guest: emptyState() },
      {
        profileKey: subscriptionsProfileKey(null),
        action: {
          type: "SAVE_RECEIPT",
          id: "canva",
          draft: {
            merchant: "Canva",
            price: { amount: 1200, currency: "MAD" },
            cycle: "MONTHLY",
            nextRenewalAt: "2026-12-20",
          },
          text: "Canva Pro, MAD 12 monthly",
          now: "2026-12-01T12:00:00Z",
        },
      },
    );

    const userAKey = subscriptionsProfileKey("user-a");
    const userA = subscriptionsProfilesReducer(guest, {
      profileKey: userAKey,
      action: { type: "SET_PAUSED", on: true },
    });
    const userBKey = subscriptionsProfileKey("user-b");
    const userB = subscriptionsProfilesReducer(userA, {
      profileKey: userBKey,
      action: { type: "SET_PAUSED", on: false },
    });

    expect(userB.guest.subscriptions[0]?.receiptText).toBe("Canva Pro, MAD 12 monthly");
    expect(userB[userAKey]?.monitoringPaused).toBe(true);
    expect(userB[userAKey]?.subscriptions).toEqual([]);
    expect(userB[userBKey]?.subscriptions).toEqual([]);
    expect(subscriptionsProfileKey(null)).toBe("guest");
  });

  it("evicts an account's in-memory view without deleting guest receipts", () => {
    const guestKey = subscriptionsProfileKey(null);
    const userKey = subscriptionsProfileKey("user-a");
    const withGuestReceipt = subscriptionsProfilesReducer(
      { guest: emptyState() },
      {
        profileKey: guestKey,
        action: {
          type: "SAVE_RECEIPT",
          id: "canva",
          draft: {
            merchant: "Canva",
            price: { amount: 1200, currency: "MAD" },
            cycle: "MONTHLY",
            nextRenewalAt: "2026-12-20",
          },
          text: "Canva Pro, MAD 12 monthly",
          now: "2026-12-01T12:00:00Z",
        },
      },
    );
    const withAccountView = subscriptionsProfilesReducer(withGuestReceipt, {
      profileKey: userKey,
      action: { type: "SET_PAUSED", on: true },
    });

    const afterSignOut = subscriptionsProfilesReducer(withAccountView, { type: "CLEAR_PROFILE", profileKey: userKey });

    expect(afterSignOut[userKey]).toBeUndefined();
    expect(afterSignOut.guest?.subscriptions[0]?.receiptText).toBe("Canva Pro, MAD 12 monthly");
  });
});
