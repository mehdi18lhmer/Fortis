import { describe, expect, it } from "vitest";
import { emailAuthErrors } from "./validate";

describe("emailAuthErrors", () => {
  it("accepts valid trimmed email for sign-up and login", () => {
    expect(emailAuthErrors({ email: " name@example.com ", mode: "signup", acceptedTerms: true })).toEqual([]);
    expect(emailAuthErrors({ email: "name@example.com", mode: "login", acceptedTerms: false })).toEqual([]);
  });

  it("requires a valid email and requires terms only for sign-up", () => {
    expect(emailAuthErrors({ email: "bad", mode: "signup", acceptedTerms: false })).toEqual(["email", "terms"]);
    expect(emailAuthErrors({ email: "", mode: "login", acceptedTerms: false })).toEqual(["email"]);
  });
});
