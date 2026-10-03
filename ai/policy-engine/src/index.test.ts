import { describe, expect, it } from "vitest";
import type { Actor } from "@fortis/contracts";
import { evaluate } from "./index.js";

const customer: Actor = { kind: "customer", customerId: "cust_demo" };
const admin: Actor = { kind: "admin", adminId: "adm_1", roles: ["ADMIN"] };
const mad = (amount: number) => ({ amount, currency: "MAD" as const });

describe("AI policy engine", () => {
  it("allows reads and transfer preparation", () => {
    expect(evaluate(customer, { kind: "read", tool: "getBalance" }).effect).toBe("allow");
    expect(evaluate(customer, { kind: "prepare_transfer", amount: mad(10_000) }).effect).toBe("allow");
  });

  it("never lets AI execute a transfer without confirmation", () => {
    expect(evaluate(customer, { kind: "execute_transfer", amount: mad(10_000) })).toEqual({
      effect: "require_confirmation",
      stepUp: "biometric",
    });
    expect(evaluate(customer, { kind: "execute_transfer", amount: mad(5_000_000) })).toEqual({
      effect: "require_confirmation",
      stepUp: "strong_risk_flow",
    });
  });

  it("denies KYC, fraud and audit changes even for admins", () => {
    for (const kind of ["modify_kyc", "override_fraud", "modify_audit_log"] as const) {
      expect(evaluate(admin, { kind }).effect).toBe("deny");
    }
  });
});
