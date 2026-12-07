import { describe, expect, it } from "vitest";
import { releaseProblems } from "../app.config";

const ready = {
  EXPO_PUBLIC_API_URL: "https://api.fortis.example",
  EXPO_PUBLIC_OIDC_ISSUER: "https://fortis.eu.auth0.com/",
  EXPO_PUBLIC_OIDC_CLIENT_ID: "client-id",
  EXPO_PUBLIC_OIDC_AUDIENCE: "https://api.fortis.example",
};

describe("releaseProblems", () => {
  it("never checks local development or an unknown profile", () => {
    expect(releaseProblems({})).toEqual([]);
    expect(releaseProblems({ FORTIS_RELEASE_PROFILE: "development" })).toEqual([]);
  });

  it("accepts a production build with a public https backend and Auth0", () => {
    expect(releaseProblems({ ...ready, FORTIS_RELEASE_PROFILE: "production" })).toEqual([]);
    expect(releaseProblems({ ...ready, FORTIS_RELEASE_PROFILE: "preview" })).toEqual([]);
  });

  it("lists every missing variable for a store build", () => {
    expect(releaseProblems({ FORTIS_RELEASE_PROFILE: "production", EXPO_PUBLIC_OIDC_CLIENT_ID: "  " })).toEqual([
      "EXPO_PUBLIC_API_URL is not set",
      "EXPO_PUBLIC_OIDC_ISSUER is not set",
      "EXPO_PUBLIC_OIDC_CLIENT_ID is not set",
      "EXPO_PUBLIC_OIDC_AUDIENCE is not set",
    ]);
  });

  it.each([
    ["http://api.fortis.example", "must use https://"],
    ["https://localhost:8080", "points to this computer (localhost)"],
    ["https://127.0.0.1", "points to this computer"],
    ["https://10.0.2.2:8080", "points to this computer"],
    ["not a url", "is not a valid address"],
  ])("refuses the backend address %s", (api, message) => {
    const problems = releaseProblems({ ...ready, FORTIS_RELEASE_PROFILE: "production", EXPO_PUBLIC_API_URL: api });
    expect(problems).toHaveLength(1);
    expect(problems[0]).toContain(message);
  });

  it("refuses an issuer the app would ignore", () => {
    const problems = releaseProblems({ ...ready, FORTIS_RELEASE_PROFILE: "preview", EXPO_PUBLIC_OIDC_ISSUER: "https://login.example.com/" });
    expect(problems).toEqual([expect.stringContaining("Auth0 tenant address")]);
  });
});
