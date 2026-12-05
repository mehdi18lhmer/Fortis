import { describe, expect, it } from "vitest";
import { AFTER_SIGN_IN, afterConnect, launchRoute } from "./flow";

describe("app flow: splash → log in → connect sources → Home", () => {
  it("waits for the stored session before choosing a screen", () => {
    expect(launchRoute("loading")).toBeNull();
  });

  it("opens Home for anyone already signed in, whatever the sign-in method", () => {
    expect(launchRoute("signedIn")).toBe("/home");
  });

  it("opens the welcome screen (which leads to log in) for everyone else", () => {
    expect(launchRoute("signedOut")).toBe("/onboarding");
  });

  it("sends a fresh log-in to the connect step, and from there to Home", () => {
    expect(AFTER_SIGN_IN.startsWith("/connect")).toBe(true);
    expect(afterConnect("signin")).toBe("/home");
  });

  it("keeps the other ways into the connect screen", () => {
    expect(afterConnect("profile")).toBe("back");
    expect(afterConnect(undefined)).toBe("/all-set");
  });
});
