import { describe, expect, it } from "vitest";
import { contactKind, firstName, formatCountdown, forwardingAddressFor, isCompleteCode, logInErrors, normaliseContact, signUpErrors } from "./validate";

describe("contactKind", () => {
  it("recognises emails and phone numbers", () => {
    expect(contactKind("name@example.com")).toBe("email");
    expect(contactKind("  Name@Example.ma ")).toBe("email");
    expect(contactKind("+212 6 12 34 56 78")).toBe("phone");
    expect(contactKind("06-12-34-56-78")).toBe("phone");
  });

  it("rejects everything else", () => {
    expect(contactKind("")).toBeNull();
    expect(contactKind("name@")).toBeNull();
    expect(contactKind("12345")).toBeNull();
    expect(contactKind("hello world")).toBeNull();
  });

  it("normalises the contact", () => {
    expect(normaliseContact(" Name@Example.COM ")).toBe("name@example.com");
    expect(normaliseContact("+212 6-12 34")).toBe("+212612" + "34");
  });
});

describe("signUpErrors", () => {
  const ok = { name: "Yassine Alaoui", contact: "yassine@example.com", password: "12345678", acceptedTerms: true };

  it("accepts a complete form", () => {
    expect(signUpErrors(ok)).toEqual([]);
  });

  it("lists every invalid field in screen order", () => {
    expect(signUpErrors({ name: " ", contact: "nope", password: "short", acceptedTerms: false })).toEqual(["name", "contact", "password", "terms"]);
  });

  it("requires explicit consent to the terms", () => {
    expect(signUpErrors({ ...ok, acceptedTerms: false })).toEqual(["terms"]);
  });

  it("log in only needs a contact and a password", () => {
    expect(logInErrors({ contact: "yassine@example.com", password: "x" })).toEqual([]);
    expect(logInErrors({ contact: "", password: "" })).toEqual(["contact", "password"]);
  });
});

describe("helpers", () => {
  it("firstName", () => {
    expect(firstName("  Yassine   Alaoui ")).toBe("Yassine");
  });

  it("isCompleteCode", () => {
    expect(isCompleteCode("482913")).toBe(true);
    expect(isCompleteCode("48291")).toBe(false);
    expect(isCompleteCode("48291a")).toBe(false);
  });

  it("formatCountdown", () => {
    expect(formatCountdown(42)).toBe("0:42");
    expect(formatCountdown(60)).toBe("1:00");
    expect(formatCountdown(-3)).toBe("0:00");
  });

  it("forwardingAddressFor", () => {
    expect(forwardingAddressFor("Yassine Alaoui")).toBe("yassine.alaoui@receipts.fortis.ma");
    expect(forwardingAddressFor("Hélène  Dupré")).toBe("helene.dupre@receipts.fortis.ma");
    expect(forwardingAddressFor("محمد")).toBe("me@receipts.fortis.ma");
  });
});
