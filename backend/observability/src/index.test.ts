import { describe, expect, it } from "vitest";
import { redact } from "./index.js";

describe("redact", () => {
  it("hides secrets at any depth", () => {
    expect(redact({ user: "a", pin: "1234", nested: { otpCode: "999", ok: 1 } })).toEqual({
      user: "a",
      pin: "[REDACTED]",
      nested: { otpCode: "[REDACTED]", ok: 1 },
    });
  });
});
