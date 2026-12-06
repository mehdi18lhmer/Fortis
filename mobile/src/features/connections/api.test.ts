import { describe, expect, it } from "vitest";
import { gmailResult, liveGmail, liveOutlook, outlookResult, scanRunning, type ApiConnection } from "./api";

const connection = (over: Partial<ApiConnection>): ApiConnection => ({
  id: "c1",
  provider: "GMAIL",
  account: "synthetic.user@gmail.example",
  status: "ACTIVE",
  scopes: ["https://www.googleapis.com/auth/gmail.readonly"],
  createdAt: "2026-12-04T10:00:00Z",
  lastSyncAt: null,
  revokedAt: null,
  lastScan: null,
  ...over,
});

describe("gmail connection helpers", () => {
  it("reads the result from the return link", () => {
    expect(gmailResult("exp://127.0.0.1:8081/--/connect-gmail?gmail=connected")).toBe("connected");
    expect(gmailResult("ma.fortis.app://connect-gmail?gmail=denied")).toBe("denied");
    expect(gmailResult("ma.fortis.app://connect-gmail?gmail=failed")).toBe("failed");
    expect(gmailResult("ma.fortis.app://connect-gmail?gmail=weird")).toBe("failed");
    expect(gmailResult("ma.fortis.app://connect-gmail")).toBe("failed");
  });

  it("finds the live Gmail connection and ignores disconnected ones", () => {
    expect(liveGmail(undefined)).toBeUndefined();
    const old = connection({ id: "old", status: "REVOKED", revokedAt: "2026-12-01T00:00:00Z" });
    expect(liveGmail({ gmailAvailable: true, outlookAvailable: true, connections: [old] })).toBeUndefined();
    const errored = connection({ id: "e", status: "ERROR" });
    expect(liveGmail({ gmailAvailable: true, outlookAvailable: true, connections: [old, errored] })?.id).toBe("e");
  });

  it("finds an Outlook connection and handles admin-consent callback results", () => {
    expect(liveOutlook(undefined)).toBeUndefined();
    const outlook = connection({ provider: "OUTLOOK", id: "outlook-1" });
    expect(liveOutlook({ gmailAvailable: true, outlookAvailable: true, connections: [outlook] })?.id).toBe("outlook-1");
    expect(outlookResult("ma.fortis.app://connect-outlook?outlook=admin_required")).toBe("admin_required");
    expect(outlookResult("ma.fortis.app://connect-outlook?outlook=denied")).toBe("denied");
    expect(outlookResult("ma.fortis.app://connect-outlook?outlook=unexpected")).toBe("failed");
  });

  it("knows when a scan is still running", () => {
    expect(scanRunning(undefined)).toBe(false);
    expect(scanRunning(connection({}))).toBe(false);
    const running = connection({
      lastScan: { status: "RUNNING", messagesSeen: 0, receiptsFound: 0, startedAt: "x", completedAt: null, errorCode: null },
    });
    expect(scanRunning(running)).toBe(true);
  });
});
