import { describe, expect, it } from "vitest";
import { canTransition } from "./index.js";

describe("transfer state machine", () => {
  it("cannot skip step-up auth", () => {
    expect(canTransition("DRAFT", "SUBMITTED")).toBe(false);
    expect(canTransition("DRAFT", "PENDING_AUTH")).toBe(true);
    expect(canTransition("PENDING_AUTH", "SUBMITTED")).toBe(true);
  });

  it("treats final states as final", () => {
    expect(canTransition("COMPLETED", "FAILED")).toBe(false);
  });
});
